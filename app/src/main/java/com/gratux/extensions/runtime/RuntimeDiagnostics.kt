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

    /** End of each diagnostic range, keyed by owner|uri|line:column|message (for the wavy underline). */
    private val ends = java.util.concurrent.ConcurrentHashMap<String, IntArray>()

    /** code / source / href of each diagnostic, same key as [ends]; shown when the user taps an error. */
    private val meta = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

    fun set(owner: String, uri: String, diagnostics: JSONArray) {
        val list = mutableListOf<ExtensionProblem>()
        val endPrefix = "$owner|$uri|"
        ends.keys.removeIf { it.startsWith(endPrefix) }
        meta.keys.removeIf { it.startsWith(endPrefix) }
        for (i in 0 until diagnostics.length()) {
            val d = diagnostics.optJSONObject(i) ?: continue
            val range = d.optJSONObject("range")
            val start = range?.optJSONObject("start")
            val end = range?.optJSONObject("end")
            list += ExtensionProblem(
                uri = uri,
                severity = d.optInt("severity", 1),
                message = d.optString("message"),
                line = (start?.optInt("line", 0) ?: 0) + 1,
                column = (start?.optInt("character", 0) ?: 0) + 1,
                source = owner,
            )
            val key = "$endPrefix${(start?.optInt("line", 0) ?: 0) + 1}:${(start?.optInt("character", 0) ?: 0) + 1}|${d.optString("message")}"
            if (end != null) {
                ends[key] = intArrayOf(end.optInt("line", 0) + 1, end.optInt("character", 0) + 1)
            }
            val info = JSONObject()
            if (d.has("code") && !d.isNull("code")) info.put("code", d.optString("code"))
            if (d.has("source") && !d.isNull("source")) info.put("source", d.optString("source"))
            if (d.has("href") && !d.isNull("href")) info.put("href", d.optString("href"))
            if (info.length() > 0) meta[key] = info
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
                        .put("message", problem.message)
                        .put("column", problem.column)
                        .apply {
                            val k = "$owner|$uri|${problem.line}:${problem.column}|${problem.message}"
                            ends[k]?.let { e ->
                                put("endLine", e[0])
                                put("endColumn", e[1])
                            }
                            meta[k]?.let { m ->
                                m.keys().forEach { name -> put(name, m.get(name)) }
                            }
                        },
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
