package com.gratux.extensions.runtime

import android.util.Log
import com.gratux.editor.EditorState
import com.gratux.extensions.ExtensionProblem
import com.gratux.extensions.ExtensionUiState
import com.gratux.ui.EditorBridge
import org.json.JSONArray
import org.json.JSONObject

/** Stores extension diagnostics and paints them in the editor. */
internal class RuntimeDiagnostics(
    private val ui: ExtensionUiState,
    private val editor: EditorState,
    private val emit: (event: String, payload: String) -> Unit,
) {
    /** Diagnostic decoration owners currently painted in the editor. */
    private val paintedOwners = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun set(owner: String, uri: String, diagnostics: JSONArray) {
        val list = mutableListOf<ExtensionProblem>()
        for (i in 0 until diagnostics.length()) {
            val d = diagnostics.optJSONObject(i) ?: continue
            val range = d.optJSONObject("range")
            val start = range?.optJSONObject("start")
            list += ExtensionProblem(
                uri = uri,
                severity = d.optInt("severity", 1),
                message = d.optString("message"),
                line = (start?.optInt("line", 0) ?: 0) + 1,
                column = (start?.optInt("character", 0) ?: 0) + 1,
                source = owner,
            )
        }
        val existing = ui.problems[uri]?.filterNot { it.source == owner } ?: emptyList()
        val merged = existing + list
        if (merged.isEmpty()) ui.problems.remove(uri) else ui.problems[uri] = merged
        // Paint the current file's problems in the editor.
        if (uri == editor.documentUri) {
            repaint()
        } else {
            Log.d("GratuxExt", "diagnostics uri mismatch: $uri vs ${editor.documentUri}")
        }
        emit("languages.diagnosticsChanged", JSONObject().put("uri", uri).put("diagnostics", diagnostics).toString())
    }

    /**
     * Repaints diagnostics for the active document from [ExtensionUiState.problems]. Called after
     * a diagnostics update and when the active file changes, so error lines from
     * the previous file do not stay painted on the new one.
     */
    fun repaint() {
        val uri = editor.documentUri
        val byOwner = (ui.problems[uri] ?: emptyList()).groupBy { it.source }
        val owners = synchronized(paintedOwners) { paintedOwners.toSet() }
        owners.filterNot { it in byOwner.keys }.forEach { owner ->
            EditorBridge.eval("GxEditor.clearDecorations(${JSONObject.quote("diagnostics-$owner")})")
        }
        synchronized(paintedOwners) {
            paintedOwners.clear()
            paintedOwners.addAll(byOwner.keys)
        }
        byOwner.forEach { (owner, list) ->
            val decorations = JSONArray()
            list.take(200).forEach { problem ->
                decorations.put(
                    JSONObject()
                        .put("line", problem.line)
                        .put("style", when (problem.severity) {
                            0 -> "error"
                            1 -> "warning"
                            else -> "info"
                        })
                        .put("message", problem.message),
                )
            }
            EditorBridge.eval(
                "GxEditor.setDecorations(${JSONObject.quote("diagnostics-$owner")}, " +
                    "${JSONObject.quote(decorations.toString())})",
            )
        }
    }

    fun get(uri: String): JSONArray {
        val out = JSONArray()
        ui.problems.forEach { (key, list) ->
            if (uri.isNotBlank() && key != uri) return@forEach
            out.put(
                JSONObject()
                    .put("uri", key)
                    .put("diagnostics", JSONArray(list.map {
                        JSONObject()
                            .put("message", it.message)
                            .put("severity", it.severity)
                            .put("source", it.source)
                            .put(
                                "range",
                                JSONObject()
                                    .put("start", JSONObject().put("line", it.line - 1).put("character", it.column - 1))
                                    .put("end", JSONObject().put("line", it.line - 1).put("character", it.column - 1)),
                            )
                    })),
            )
        }
        return out
    }
}
