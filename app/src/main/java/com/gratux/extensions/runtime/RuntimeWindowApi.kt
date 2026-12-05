package com.gratux.extensions.runtime

import com.gratux.extensions.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** `window.*` API, contributed views and webview asset resolution. */
internal class RuntimeWindowApi(
    private val state: RuntimeState,
    private val ui: ExtensionUiState,
    private val paths: ExtensionPaths,
    private val gate: RuntimePermissionGate,
) {

    suspend fun handle(extensionId: String, manifest: ExtensionManifest, method: String, p: JSONObject): Any? =
        when (method) {
            "window.showMessage" -> showMessage(extensionId, p)
            "window.showQuickPick" -> showQuickPick(extensionId, p)
            "window.showInputBox" -> showInputBox(extensionId, p)
            "window.showDialog" -> showMessage(
                extensionId,
                JSONObject(p.toString()).put("severity", "info").put("modal", true).put("detail", ""),
            )
            "window.progressStart" -> progressStart(extensionId, p)
            "window.progressReport" -> {
                val id = p.optString("id")
                ui.progress[id]?.let {
                    it.message = p.optString("message", it.message)
                    it.increment = p.optInt("increment", it.increment)
                }
                okResult()
            }
            "window.progressEnd" -> {
                ui.progress.remove(p.optString("id"))
                okResult()
            }
            "window.setStatusBarItem" -> setStatusBarItem(extensionId, p)
            "window.disposeStatusBarItem" -> {
                ui.statusItems.remove("$extensionId/${p.optString("id")}")
                okResult()
            }
            "window.createOutputChannel" -> {
                val id = "$extensionId/${p.optString("id")}"
                ui.outputChannels.putIfAbsent(id, ExtensionOutputChannel(id, extensionId, p.optString("name", "Output")))
                ui.outputRevision++
                JSONObject().put("id", id)
            }
            "window.appendOutput" -> {
                val id = "$extensionId/${p.optString("id")}"
                val channel = ui.outputChannels.getOrPut(id) {
                    ExtensionOutputChannel(id, extensionId, p.optString("name", "Output"))
                }
                channel.lines.append(p.optString("text", ""))
                if (channel.lines.length > 200_000) channel.lines.delete(0, channel.lines.length - 200_000)
                ui.outputRevision++
                okResult()
            }
            "window.clearOutput" -> {
                ui.outputChannels["$extensionId/${p.optString("id")}"]?.lines?.clear()
                ui.outputRevision++
                okResult()
            }
            "window.showOutput" -> {
                ui.activeOutputId = "$extensionId/${p.optString("id")}"
                okResult()
            }
            "window.hideOutput" -> {
                if (ui.activeOutputId == "$extensionId/${p.optString("id")}") ui.activeOutputId = null
                okResult()
            }
            "window.registerWebviewViewProvider" -> {
                val viewId = p.optString("viewId")
                if (ui.views.none { it.viewId == viewId }) {
                    ui.views.add(
                        ExtensionViewInstance(
                            viewId,
                            extensionId,
                            manifest.contributes.views.firstOrNull { it.id == viewId }?.title ?: viewId,
                            manifest.contributes.views.firstOrNull { it.id == viewId }?.location ?: "sidebar",
                            "",
                        ),
                    )
                }
                okResult()
            }
            "window.unregisterWebviewViewProvider" -> okResult()
            "window.webviewHtml" -> {
                val viewId = p.optString("viewId")
                ui.viewHtml[viewId] = p.optString("html", "")
                ui.viewRevision++
                okResult()
            }
            "window.webviewPostMessage" -> {
                JSONObject().put("delivered", ui.postToView(p.optString("viewId"), p.opt("message")))
            }
            "window.showView" -> {
                val viewId = p.optString("viewId")
                ui.activeViewId = viewId
                state.emit("window.activeWebviewView", JSONObject().put("viewId", viewId).toString())
                okResult()
            }
            "window.hideView" -> {
                val oldViewId = ui.activeViewId
                ui.activeViewId = null
                if (oldViewId != null) {
                    state.emit("window.activeWebviewView", "null")
                }
                okResult()
            }
            "window.closeView" -> {
                val viewId = p.optString("viewId")
                closeView(viewId)
                if (ui.activeViewId == null) {
                    state.emit("window.activeWebviewView", "null")
                }
                okResult()
            }
            // Note: Preview panel control is handled via gratux.* commands in MainScreen.kt,
            // not through the extension SDK. PreviewPanel is a development tool for extension
            // authors, not an extension API feature.
            else -> unknownApi(method)
        }

    // ------------------------------------------------------------------ views

    fun openView(viewId: String) {
        ui.activeViewId = viewId
        val view = ui.views.firstOrNull { it.viewId == viewId }
        state.host?.resolveView(viewId, JSONObject().put("title", view?.title ?: viewId).put("visible", true).toString())
    }

    fun closeView(viewId: String) {
        if (ui.activeViewId == viewId) ui.activeViewId = null
        state.host?.setViewVisibility(viewId, false)
        // Drop the cached page with the WebView. Reusing it on the next open could load and
        // send `ready` before the extension has registered its message listener again, which
        // loses the first delivery (video/PDF/HTML stayed empty after reopening a view).
        ui.viewHtml.remove(viewId)
        ui.viewRevision++
    }

    fun cancelProgress(id: String) {
        ui.progress.remove(id)
        state.emit("window.progressCancelled", JSONObject().put("id", id).toString())
    }

    /** Message posted by the WebView that renders a contributed view. */
    fun onViewHostMessage(viewId: String, message: Any?) {
        val json = when (message) {
            null -> "null"
            is String -> JSONObject.quote(message)
            else -> message.toString()
        }
        state.host?.deliverViewMessage(viewId, json)
    }

    /** Resolves a WebView resource only when its canonical path stays in the package. */
    fun resolveWebviewAsset(extensionId: String, relativePath: String): File? {
        if (!extensionId.matches(Regex("^[a-z0-9][a-z0-9.-]*$")) ||
            relativePath.isBlank() || relativePath.contains('\u0000')
        ) return null
        return runCatching {
            val root = paths.packageDir(extensionId).canonicalFile
            val file = File(root, relativePath).canonicalFile
            file.takeIf { it.path.startsWith(root.path + File.separator) && it.isFile }
        }.getOrNull()
    }

    /** Remote content in extension views is subject to the same explicit network grant as fetch(). */
    fun canLoadRemoteViewContent(extensionId: String): Boolean =
        gate.allowed(extensionId, Permissions.NETWORK_REQUEST)

    // ---------------------------------------------------------------- dialogs

    private suspend fun showMessage(extensionId: String, p: JSONObject): JSONObject {
        val message = ExtensionMessage(
            id = state.messageSequence.getAndIncrement(),
            extensionId = extensionId,
            severity = p.optString("severity", "info"),
            message = p.optString("message"),
            detail = p.optString("detail"),
            items = p.optJSONArray("items")?.toStringList() ?: emptyList(),
            modal = p.optBoolean("modal", false),
        )
        ui.messages.add(message)
        ui.toast(message.message)
        val index = withContext(Dispatchers.Default) {
            withTimeoutOrNull(120_000) { message.answer.await() } ?: -1
        }
        return JSONObject().put("index", index)
    }

    private suspend fun showQuickPick(extensionId: String, p: JSONObject): JSONObject {
        val items = mutableListOf<ExtensionQuickPickItem>()
        p.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                items += ExtensionQuickPickItem(
                    item.optString("label"),
                    item.optString("description"),
                    item.optString("detail"),
                    item.optBoolean("picked", false),
                )
            }
        }
        val quickPick = ExtensionQuickPick(
            id = state.messageSequence.getAndIncrement(),
            extensionId = extensionId,
            title = p.optString("title"),
            placeholder = p.optString("placeholder"),
            canPickMany = p.optBoolean("canPickMany", false),
            items = items,
        )
        ui.quickPicks.add(quickPick)
        val indices = withContext(Dispatchers.Default) {
            withTimeoutOrNull(120_000) { quickPick.answer.await() } ?: emptyList()
        }
        val result = JSONObject()
        if (quickPick.canPickMany) result.put("indices", JSONArray(indices))
        result.put("index", indices.firstOrNull() ?: -1)
        return result
    }

    private suspend fun showInputBox(extensionId: String, p: JSONObject): JSONObject {
        val box = ExtensionInputBox(
            id = state.messageSequence.getAndIncrement(),
            extensionId = extensionId,
            title = p.optString("title"),
            prompt = p.optString("prompt"),
            placeholder = p.optString("placeholder"),
            value = p.optString("value"),
            password = p.optBoolean("password", false),
        )
        ui.inputBoxes.add(box)
        val value = withContext(Dispatchers.Default) {
            withTimeoutOrNull(180_000) { box.answer.await() }
        }
        return JSONObject().put("value", value ?: JSONObject.NULL)
    }

    private fun progressStart(extensionId: String, p: JSONObject): JSONObject {
        val id = "p${state.messageSequence.getAndIncrement()}"
        ui.progress[id] = ExtensionProgress(
            id = id,
            extensionId = extensionId,
            title = p.optString("title", "Working"),
            cancellable = p.optBoolean("cancellable", false),
        )
        return JSONObject().put("id", id)
    }

    private fun setStatusBarItem(extensionId: String, p: JSONObject): JSONObject {
        val id = p.optString("id")
        val key = "$extensionId/$id"
        ui.statusItems[key] = ExtensionStatusItem(
            key = key,
            extensionId = extensionId,
            id = id,
            text = p.optString("text"),
            tooltip = p.optString("tooltip"),
            command = p.optString("command"),
            alignment = p.optInt("alignment", 0),
            priority = p.optInt("priority", 0),
            visible = p.optBoolean("visible", true),
        )
        return okResult()
    }
}
