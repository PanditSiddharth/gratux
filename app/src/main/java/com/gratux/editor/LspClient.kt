package com.gratux.editor

import android.util.Log
import com.gratux.linux.TermuxCommandBuilder
import com.gratux.linux.TermuxEnv
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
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
 * Only the pieces needed for editor completion are implemented: initialize,
 * didOpen/didChange (full sync) and textDocument/completion.
 */
class LspClient(
    private val spec: LanguageServerSpec,
    private val env: TermuxEnv,
    private val root: File,
) {
    private val process: Process
    private val writer: Writer
    private val reader: BufferedReader
    private val pending = java.util.concurrent.ConcurrentHashMap<Int, CompletableFuture<Any>>()
    private val nextId = AtomicInteger(1)
    private val lock = Any()

    private var openedUri: String? = null
    private var openedText = ""
    private var version = 0
    private var closed = false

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
        process = builder.start()
        writer = OutputStreamWriter(process.outputStream, Charsets.UTF_8)
        reader = BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8))
        Thread({ readLoop() }, "lsp-${spec.id}-reader").apply { isDaemon = true }.start()

        val capabilities = JSONObject()
            .put("textDocument", JSONObject()
                .put("completion", JSONObject()
                    .put("completionItem", JSONObject().put("snippetSupport", true)
                        .put("documentationFormat", JSONArray().put("plaintext")))
                    .put("contextSupport", true)))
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
            error("${spec.executable} did not answer initialize")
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

        val out = mutableListOf<LspCompletion>()
        for (i in 0 until array.length()) {
            val item = runCatching { array.getJSONObject(i) }.getOrNull() ?: continue
            val label = item.optString("label", "")
            if (label.isBlank()) continue
            val textEdit = item.optJSONObject("textEdit")
            val insert = textEdit?.optString("newText", "")
                ?: item.optString("insertText", label)
            val detail = listOf(
                item.optString("detail", ""),
                item.optJSONObject("labelDetails")?.optString("detail", "") ?: "",
            ).filter { it.isNotBlank() }.joinToString(" ")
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
            if (out.size >= 80) break
        }
        return out
    }

    private fun sync(uri: String, text: String) {
        if (openedUri != uri || openedUri == null) {
            openedUri = uri
            openedText = text
            version = 1
            notify("textDocument/didOpen", JSONObject().put("textDocument", JSONObject()
                .put("uri", uri)
                .put("languageId", languageId)
                .put("version", version)
                .put("text", text)))
            return
        }
        if (text != openedText) {
            openedText = text
            version++
            notify("textDocument/didChange", JSONObject()
                .put("textDocument", JSONObject().put("uri", uri).put("version", version))
                .put("contentChanges", JSONArray().put(JSONObject().put("text", text))))
        }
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

    private fun readLoop() {
        try {
            while (true) {
                var length = -1
                while (true) {
                    val header = reader.readLine() ?: return
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", ignoreCase = true)) {
                        length = header.substringAfter(':').trim().toIntOrNull() ?: -1
                    }
                }
                if (length <= 0) continue
                val buf = CharArray(length)
                var read = 0
                while (read < length) {
                    val n = reader.read(buf, read, length - read)
                    if (n < 0) return
                    read += n
                }
                val msg = runCatching { JSONObject(String(buf)) }.getOrNull() ?: continue
                handle(msg)
            }
        } catch (e: Exception) {
            // process ended or pipe closed
        } finally {
            for (f in pending.values) f.completeExceptionally(IllegalStateException("LSP connection closed"))
            pending.clear()
        }
    }

    private fun handle(msg: JSONObject) {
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
        closed = true
        runCatching {
            notify("textDocument/didClose", JSONObject().put(
                "textDocument", JSONObject().put("uri", openedUri ?: "")))
        }
        runCatching { writer.close() }
        runCatching { process.destroy() }
    }

    companion object {
        fun rootUri(dir: File): String = "file://" + dir.absolutePath
    }
}
