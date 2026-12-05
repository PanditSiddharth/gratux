package com.gratux.ui

import android.app.Dialog
import android.net.Uri
import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.MimeTypeMap
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.gratux.extensions.ExtensionMessage
import com.gratux.extensions.ExtensionProgress
import com.gratux.extensions.ExtensionPermissionRequest
import com.gratux.extensions.ExtensionQuickPick
import com.gratux.extensions.ExtensionRuntime
import com.gratux.extensions.ExtensionStatusItem
import com.gratux.extensions.ExtensionUiState
import com.gratux.extensions.WorkspaceFileServer
import com.gratux.extensions.Permissions
import org.json.JSONObject
import java.io.ByteArrayInputStream

/** Status-bar entries contributed by extensions. */
@Composable
fun ExtensionStatusBarRow(ui: ExtensionUiState, onCommand: (String) -> Unit) {
    val items = ui.statusBarItems().filter { it.visible && it.text.isNotBlank() }
    if (items.isEmpty()) return
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF007ACC))
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            Text(
                item.text,
                color = Color.White,
                fontSize = 9.sp,
                modifier = Modifier
                    .clickable(enabled = item.command.isNotBlank()) { onCommand(item.command) }
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

/** Message boxes, quick picks, input boxes and progress notifications. */
@Composable
fun ExtensionDialogHost(ui: ExtensionUiState, runtime: ExtensionRuntime) {
    ui.permissionRequests.firstOrNull()?.let { request ->
        ExtensionPermissionDialog(ui, request)
    }
    ui.messages.firstOrNull()?.let { message ->
        MessageDialog(ui, message)
    }
    ui.quickPicks.firstOrNull()?.let { pick ->
        QuickPickDialog(ui, pick)
    }
    ui.inputBoxes.firstOrNull()?.let { box ->
        InputDialog(ui, box)
    }
    ui.progress.values.firstOrNull()?.let { progress ->
        ProgressCard(ui, runtime, progress)
    }
}

@Composable
private fun ExtensionPermissionDialog(ui: ExtensionUiState, request: ExtensionPermissionRequest) {
    AlertDialog(
        onDismissRequest = { ui.answerPermission(request.id, false) },
        title = { Text("${request.extensionName} needs access", fontSize = 14.sp) },
        text = {
            Column {
                Text(request.label, fontSize = 12.sp)
                if (request.description.isNotBlank()) {
                    Text(request.description, fontSize = 11.sp, color = Color(0xFF9A9A9A))
                }
                Text(
                    "This permission will be remembered for this extension. You can revoke it in Extensions.",
                    fontSize = 10.sp,
                    color = Color(0xFF858585),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { ui.answerPermission(request.id, true) }) { Text("Allow") }
        },
        dismissButton = {
            TextButton(onClick = { ui.answerPermission(request.id, false) }) { Text("Not now") }
        },
    )
}

@Composable
private fun MessageDialog(ui: ExtensionUiState, message: ExtensionMessage) {
    AlertDialog(
        onDismissRequest = { ui.answerMessage(message.id, -1) },
        title = { Text(message.message, fontSize = 14.sp) },
        text = {
            Column {
                if (message.detail.isNotBlank()) {
                    Text(message.detail, fontSize = 11.sp, color = Color(0xFF9A9A9A))
                }
            }
        },
        confirmButton = {
            if (message.items.isEmpty()) {
                TextButton(onClick = { ui.answerMessage(message.id, -1) }) { Text("OK") }
            } else {
                Row {
                    message.items.forEachIndexed { index, item ->
                        TextButton(onClick = { ui.answerMessage(message.id, index) }) { Text(item) }
                    }
                }
            }
        },
        dismissButton = if (message.items.isNotEmpty()) {
            { TextButton(onClick = { ui.answerMessage(message.id, -1) }) { Text("Cancel") } }
        } else null,
    )
}

@Composable
private fun QuickPickDialog(ui: ExtensionUiState, pick: ExtensionQuickPick) {
    val selected = remember(pick.id) { mutableStateMapOf<Int, Boolean>() }
    AlertDialog(
        onDismissRequest = { ui.answerQuickPick(pick.id, emptyList()) },
        title = {
            Column {
                Text(pick.title.ifBlank { "Select" }, fontSize = 14.sp)
                if (pick.placeholder.isNotBlank()) {
                    Text(pick.placeholder, fontSize = 10.sp, color = Color(0xFF9A9A9A))
                }
            }
        },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                pick.items.forEachIndexed { index, item ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (pick.canPickMany) {
                                    selected[index] = !(selected[index] ?: item.picked)
                                } else {
                                    ui.answerQuickPick(pick.id, listOf(index))
                                }
                            }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (pick.canPickMany) {
                            Checkbox(
                                checked = selected[index] ?: item.picked,
                                onCheckedChange = { selected[index] = it },
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(item.label, fontSize = 12.sp, color = Color(0xFFD4D4D4))
                            if (item.description.isNotBlank()) {
                                Text(item.description, fontSize = 10.sp, color = Color(0xFF9A9A9A))
                            }
                            if (item.detail.isNotBlank()) {
                                Text(item.detail, fontSize = 10.sp, color = Color(0xFF858585))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (pick.canPickMany) {
                TextButton(onClick = {
                    val indices = pick.items.indices.filter { selected[it] == true }
                    ui.answerQuickPick(pick.id, indices)
                }) { Text("OK") }
            }
        },
        dismissButton = {
            TextButton(onClick = { ui.answerQuickPick(pick.id, emptyList()) }) { Text("Cancel") }
        },
    )
}

@Composable
private fun InputDialog(ui: ExtensionUiState, box: com.gratux.extensions.ExtensionInputBox) {
    var value by remember(box.id) { mutableStateOf(box.value) }
    AlertDialog(
        onDismissRequest = { ui.answerInput(box.id, null) },
        title = { Text(box.title.ifBlank { "Input" }, fontSize = 14.sp) },
        text = {
            Column {
                if (box.prompt.isNotBlank()) {
                    Text(box.prompt, fontSize = 11.sp, color = Color(0xFF9A9A9A))
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    placeholder = { Text(box.placeholder, fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { ui.answerInput(box.id, value) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = { ui.answerInput(box.id, null) }) { Text("Cancel") } },
    )
}

@Composable
private fun ProgressCard(ui: ExtensionUiState, runtime: ExtensionRuntime, progress: ExtensionProgress) {
    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        androidx.compose.material3.Surface(
            color = Color(0xFF2D2D30),
            shape = RoundedCornerShape(8.dp),
            tonalElevation = 6.dp,
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(progress.title, color = Color(0xFFD4D4D4), fontSize = 12.sp)
                    if (progress.message.isNotBlank()) {
                        Text(progress.message, color = Color(0xFF9A9A9A), fontSize = 10.sp)
                    }
                }
                if (progress.cancellable) {
                    TextButton(onClick = { runtime.cancelProgress(progress.id) }) { Text("Cancel", fontSize = 11.sp) }
                }
            }
        }
    }
}

/** Output panel for `window.createOutputChannel()`. */
@Composable
fun ExtensionOutputPanel(ui: ExtensionUiState, modifier: Modifier = Modifier) {
    @Suppress("UNUSED_VARIABLE") val revision = ui.outputRevision
    val channel = ui.activeOutputId?.let { ui.outputChannels[it] } ?: return
    Column(modifier.background(Color(0xFF1E1E1E))) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF2D2D30)).padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(channel.name, color = Color(0xFFD4D4D4), fontSize = 11.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                channel.lines.clear()
                ui.outputRevision++
            }) { Text("Clear", fontSize = 10.sp) }
            TextButton(onClick = { ui.activeOutputId = null }) { Text("Close", fontSize = 10.sp) }
        }
        HorizontalDivider(color = Color(0xFF3C3C3C))
        SelectionContainer {
            Text(
                channel.lines.toString(),
                color = Color(0xFFD4D4D4),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp),
            )
        }
    }
}

