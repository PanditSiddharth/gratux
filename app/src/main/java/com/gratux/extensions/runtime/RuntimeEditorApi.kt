package com.gratux.extensions.runtime

import com.gratux.editor.EditorState
import com.gratux.extensions.IdeCallbacks
import com.gratux.ui.EditorBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** `editor.*` API, implemented by evaluating `GxEditor` calls in the editor WebView. */
internal class RuntimeEditorApi(
    private val state: RuntimeState,
    private val editor: EditorState,
    private val callbacks: IdeCallbacks,
    private val io: CoroutineDispatcher,
) {

    fun state(): JSONObject = JSONObject()
        .put("uri", editor.documentUri)
        .put("path", editor.file?.absolutePath ?: "")
        .put("languageId", RuntimeFileOps.languageOf(editor.file))
        .put("text", editor.text)
        .put("version", state.documentVersion)
        .put("dirty", editor.dirty)
        .put("lineCount", editor.lineCount)
        .put("selections", runCatching { JSONArray(state.selectionJson) }.getOrDefault(JSONArray()))

    suspend fun handle(extensionId: String, method: String, p: JSONObject): Any? = when (method) {
        "editor.insertText" -> editorEval(
            "GxEditor.insertText(${JSONObject.quote(p.optString("text"))})",
        ) { JSONObject().put("ok", it == "true") }
        "editor.replaceSelection" -> editorEval(
            "GxEditor.replaceSelection(${JSONObject.quote(p.optString("text"))})",
        ) { JSONObject().put("ok", it == "true") }
        "editor.replaceRange" -> {
            val start = offsetOf(p.optJSONObject("start") ?: JSONObject())
            val end = offsetOf(p.optJSONObject("end") ?: JSONObject())
            editorEval("GxEditor.replaceRange($start, $end, ${JSONObject.quote(p.optString("text"))})") {
                JSONObject().put("ok", it == "true")
            }
        }
        "editor.applyEdits" -> {
            val edits = p.optJSONArray("edits") ?: JSONArray()
            var ok = true
            for (i in edits.length() - 1 downTo 0) {
                val edit = edits.optJSONObject(i) ?: continue
                val range = edit.optJSONObject("range") ?: continue
                val start = offsetOf(range.optJSONObject("start") ?: JSONObject())
                val end = offsetOf(range.optJSONObject("end") ?: JSONObject())
                val result = withContext(io) {
                    evaluate("GxEditor.replaceRange($start, $end, ${JSONObject.quote(edit.optString("newText"))})")
                }
                if (result != "true") ok = false
            }
            JSONObject().put("ok", ok)
        }
        "editor.setSelection" -> {
            val anchor = offsetOf(p.optJSONObject("anchor") ?: JSONObject())
            val head = offsetOf(p.optJSONObject("head") ?: JSONObject())
            editorEval("GxEditor.setSelection($anchor, $head)") { JSONObject().put("ok", it == "true") }
        }
        "editor.revealLine" -> editorEval(
            "GxEditor.revealLine(${p.optInt("line", 1)}, ${p.optInt("column", 1)})",
        ) { JSONObject().put("ok", it == "true") }
        "editor.save" -> JSONObject().put("saved", callbacks.saveActive())
        "editor.find" -> {
            val query = p.optString("query")
            val opts = JSONObject()
                .put("caseSensitive", p.optBoolean("caseSensitive", false))
                .put("limit", p.optInt("limit", 500))
            val raw = withContext(io) {
                evaluate(
                    "JSON.stringify(GxEditor.find(${JSONObject.quote(query)}, ${JSONObject.quote(opts.toString())}))",
                )
            }
            runCatching { JSONArray(RuntimeJson.unquote(raw)) }.getOrDefault(JSONArray())
        }
        "editor.replaceAll" -> {
            val raw = withContext(io) {
                evaluate(
                    "GxEditor.replaceAll(${JSONObject.quote(p.optString("query"))}, " +
                        "${JSONObject.quote(p.optString("replacement"))}, " +
                        "${JSONObject.quote(JSONObject().put("caseSensitive", p.optBoolean("caseSensitive", false)).toString())})",
                )
            }
            JSONObject().put("count", raw.toIntOrNull() ?: 0)
        }
        "editor.setDecorations" -> {
            val list = p.optJSONArray("decorations") ?: JSONArray()
            editorEval(
                "GxEditor.setDecorations(${JSONObject.quote(extensionId)}, ${JSONObject.quote(list.toString())})",
            ) { JSONObject().put("ok", it == "true") }
        }
        "editor.clearDecorations" -> editorEval("GxEditor.clearDecorations(${JSONObject.quote(extensionId)})") {
            JSONObject().put("ok", it == "true")
        }
        else -> unknownApi(method)
    }

    private fun offsetOf(position: JSONObject): Int {
        val line = position.optInt("line", 0)
        val character = position.optInt("character", 0)
        val text = editor.text
        var offset = 0
        var current = 0
        while (current < line) {
            val next = text.indexOf('\n', offset)
            if (next < 0) return text.length
            offset = next + 1
            current++
        }
        val end = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
        return (offset + character).coerceIn(offset, end)
    }

    private fun evaluate(js: String): String {
        val deferred = CompletableDeferred<String>()
        EditorBridge.evalWithResult("(function(){try{return String($js);}catch(e){return 'error:'+e.message;}})()") {
            if (!deferred.isCompleted) deferred.complete(it)
        }
        // evaluateJavascript is asynchronous; give it a short window but never block the UI.
        return waitFor(deferred, 3000)
    }

    private suspend fun editorEval(js: String, wrap: (String) -> JSONObject): JSONObject {
        val value = withContext(io) { evaluate(js) }
        return wrap(value)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun waitFor(deferred: CompletableDeferred<String>, timeoutMs: Long): String {
        val start = System.currentTimeMillis()
        while (!deferred.isCompleted && System.currentTimeMillis() - start < timeoutMs) {
            Thread.sleep(10)
        }
        return if (deferred.isCompleted) deferred.getCompleted() else "false"
    }
}
