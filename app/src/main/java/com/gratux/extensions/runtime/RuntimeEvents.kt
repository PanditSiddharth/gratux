package com.gratux.extensions.runtime

import android.os.Handler
import org.json.JSONArray
import org.json.JSONObject

/** IDE -> extension events (document, selection, save, file changes, lifecycle). */
internal class RuntimeEvents(
    private val state: RuntimeState,
    private val diagnostics: RuntimeDiagnostics,
    private val main: Handler,
    private val activateForEvent: (String) -> Unit,
) {

    fun onDocumentChanged(text: String, path: String, languageId: String, dirty: Boolean) {
        if (!state.hostReady) return
        state.documentVersion++
        val payload = JSONObject()
            .put("uri", if (path.startsWith("content:") || path.startsWith("file:")) path else "file://$path")
            .put("path", path)
            .put("languageId", languageId)
            .put("text", text)
            .put("version", state.documentVersion)
            .put("dirty", dirty)
            .put("selections", runCatching { JSONArray(state.selectionJson) }.getOrDefault(JSONArray()))
        state.emit("editor.documentChanged", payload.toString())
        activateForEvent("onLanguage:$languageId")
    }

    fun onSelectionChanged(selectionsJson: String) {
        state.selectionJson = selectionsJson
        if (!state.hostReady) return
        val payload = JSONObject().put("selections", runCatching { JSONArray(selectionsJson) }.getOrDefault(JSONArray()))
        state.emit("editor.selectionChanged", payload.toString())
    }

    fun onActiveDocumentChanged(path: String, languageId: String) {
        if (!state.hostReady) return
        val payload = if (path.isBlank()) JSONObject.NULL else JSONObject()
            .put("path", path)
            .put("languageId", languageId)
        state.emit("editor.activeChanged", payload.toString())
        activateForEvent("onLanguage:$languageId")
        // The editor state is already updated by the time MainScreen calls this;
        // post so the WebView has processed the file switch before repainting.
        main.post { diagnostics.repaint() }
    }

    fun onSaved(path: String) {
        if (!state.hostReady) return
        state.emit("editor.saved", JSONObject().put("path", path).toString())
    }

    fun onFilesChanged(paths: List<String>, kind: String) {
        if (!state.hostReady) return
        for (path in paths) {
            val payload = JSONObject().put("path", path)
            state.emit("workspace.file$kind", payload.toString())
            state.emit("fs.didChange", JSONObject().put("path", path).put("type", kind.lowercase()).toString())
        }
    }

    fun onLifecycle(lifecycle: String) {
        if (!state.hostReady) return
        state.emit("android.lifecycle", JSONObject().put("state", lifecycle).toString())
    }
}