/**
 * Renders one contributed view. The extension supplies inline HTML through
 * `webview.html`; messages travel both ways with the small `acquireGratuxApi()`
 * helper injected into the page (postMessage / message event).
 *
 * [fileServer] streams workspace files and user-picked Android documents (with Range support)
 * from the app's `__file__` and `__document__` routes.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ExtensionViewPanel(
    ui: ExtensionUiState,
    runtime: ExtensionRuntime,
    modifier: Modifier = Modifier,
    fileServer: WorkspaceFileServer? = null,
) {
    val viewId = ui.activeViewId
    val view = ui.views.firstOrNull { it.viewId == viewId } ?: return
    val html = ui.viewHtml[view.viewId] ?: ""
    @Suppress("UNUSED_VARIABLE") val revision = ui.viewRevision
    var webView by remember(view.viewId) { mutableStateOf<WebView?>(null) }
    // null = nothing loaded yet, so an empty/stale html does not get treated as "already shown".
    var loadedHtml by remember(view.viewId) { mutableStateOf<String?>(null) }
    // Track which WebView the html was loaded into: a recreated AndroidView needs a reload
    // even when the html string itself did not change.
    var loadedFor by remember(view.viewId) { mutableStateOf<WebView?>(null) }
    var fullScreenDialog by remember(view.viewId) { mutableStateOf<Dialog?>(null) }
    var fullScreenCallback by remember(view.viewId) { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    var fileChooserCallback by remember(view.viewId) { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var fileChooserAllowsMultiple by remember(view.viewId) { mutableStateOf(false) }
    var navigationRevision by remember(view.viewId) { mutableStateOf(0) }
    @Suppress("UNUSED_VARIABLE") val navigationState = navigationRevision
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val callback = fileChooserCallback
        fileChooserCallback = null
        callback?.onReceiveValue(
            when {
                uris.isEmpty() -> null
                fileChooserAllowsMultiple -> uris.toTypedArray()
                else -> arrayOf(uris.first())
            },
        )
    }

    LaunchedEffect(view.viewId) { runtime.openView(view.viewId) }

    fun closeFullScreen() {
        val dialog = fullScreenDialog ?: return
        fullScreenDialog = null
        val callback = fullScreenCallback
        fullScreenCallback = null
        dialog.setOnDismissListener(null)
        dialog.dismiss()
        callback?.onCustomViewHidden()
    }

    // Route extension -> page messages to the live WebView. This effect may restart when
    // the AndroidView instance appears; it must never own the WebView lifecycle, otherwise
    // the first state change would dispose (and destroy) the freshly created WebView.
    DisposableEffect(view.viewId, webView) {
        val target = webView
        if (target == null) {
            onDispose { }
        } else {
            val sink: (String, Any?) -> Boolean = { id, message ->
                if (id != view.viewId) {
                    false
                } else {
                    val json = JSONObject.quote(message?.toString() ?: "null")
                    runCatching {
                        target.evaluateJavascript(
                            "window.dispatchEvent(new MessageEvent('message',{data:JSON.parse($json)}));",
                            null,
                        )
                    }.onFailure {
                        android.util.Log.e("GratuxWebView", "Could not deliver a message to ${view.viewId}", it)
                    }.isSuccess
                }
            }
            ui.viewMessageSink = sink
            onDispose {
                if (ui.viewMessageSink === sink) ui.viewMessageSink = null
            }
        }
    }

    // Panel-scoped state (dialogs, pending file chooser) is released when the panel is
    // really closed or another view replaces it. The WebView itself is destroyed by
    // AndroidView's onRelease below.
    DisposableEffect(view.viewId) {
        onDispose {
            fullScreenDialog?.let { dialog ->
                dialog.setOnDismissListener(null)
                dialog.dismiss()
            }
            fullScreenDialog = null
            fullScreenCallback?.onCustomViewHidden()
            fullScreenCallback = null
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = null
            runtime.closeView(view.viewId)
        }
    }

    Column(modifier.fillMaxSize().background(Color(0xFF1E1E1E))) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF2D2D30)).padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(view.title, color = Color(0xFFD4D4D4), fontSize = 11.sp, modifier = Modifier.weight(1f))
            androidx.compose.material3.IconButton(
                onClick = { runtime.closeView(view.viewId) },
            ) {
                androidx.compose.material3.Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Close extension view",
                    tint = Color(0xFFD4D4D4),
                )
            }
        }
        AndroidView(
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(0xFF1E1E1E.toInt())
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    // The player/preview pages call play() after their data arrives; that is
                    // not a WebView user gesture, so keep media autoplay allowed.
                    settings.mediaPlaybackRequiresUserGesture = false
                    WebView.setWebContentsDebuggingEnabled(true)
                    // Desktop-oriented extension pages (marketplace, dashboards, ...) render
                    // cropped to the left without a wide viewport. Honor the page viewport and
                    // zoom out so the full width fits the dialog instead of being cut off; pinch
                    // zoom stays available to read detail. This makes desktop layouts usable.
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    settings.userAgentString =
                        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/112.0.0.0 Mobile Safari/537.36"
                    // A view page announces itself with a `ready` message; the extension only
                    // starts delivering the file after receiving it. A page whose bridge was
                    // missing marked itself announced without posting anything, so the
                    // extension waited forever and the panel stayed empty (PDF/video/HTML).
                    // Track reported readiness and send one host-side `ready` per load if the
                    // page stayed quiet.
                    var readyReported = false
                    var readyFallback: Runnable? = null
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun postMessage(json: String) {
                                val parsed = runCatching { JSONObject(json) }.getOrNull()
                                if (parsed?.optString("type") == "ready") readyReported = true
                                Handler(Looper.getMainLooper()).post {
                                    runtime.onViewHostMessage(view.viewId, parsed ?: json)
                                }
                            }
                        },
                        "GratuxView",
                    )
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                            val level = if (message.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                                "error"
                            } else {
                                "info"
                            }
                            logWebView(ui, view.extensionId, level, "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                            return true
                        }

                        override fun onShowFileChooser(
                            webView: WebView?,
                            filePathCallback: ValueCallback<Array<Uri>>?,
                            fileChooserParams: FileChooserParams?,
                        ): Boolean {
                            if (filePathCallback == null || fileChooserParams == null) return false
                            fileChooserCallback?.onReceiveValue(null)
                            fileChooserCallback = filePathCallback
                            fileChooserAllowsMultiple = fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                            val acceptedTypes = fileChooserParams.acceptTypes.filter { it.isNotBlank() }
                                .ifEmpty { listOf("*/*") }
                            filePicker.launch(acceptedTypes.toTypedArray())
                            return true
                        }

                        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                            if (view == null || fullScreenDialog != null) {
                                callback?.onCustomViewHidden()
                                return
                            }
                            val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
                            val container = FrameLayout(context)
                            container.addView(
                                view,
                                FrameLayout.LayoutParams(
                                    FrameLayout.LayoutParams.MATCH_PARENT,
                                    FrameLayout.LayoutParams.MATCH_PARENT,
                                ),
                            )
                            // HTML video fullscreen has no chrome of its own. Without an
                            // explicit exit a black/audio-only fullscreen surface looked like
                            // a frozen app: back worked, but no visible control did.
                            val density = context.resources.displayMetrics.density
                            val closeFullscreen = android.widget.Button(context).apply {
                                text = "Close"
                                setTextColor(0xFFFFFFFF.toInt())
                                setBackgroundColor(0xCC000000.toInt())
                                setOnClickListener { closeFullScreen() }
                            }
                            container.addView(
                                closeFullscreen,
                                FrameLayout.LayoutParams(
                                    FrameLayout.LayoutParams.WRAP_CONTENT,
                                    FrameLayout.LayoutParams.WRAP_CONTENT,
                                    android.view.Gravity.TOP or android.view.Gravity.END,
                                ).apply {
                                    topMargin = (20 * density).toInt()
                                    rightMargin = (16 * density).toInt()
                                },
                            )
                            dialog.setContentView(container)
                            fullScreenDialog = dialog
                            fullScreenCallback = callback
                            dialog.setOnDismissListener {
                                if (fullScreenDialog === dialog) {
                                    fullScreenDialog = null
                                    val activeCallback = fullScreenCallback
                                    fullScreenCallback = null
                                    activeCallback?.onCustomViewHidden()
                                }
                            }
                            dialog.show()
                        }

                        override fun onHideCustomView() {
                            closeFullScreen()
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            w: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val uri = request?.url ?: return null
                            if (uri.host == WEBVIEW_ASSET_HOST) {
                                val segments = uri.pathSegments
                                if (segments.firstOrNull() != view.extensionId) {
                                    return deniedResponse(404, "Not found")
                                }
                                // Workspace file streaming: /<extensionId>/__file__/<absolute path>
                                if (segments.getOrNull(1) == WORKSPACE_FILE_SEGMENT) {
                                    val server = fileServer
                                        ?: return deniedResponse(404, "File streaming is not available")
                                    val target = server.resolve(
                                        view.extensionId,
                                        "/" + segments.drop(2).joinToString("/"),
                                    ) ?: return deniedResponse(
                                        403,
                                        "The file is outside the workspace, or filesystem.read was not granted",
                                    )
                                    val range = request?.requestHeaders?.entries
                                        ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                                        ?.value
                                    return runCatching { server.respond(target, range) }
                                        .getOrElse {
                                            logWebView(ui, view.extensionId, "error", "Video stream failed: ${it.message}")
                                            deniedResponse(404, "Could not open the file")
                                        }
                                }
                                if (segments.getOrNull(1) == DOCUMENT_FILE_SEGMENT) {
                                    val server = fileServer
                                        ?: return deniedResponse(404, "Document streaming is not available")
                                    val documentUri = uri.getQueryParameter("uri")
                                        ?: return deniedResponse(400, "Document URI is missing")
                                    if (!server.canReadDocument(view.extensionId, documentUri)) {
                                        return deniedResponse(403, "The extension does not have permission to read this document")
                                    }
                                    val range = request?.requestHeaders?.entries
                                        ?.firstOrNull { it.key.equals("Range", ignoreCase = true) }
                                        ?.value
                                    return runCatching {
                                        server.respondDocument(view.extensionId, documentUri, range)
                                    }.getOrElse {
                                        logWebView(ui, view.extensionId, "error", "Document stream failed: ${it.message}")
                                        deniedResponse(404, "Could not open the selected document")
                                    }
                                }
                                val file = runtime.resolveWebviewAsset(
                                    view.extensionId,
                                    segments.drop(1).joinToString("/"),
                                ) ?: return deniedResponse(404, "Resource not found")
                                val mimeType = MimeTypeMap.getSingleton()
                                    .getMimeTypeFromExtension(file.extension.lowercase())
                                    ?: "application/octet-stream"
                                return runCatching {
                                    WebResourceResponse(mimeType, null, file.inputStream())
                                }.getOrElse {
                                    logWebView(ui, view.extensionId, "error", "Could not load ${uri.path}: ${it.message}")
                                    deniedResponse(404, "Resource not found")
                                }
                            }
                            if ((uri.scheme == "https" || uri.scheme == "http") &&
                                !runtime.canLoadRemoteViewContent(view.extensionId)
                            ) {
                                return deniedResponse(403, "Declare and grant network.request to load remote content")
                            }
                            return null
                        }

                        override fun onPageStarted(w: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            readyReported = false
                            readyFallback?.let { w?.removeCallbacks(it) }
                            readyFallback = null
                            // Define the bridge as soon as the document starts as well; the HTML
                            // is normally injected by withViewBridge(), but this covers reloads
                            // and pages whose own script runs very early.
                            w?.evaluateJavascript(VIEW_BRIDGE_JS, null)
                        }

                        override fun onPageFinished(w: WebView?, url: String?) {
                            navigationRevision++
                            w?.evaluateJavascript(VIEW_BRIDGE_JS, null)
                            w?.evaluateJavascript(VIEWPORT_FIT_JS, null)
                            w?.evaluateJavascript(
                                "if(window.__gratuxOnLoad)try{window.__gratuxOnLoad();}catch(e){}",
                                null,
                            )
                            // Safety net: if the page's own ready message never arrives (older
                            // page, broken bridge), tell the extension the view is loaded so it
                            // still delivers the file.
                            if (w != null) {
                                readyFallback?.let { w.removeCallbacks(it) }
                                val fallback = Runnable {
                                    if (ui.activeViewId == view.viewId && !readyReported) {
                                        runtime.onViewHostMessage(
                                            view.viewId,
                                            JSONObject().put("type", "ready"),
                                        )
                                    }
                                }
                                readyFallback = fallback
                                w.postDelayed(fallback, 1_200)
                            }
                        }

                        override fun onReceivedError(
                            w: WebView?,
                            request: WebResourceRequest?,
                            error: android.webkit.WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) {
                                logWebView(
                                    ui,
                                    view.extensionId,
                                    "error",
                                    "WebView page load failed: ${error?.description} (${request.url})",
                                )
                            }
                        }

                        override fun onReceivedHttpError(
                            w: WebView?,
                            request: WebResourceRequest?,
                            response: WebResourceResponse?,
                        ) {
                            if ((response?.statusCode ?: 0) >= 400) {
                                logWebView(
                                    ui,
                                    view.extensionId,
                                    "error",
                                    "WebView resource returned HTTP ${response?.statusCode}: ${request?.url}",
                                )
                            }
                        }
                    }
                    webView = this
                }
            },
            update = { wv ->
                if (wv !== loadedFor || html != loadedHtml) {
                    loadedFor = wv
                    loadedHtml = html
                    if (html.isNotEmpty()) {
                        wv.loadDataWithBaseURL(
                            "https://$WEBVIEW_ASSET_HOST/${Uri.encode(view.extensionId)}/",
                            withViewBridge(html),
                            "text/html",
                            "utf-8",
                            null,
                        )
                    }
                }
            },
            onRelease = { wv -> wv.destroy() },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

