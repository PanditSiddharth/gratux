package com.gratux.extensions.runtime

import android.util.Log
import com.gratux.editor.EditorState
import com.gratux.extensions.ExtensionHost
import com.gratux.extensions.ExtensionRuntime
import com.gratux.extensions.ProviderSelectors
import com.gratux.extensions.toStringList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Editor providers (completion, hover, definition, ...) registered by extensions.
 * The provider itself runs in the extension host WebView; this class only keeps
 * the registrations and waits for the JSON result.
 */
internal class RuntimeProviders(
    private val editor: EditorState,
    private val host: () -> ExtensionHost?,
    private val selectionJson: () -> String,
    private val nextId: () -> Long,
) {

    private data class Registration(
        val id: Long,
        val extensionId: String,
        val type: String,
        val selector: Any?,
        val triggerCharacters: List<String>,
    )

    private val waiters = ConcurrentHashMap<Long, CompletableDeferred<ExtensionRuntime.JsonResult>>()

    /** type ("completion", "hover", ...) -> providers registered by extensions. */
    private val providers = ConcurrentHashMap<String, MutableList<Registration>>()

    fun register(extensionId: String, p: JSONObject): JSONObject {
        val type = p.optString("type")
        if (type.isBlank()) throw ExtensionRuntime.ApiException("invalid", "registerProvider needs a type")
        val registration = Registration(
            id = p.optLong("id", nextId()),
            extensionId = extensionId,
            type = type,
            selector = p.opt("selector"),
            triggerCharacters = p.optJSONArray("triggerCharacters")?.toStringList() ?: emptyList(),
        )
        val list = providers.getOrPut(type) { java.util.Collections.synchronizedList(mutableListOf()) }
        // Provider ids restart at 1 every time an extension is (re)loaded in the JS
        // host, so a stale entry with the same id must be replaced, not duplicated.
        list.removeAll { it.id == registration.id && it.extensionId == extensionId }
        list.add(registration)
        return JSONObject().put("ok", true)
    }

    fun unregister(extensionId: String, p: JSONObject): JSONObject {
        val type = p.optString("type")
        val id = p.optLong("id", -1)
        providers[type]?.removeAll { it.id == id && it.extensionId == extensionId }
        return JSONObject().put("ok", true)
    }

    /**
     * Drops every registration of [extensionId], or of all extensions when null.
     * Called when extensions are deactivated/reloaded: the JS host throws away its
     * own provider state at that point, so keeping the native entries made every
     * reload add one more copy of each provider (and one more copy of each result).
     */
    fun unregisterAll(extensionId: String? = null) {
        providers.values.forEach { list ->
            if (extensionId == null) list.clear() else list.removeAll { it.extensionId == extensionId }
        }
    }

    /** Handles a `runtime.providerResult` report from the host. */
    fun onResult(params: JSONObject) {
        val requestId = params.optLong("requestId", 0)
        waiters.remove(requestId)?.let { waiter ->
            if (params.optBoolean("ok", false)) waiter.complete(ExtensionRuntime.JsonResult(params.opt("result")))
            else waiter.completeExceptionally(
                ExtensionRuntime.ApiException("provider_failed", params.optString("error", "Provider failed")),
            )
        }
    }

    /** True when an extension registered a provider of [type] for this document. */
    fun has(type: String, languageId: String, uri: String): Boolean =
        providers[type]?.any { ProviderSelectors.matches(it.selector, languageId, uri) } == true

    /**
     * Asks every matching extension provider for [type] and merges the results.
     * The provider runs in the extension host WebView; the native side only
     * supplies the document snapshot and waits for the JSON result.
     */
    suspend fun provide(
        type: String,
        uri: String,
        languageId: String,
        text: String,
        line: Int,
        character: Int,
        extra: JSONObject = JSONObject(),
    ): List<JSONObject> {
        // The JS host's requestProvider already runs EVERY provider of this type that
        // the extension registered, so ask each extension once. Asking once per
        // registration multiplied the results (N registrations -> N copies).
        val registrations = providers[type]
            ?.filter { ProviderSelectors.matches(it.selector, languageId, uri) }
            ?.toList()
            ?.distinctBy { it.extensionId }
            ?: return emptyList()
        if (registrations.isEmpty()) return emptyList()
        val payload = JSONObject()
            .put("uri", uri)
            .put("languageId", languageId)
            .put("text", text)
            .put("line", line)
            .put("character", character)
        extra.keys().forEach { key -> payload.put(key, extra.get(key)) }
        val out = mutableListOf<JSONObject>()
        Log.d("GratuxExt", "provide $type for $languageId ($uri): ${registrations.size} provider(s)")
        for (registration in registrations) {
            val requestId = nextId()
            val waiter = CompletableDeferred<ExtensionRuntime.JsonResult>()
            waiters[requestId] = waiter
            host()?.requestProvider(registration.extensionId, requestId, type, payload.toString())
            val result = withTimeoutOrNull(5_000) { waiter.await() }
            waiters.remove(requestId)
            when (val value = result?.value) {
                is JSONArray -> for (i in 0 until value.length()) {
                    value.optJSONObject(i)?.let { out.add(it) }
                }
                is JSONObject -> {
                    val items = value.optJSONArray("items")
                    if (items != null) {
                        for (i in 0 until items.length()) items.optJSONObject(i)?.let { out.add(it) }
                    } else {
                        out.add(value)
                    }
                }
                is String -> runCatching { JSONArray(value) }.getOrNull()?.let { array ->
                    for (i in 0 until array.length()) array.optJSONObject(i)?.let { out.add(it) }
                }
            }
        }
        // Safety net: identical completion entries (same JSON) are never useful twice.
        val merged = if (type == "completion") {
            val seen = HashSet<String>()
            out.filter { seen.add(it.toString()) }
        } else {
            out
        }
        Log.d("GratuxExt", "provide $type -> ${merged.size} item(s)")
        return merged
    }

    /** Hover text at the caret, or null when no provider/server has anything. */
    suspend fun hoverAtCaret(): String? {
        val (line, character) = caretPosition() ?: return null
        val uri = editor.documentUri
        val lang = RuntimeFileOps.languageOf(editor.file)
        if (!has("hover", lang, uri)) return null
        val results = provide("hover", uri, lang, editor.text, line, character)
        return results.firstNotNullOfOrNull { hoverText(it.opt("contents")) }
    }

    /** Definition locations at the caret: (path, line, column), 1-based. */
    suspend fun definitionAtCaret(): List<Triple<String, Int, Int>> {
        val (line, character) = caretPosition() ?: return emptyList()
        val uri = editor.documentUri
        val lang = RuntimeFileOps.languageOf(editor.file)
        if (!has("definition", lang, uri)) return emptyList()
        return provide("definition", uri, lang, editor.text, line, character).mapNotNull { location ->
            val target = location.optString("uri", "")
            val start = location.optJSONObject("range")?.optJSONObject("start") ?: return@mapNotNull null
            val path = target.removePrefix("file://")
            if (path.isBlank()) null else Triple(
                path,
                start.optInt("line", 0) + 1,
                start.optInt("character", 0) + 1,
            )
        }
    }

    private fun caretPosition(): Pair<Int, Int>? {
        val head = runCatching {
            JSONObject(selectionJson()).optJSONArray("selections")
                ?.optJSONObject(0)?.optInt("head", -1) ?: -1
        }.getOrDefault(-1)
        if (head < 0) return null
        val text = editor.text
        val offset = head.coerceIn(0, text.length)
        val line = text.substring(0, offset).count { it == '\n' }
        val lineStart = text.lastIndexOf('\n', offset - 1) + 1
        return line to (offset - lineStart)
    }

    private fun hoverText(contents: Any?): String? = when (contents) {
        is String -> contents.takeIf { it.isNotBlank() }
        is JSONObject -> contents.optString("value", "").takeIf { it.isNotBlank() }
        is JSONArray -> (0 until contents.length())
            .mapNotNull { hoverText(contents.opt(it)) }
            .joinToString("\n")
            .takeIf { it.isNotBlank() }
        else -> null
    }
}
