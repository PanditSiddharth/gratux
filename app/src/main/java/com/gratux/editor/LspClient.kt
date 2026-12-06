package com.gratux.editor

import android.util.Log
import com.gratux.linux.TermuxCommandBuilder
import com.gratux.linux.TermuxEnv
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.OutputStreamWriter
import java.io.Writer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class LspCompletion(
    val label: String,
    val insertText: String,
    val detail: String,
    val kind: Int,
    val editStart: Int = -1,
    val editEnd: Int = -1,
)

/**
 * Minimal JSON-RPC 2.0 LSP client speaking over stdin/stdout.
 * Implemented: initialize, didOpen/didChange (full sync) for any number of
 * documents, completion (+ resolve for the type/detail), hover, definition and
 * published diagnostics.
 */
class LspClient(
    private val spec: LanguageServerSpec,
    private val env: TermuxEnv,
    private val root: File,
) {
    private val process: Process
    private val writer: Writer
    private val reader: BufferedInputStream
    private val pending = java.util.concurrent.ConcurrentHashMap<Int, CompletableFuture<Any>>()
    private val nextId = AtomicInteger(1)
    private val lock = Any()
    /** Last stderr lines, kept so a failed start can explain itself in the log. */
    private val stderrTail = ArrayDeque<String>()
    /** Last publishDiagnostics payload per document URI. */
    private val diagnosticsByUri = java.util.concurrent.ConcurrentHashMap<String, JSONArray>()
    /** Document version the cached [diagnosticsByUri] entry was computed for. */
    private val diagnosticsVersion = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val diagnosticsWaiters = java.util.concurrent.ConcurrentHashMap<String, CompletableFuture<JSONArray>>()

    /**
     * Called (on the reader thread) every time the server publishes diagnostics for a
     * document. The editor paints from this push, so red lines no longer depend on a
     * pull request that has to be answered within a timeout.
     */
    @Volatile var onDiagnostics: ((uri: String, diagnostics: JSONArray) -> Unit)? = null

    /**
     * Documents the server currently knows about: uri -> version and last synced text.
     * Concurrent map + volatile fields so the reader thread never has to take the
     * same lock as a writer that may be blocked on a full stdin pipe.
     */
    private class OpenDoc(@Volatile var version: Int, @Volatile var text: String)
    private val openDocs = java.util.concurrent.ConcurrentHashMap<String, OpenDoc>()

    @Volatile private var closed = false

    val languageId: String get() = spec.languageId

    init {
        val exe = File(env.prefix, "bin/${spec.executable}")
        if (!exe.isFile) error("${spec.executable} is not installed")
        val launch = TermuxCommandBuilder.prepare(
            env.prefix,
            env.filesDir,
            exe,
            spec.args,
        )
        val builder = ProcessBuilder(launch.processBuilderArguments())
        builder.directory(root)
        builder.redirectErrorStream(false)
        builder.environment().clear()
        builder.environment().putAll(env.environment())
        Log.d(
            "GratuxLSP",
            "${spec.id}: launch=${launch.processBuilderArguments().joinToString(" ")} " +
                "LD_PRELOAD=${builder.environment()["LD_PRELOAD"]}",
        )
        process = builder.start()
        writer = OutputStreamWriter(process.outputStream, Charsets.UTF_8)
        reader = BufferedInputStream(process.inputStream)
        // stderr must always be drained: a full pipe buffer blocks the server, and the
        // first lines often contain the real reason a start failed.
        Thread({ stderrLoop() }, "lsp-${spec.id}-stderr").apply { isDaemon = true }.start()
        Thread({ readLoop() }, "lsp-${spec.id}-reader").apply { isDaemon = true }.start()

        val capabilities = JSONObject()
            .put("textDocument", JSONObject()
                .put("synchronization", JSONObject()
                    .put("dynamicRegistration", false)
                    .put("didSave", false))
                .put("completion", JSONObject()
                    .put("completionItem", JSONObject()
                        .put("snippetSupport", true)
                        .put("documentationFormat", JSONArray().put("plaintext"))
                        // Ask for the signature/type text. Without these the server
                        // sends bare labels and the popup shows no type at all.
                        .put("labelDetailsSupport", true)
                        .put("resolveSupport", JSONObject().put(
                            "properties",
                            JSONArray().put("detail").put("documentation").put("labelDetails"),
                        )))
                    .put("contextSupport", true))
                .put("hover", JSONObject()
                    .put("contentFormat", JSONArray().put("plaintext").put("markdown")))
                .put("definition", JSONObject())
                .put("publishDiagnostics", JSONObject().put("relatedInformation", false).put("versionSupport", true)))
        val params = JSONObject()
            .put("processId", JSONObject.NULL)
            .put("rootUri", rootUri(root))
            .put("rootPath", root.absolutePath)
            .put("capabilities", capabilities)
            .put("trace", "off")
        if (spec.id == "typescript") {
            val ts = File(env.prefix, "lib/node_modules/typescript/lib/tsserver.js")
            if (ts.isFile) {
                params.put("initializationOptions", JSONObject().put(
                    "tsserver", JSONObject().put("path", ts.absolutePath)))
            }
        }
        if (request("initialize", params, 20_000) == null) {
            val stderr = synchronized(stderrTail) { stderrTail.joinToString(" | ") }
            error(
                "${spec.executable} did not answer initialize" +
                    if (stderr.isBlank()) "" else " (stderr: ${stderr.take(600)})",
            )
        }
        Log.d("GratuxLSP", "${spec.id}: initialized")
        notify("initialized", JSONObject())
    }

    fun complete(uri: String, text: String, line: Int, character: Int): List<LspCompletion> {
        sync(uri, text)
        val params = JSONObject()
            .put("textDocument", JSONObject().put("uri", uri))
            .put("position", JSONObject().put("line", line).put("character", character))
            .put("context", JSONObject().put("triggerKind", 1))
        val result = request("textDocument/completion", params, 15_000)
        if (result == null) {
            Log.w("GratuxLSP", "${spec.id}: completion request timed out")
            return emptyList()
        }
        Log.d("GratuxLSP", "${spec.id}: completion result=${result.toString().take(600)}")
        val array = when (result) {
            is JSONArray -> result
            is JSONObject -> result.optJSONArray("items")
            else -> null
        } ?: return emptyList()

        // The word typed before the cursor. The server returns every member and leaves
        // filtering to the client; filtering here, before the size cap, keeps matches
        // such as "log" or "console" from being cut off behind hundreds of A-Z items.
        val cursor = (lineStart(text, line) + character).coerceIn(0, text.length)
        var wordStart = cursor
        while (wordStart > 0 && (text[wordStart - 1].isLetterOrDigit() || text[wordStart - 1] == '_' || text[wordStart - 1] == '$')) wordStart--
        val prefix = text.substring(wordStart, cursor).lowercase()

        val out = mutableListOf<LspCompletion>()
        val raw = mutableListOf<JSONObject>()
        for (i in 0 until array.length()) {
            val item = runCatching { array.getJSONObject(i) }.getOrNull() ?: continue
            val label = item.optString("label", "")
            if (label.isBlank()) continue
            if (!matchesPrefix(prefix, label)) continue
            val textEdit = item.optJSONObject("textEdit")
            val insert = textEdit?.optString("newText", "")
                ?: item.optString("insertText", label)
            val detail = detailOf(item)
            var editStart = -1
            var editEnd = -1
            if (textEdit != null) {
                val r = textEdit.optJSONObject("range")
                if (r != null) {
                    val s = r.optJSONObject("start")
                    val e = r.optJSONObject("end")
                    if (s != null && e != null) {
                        editStart = lineStart(text, s.optInt("line", line)) + s.optInt("character", 0)
                        editEnd = lineStart(text, e.optInt("line", line)) + e.optInt("character", 0)
                    }
                }
            }
            out += LspCompletion(
                label = label,
                insertText = if (insert.isBlank()) label else insert,
                detail = detail,
                kind = item.optInt("kind", 0),
                editStart = editStart,
                editEnd = editEnd,
            )
            raw += item
            if (out.size >= 120) break
        }
        resolveMissingDetails(out, raw)
        return out
    }

    /** True when every character of [prefix] occurs in [label], in order (case-insensitive). */
    private fun matchesPrefix(prefix: String, label: String): Boolean {
        if (prefix.isEmpty()) return true
        var i = 0
        for (c in label.lowercase()) {
            if (c == prefix[i]) {
                i++
                if (i == prefix.length) return true
            }
        }
        return false
    }

    /** Non-empty text of [key] in [obj]; JSON null and missing keys give "". */
    private fun str(obj: JSONObject?, key: String): String {
        if (obj == null || obj.isNull(key)) return ""
        return obj.optString(key, "")
    }

    /** The type/signature text of a completion item (detail + labelDetails). */
    private fun detailOf(item: JSONObject): String {
        val labelDetails = item.optJSONObject("labelDetails")
        return listOf(
            str(item, "detail"),
            str(labelDetails, "detail"),
            str(labelDetails, "description"),
        ).filter { it.isNotBlank() }.joinToString(" ")
    }

    /**
     * typescript-language-server only fills `detail` (the type, e.g. `string`,
     * `(a: number) => void`) when the item is resolved. Resolve the first items that
     * have none, all in parallel, within a short overall deadline so a slow server
     * never delays the popup for long.
     */
    private fun resolveMissingDetails(items: MutableList<LspCompletion>, raw: List<JSONObject>) {
        val limit = minOf(items.size, 40)
        val futures = arrayOfNulls<CompletableFuture<Any>>(limit)
        for (i in 0 until limit) {
            if (items[i].detail.isNotBlank()) continue
            futures[i] = requestAsync("completionItem/resolve", raw[i])
        }
        val deadline = System.nanoTime() + 1_500_000_000L
        for (i in 0 until limit) {
            val future = futures[i] ?: continue
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1)
            val resolved = try {
                future.get(remainingMs, TimeUnit.MILLISECONDS) as? JSONObject
            } catch (_: Exception) {
                pending.values.remove(future)
                null
            } ?: continue
            val detail = detailOf(resolved)
            if (detail.isNotBlank()) items[i] = items[i].copy(detail = detail)
        }
    }

    /** Plain-text hover contents, or null when the server has nothing to show. */
    fun hover(uri: String, text: String, line: Int, character: Int): String? {
        sync(uri, text)
        val params = JSONObject()
            .put("textDocument", JSONObject().put("uri", uri))
            .put("position", JSONObject().put("line", line).put("character", character))
        val result = request("textDocument/hover", params, 10_000) ?: return null
        val contents = (result as? JSONObject)?.opt("contents") ?: result
        val value = when (contents) {
            is String -> contents
            is JSONObject -> contents.optString("value", "")
            is JSONArray -> (0 until contents.length()).joinToString("\n") { index ->
                when (val part = contents.opt(index)) {
                    is String -> part
                    is JSONObject -> part.optString("value", "")
                    else -> ""
                }
            }
            else -> ""
        }
        return value.takeIf { it.isNotBlank() }
    }

    /** Definition locations as `{uri, range}` objects. */
    fun definition(uri: String, text: String, line: Int, character: Int): JSONArray {
        sync(uri, text)
        val params = JSONObject()
            .put("textDocument", JSONObject().put("uri", uri))
            .put("position", JSONObject().put("line", line).put("character", character))
        val result = request("textDocument/definition", params, 10_000) ?: return JSONArray()
        val locations = when (result) {
            is JSONArray -> result
            is JSONObject -> JSONArray().put(result)
            else -> JSONArray()
        }
        val out = JSONArray()
        for (i in 0 until locations.length()) {
            val location = locations.optJSONObject(i) ?: continue
            val target = location.optString("uri", "")
            if (target.isBlank()) continue
            out.put(
                JSONObject()
                    .put("uri", target)
                    .put("range", location.optJSONObject("range") ?: JSONObject()),
            )
        }
        return out
    }

    /**
     * Diagnostics published by the server for [uri]. The server sends them as a
     * notification after didOpen/didChange, so wait briefly for a fresh batch.
     *
     * The cached batch is only returned at once when it was computed for the
     * CURRENT document version. Previously any cached batch was returned when the
     * text matched the last sync; completion syncs the text first, so the cache
     * still held the batch of the previous version (often empty) and the new errors
     * never showed up.
     */
    fun diagnostics(uri: String, text: String): JSONArray {
        val cached = diagnosticsByUri[uri]
        val doc = openDocs[uri]
        if (cached != null && doc != null && doc.text == text && diagnosticsVersion[uri] == doc.version) {
            return cached
        }

        val future = CompletableFuture<JSONArray>()
        diagnosticsWaiters[uri] = future
        try {
            sync(uri, text)
            return try {
                future.get(4, TimeUnit.SECONDS)
            } catch (_: Exception) {
                Log.w("GratuxLSP", "${spec.id}: no publishDiagnostics for $uri within timeout")
                diagnosticsByUri[uri] ?: JSONArray()
            }
        } finally {
            // Only remove our own waiter: a newer concurrent call may have replaced it.
            diagnosticsWaiters.remove(uri, future)
        }
    }

    @Synchronized
    private fun sync(uri: String, text: String) {
        val doc = openDocs[uri]
        if (doc == null) {
            openDocs[uri] = OpenDoc(1, text)
            notify("textDocument/didOpen", JSONObject().put("textDocument", JSONObject()
                .put("uri", uri)
                .put("languageId", languageId)
                .put("version", 1)
                .put("text", text)))
            return
        }
        if (text != doc.text) {
            doc.text = text
            doc.version = doc.version + 1
            notify("textDocument/didChange", JSONObject()
                .put("textDocument", JSONObject().put("uri", uri).put("version", doc.version))
                .put("contentChanges", JSONArray().put(JSONObject().put("text", text))))
        }
    }

    /** Sends a request and returns its future without waiting; null when the write failed. */
    private fun requestAsync(method: String, params: JSONObject): CompletableFuture<Any>? {
        val id = nextId.getAndIncrement()
        val future = CompletableFuture<Any>()
        pending[id] = future
        val msg = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
        if (!send(msg)) {
            pending.remove(id)
            return null
        }
        return future
    }

    private fun request(method: String, params: JSONObject, timeoutMs: Long): Any? {
        val id = nextId.getAndIncrement()
        val future = CompletableFuture<Any>()
        pending[id] = future
        val msg = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", method)
            .put("params", params)
        if (!send(msg)) {
            pending.remove(id)
            return null
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            pending.remove(id)
            Log.w("GratuxLSP", "${spec.id}: $method failed: ${e.message}")
            null
        }
    }

    private fun notify(method: String, params: JSONObject) {
        send(JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", method)
            .put("params", params))
    }

    private fun send(msg: JSONObject): Boolean = synchronized(lock) {
        if (closed) return false
        try {
            val body = msg.toString().toByteArray(Charsets.UTF_8)
            writer.write("Content-Length: ${body.size}\r\n\r\n")
            writer.write(String(body, Charsets.UTF_8))
            writer.flush()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun stderrLoop() {
        try {
            process.errorStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    synchronized(stderrTail) {
                        if (stderrTail.size >= 20) stderrTail.removeFirst()
                        stderrTail.addLast(line)
                    }
                    Log.d("GratuxLSP", "${spec.id} stderr: $line")
                }
            }
        } catch (_: Exception) {
            // process ended
        }
    }

    private fun readLoop() {
        try {
            while (true) {
                var length = -1
                while (true) {
                    val header = readHeaderLine() ?: return
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", ignoreCase = true)) {
                        length = header.substringAfter(':').trim().toIntOrNull() ?: -1
                    }
                }
                if (length <= 0) continue
                // Content-Length counts UTF-8 bytes, not characters; decode after reading
                // exactly that many bytes or non-ASCII JSON breaks framing.
                val buf = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = reader.read(buf, read, length - read)
                    if (n < 0) return
                    read += n
                }
                val msg = runCatching { JSONObject(String(buf, Charsets.UTF_8)) }.getOrNull() ?: continue
                handle(msg)
            }
        } catch (e: Exception) {
            // process ended or pipe closed
        } finally {
            for (f in pending.values) f.completeExceptionally(IllegalStateException("LSP connection closed"))
            pending.clear()
        }
    }

    /** Reads one CRLF-terminated header line as ASCII; null at end of stream. */
    private fun readHeaderLine(): String? {
        val line = StringBuilder()
        while (true) {
            val b = reader.read()
            if (b < 0) return if (line.isEmpty()) null else line.toString()
            if (b == '\n'.code) return line.toString().trimEnd('\r')
            line.append(b.toChar())
        }
    }

    private fun handle(msg: JSONObject) {
        if (msg.optString("method") == "textDocument/publishDiagnostics") {
            val params = msg.optJSONObject("params") ?: return
            val uri = params.optString("uri", "")
            if (uri.isBlank()) return
            val diagnostics = params.optJSONArray("diagnostics") ?: JSONArray()
            // A result computed for an older version of the document must not
            // replace (or answer a request for) the current one.
            val publishedVersion = if (params.has("version") && !params.isNull("version")) {
                params.optInt("version", -1)
            } else {
                -1
            }
            val currentVersion = openDocs[uri]?.version
            if (publishedVersion >= 0 && currentVersion != null && publishedVersion < currentVersion) {
                Log.d(
                    "GratuxLSP",
                    "${spec.id}: ignoring stale publishDiagnostics $uri v$publishedVersion < v$currentVersion",
                )
                return
            }
            Log.d("GratuxLSP", "${spec.id}: publishDiagnostics $uri count=${diagnostics.length()}")
            diagnosticsByUri[uri] = diagnostics
            diagnosticsVersion[uri] = if (publishedVersion >= 0) publishedVersion else (currentVersion ?: 0)
            diagnosticsWaiters.remove(uri)?.complete(diagnostics)
            runCatching { onDiagnostics?.invoke(uri, diagnostics) }
                .onFailure { Log.w("GratuxLSP", "${spec.id}: diagnostics listener failed", it) }
            return
        }
        val id = msg.optInt("id", -1)
        if (id >= 0 && (msg.has("result") || msg.has("error"))) {
            val value = if (msg.has("result")) msg.get("result") else msg.get("error")
            pending.remove(id)?.complete(value ?: JSONObject.NULL)
            return
        }
        // Answer configuration/other server-initiated requests so the server
        // does not block waiting for us.
        if (msg.has("method") && id >= 0) {
            send(JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id)
                .put("result", JSONObject.NULL))
        }
    }

    /** Absolute character offset of the start of a zero-based LSP line. */
    private fun lineStart(text: String, line: Int): Int {
        if (line <= 0) return 0
        var start = 0
        var seen = 0
        while (seen < line && start < text.length) {
            val nl = text.indexOf('\n', start)
            if (nl < 0) break
            start = nl + 1
            seen++
        }
        return start
    }

    fun close() {
        val uris = openDocs.keys.toList()
        for (uri in uris) {
            runCatching {
                notify("textDocument/didClose", JSONObject().put(
                    "textDocument", JSONObject().put("uri", uri)))
            }
        }
        closed = true
        runCatching { writer.close() }
        runCatching { process.destroy() }
    }

    companion object {
        fun rootUri(dir: File): String = "file://" + dir.absolutePath
    }
}