private const val WEBVIEW_ASSET_HOST = "gratux.extension"

private fun logWebView(ui: ExtensionUiState, extensionId: String, level: String, message: String) {
    Handler(Looper.getMainLooper()).post { ui.log(extensionId, level, message) }
}

/** Small bridge the view page uses to post messages back to its extension. */
private const val VIEW_BRIDGE_JS =
    "window.acquireGratuxApi=function(){return {postMessage:function(m){" +
        "try{GratuxView.postMessage(JSON.stringify(m));}catch(e){}}};};"

private const val VIEWPORT_FIT_JS =
    "(function(){function fit(){var h=Math.round(window.innerHeight)+'px';" +
        "document.documentElement.style.height=h;" +
        "if(document.body)document.body.style.height=h;" +
        "var app=document.querySelector('.app');if(app)app.style.height=h;}" +
        "fit();window.addEventListener('resize',fit,{passive:true});})();"

/**
 * Puts the view bridge at the very start of the document.
 *
 * `onPageStarted` + `evaluateJavascript` was not enough: the page's own inline script can
 * run before that eval, so `acquireGratuxApi` was still undefined when the page sent
 * `ready`/`reload`/`pick`. Those messages were dropped and the panel's buttons looked dead.
 * Injecting the script into the HTML makes it deterministic.
 */
private fun withViewBridge(html: String): String {
    val tag = "<script>$VIEW_BRIDGE_JS</script>"
    val head = Regex("(?i)<head(?:\\s[^>]*)?>").find(html)
    if (head != null) {
        val at = head.range.last + 1
        return html.substring(0, at) + tag + html.substring(at)
    }
    val root = Regex("(?i)<html[^>]*>").find(html)
    if (root != null) {
        val at = root.range.last + 1
        return html.substring(0, at) + "<head>$tag</head>" + html.substring(at)
    }
    return "<head>$tag</head>$html"
}

/** Path segment after the extension id that selects workspace file streaming. */
private const val WORKSPACE_FILE_SEGMENT = "__file__"
private const val DOCUMENT_FILE_SEGMENT = "__document__"

private fun deniedResponse(status: Int, message: String): WebResourceResponse =
    WebResourceResponse(
        "text/plain",
        "UTF-8",
        status,
        if (status == 403) "Forbidden" else "Not Found",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(message.toByteArray(Charsets.UTF_8)),
    )
