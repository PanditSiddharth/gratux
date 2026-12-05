package com.gratux.ui

import android.os.Handler
import android.os.Looper
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Tablet
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.math.roundToInt

/** Ports commonly used by dev servers (Vite, CRA/Next, Flask, http.server, Angular, ...). */
private val COMMON_DEV_PORTS = listOf(3000, 5173, 5174, 8080, 8000, 4200, 5000, 4000, 3001, 8888, 9000, 8081)

/** Ports offered as one-tap shortcuts in the "Open URL" dialog. */
private val QUICK_PORTS = listOf(3000, 5173, 8000, 8080)

// Toolbar metrics: the bar is exactly as tall as its buttons (+ breathing room + 1dp divider).
private val BUTTON_SIZE = 30.dp
private val TOOLBAR_HEIGHT = 38.dp

private val BarBackground = Color(0xFF252526)
private val BarDivider = Color(0xFF3C3C3C)
private val AccentBlue = Color(0xFF0E639C)
private val AccentText = Color(0xFF4FC1FF)
private val IconIdle = Color(0xFFBBBBBB)

/** Returns the first common dev-server port that accepts a connection on loopback, or null. */
private fun findDevServerPort(skipPort: Int): Int? {
    for (port in COMMON_DEV_PORTS) {
        if (port == skipPort) continue
        val open = try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 150); true }
        } catch (e: Exception) {
            false
        }
        if (open) return port
    }
    return null
}

/** "3000", ":3000", "localhost:3000", "example.com" -> a loadable URL. */
internal fun normalizePreviewUrl(input: String): String {
    val t = input.trim()
    return when {
        t.isEmpty() -> "http://127.0.0.1:3000"
        t.contains("://") -> t
        t.startsWith(":") -> "http://127.0.0.1$t"
        t.all { it.isDigit() } -> "http://127.0.0.1:$t"
        else -> "http://$t"
    }
}

private fun String.escapeHtml(): String =
    replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/**
 * "Server not reachable" page shown inside the WebView.
 *
 * Layout notes: the body is a flex container with `min-height: 100vh` and the card uses
 * `margin: auto`, so it is centred when there is room and scrolls from the top when there is
 * not (a plain `height: 100vh; align-items: center` clipped the top of the card in landscape).
 * In short, wide viewports (landscape) the card switches to two columns.
 */
private fun buildErrorPage(failingUrl: String, errDesc: String): String = """
    <!DOCTYPE html>
    <html>
    <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>
            * { box-sizing: border-box; }
            html, body { margin: 0; padding: 0; }
            body {
                background-color: #1E1E1E;
                color: #D4D4D4;
                font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
                display: flex;
                min-height: 100vh;
                padding: 16px;
            }
            .card {
                margin: auto;
                width: 100%;
                max-width: 440px;
                background-color: #252526;
                border: 1px solid #3C3C3C;
                border-radius: 8px;
                padding: 22px;
                box-shadow: 0 4px 16px rgba(0,0,0,0.5);
                text-align: center;
            }
            h2 { color: #4FC1FF; margin: 0 0 10px 0; font-size: 18px; font-weight: 600; }
            p { color: #9A9A9A; font-size: 13px; line-height: 1.5; word-break: break-all; margin: 0 0 14px 0; }
            .badge {
                display: inline-block;
                background-color: #3A2323;
                color: #F48771;
                font-family: monospace;
                font-size: 11px;
                padding: 4px 8px;
                border-radius: 4px;
                margin-bottom: 14px;
                border: 1px solid #5A3333;
            }
            .hint {
                background-color: #2D2D30;
                border-left: 3px solid #0E639C;
                padding: 10px 12px;
                text-align: left;
                font-size: 12px;
                color: #CCCCCC;
                border-radius: 0 4px 4px 0;
                margin-bottom: 16px;
            }
            .btn {
                background-color: #0E639C;
                color: white;
                border: none;
                padding: 10px 18px;
                border-radius: 4px;
                font-size: 13px;
                font-weight: 500;
            }
            .btn:active { background-color: #1177BB; }
            @media (max-height: 480px) and (min-width: 520px) {
                .card {
                    max-width: 780px;
                    padding: 16px 20px;
                    display: grid;
                    grid-template-columns: 1fr 1fr;
                    gap: 0 24px;
                    align-items: center;
                    text-align: left;
                }
                h2 { font-size: 16px; margin-bottom: 6px; }
                .hint { margin-bottom: 12px; }
            }
        </style>
    </head>
    <body>
        <div class="card">
            <div class="info">
                <h2>Gratux Dev Server Unavailable</h2>
                <p>Unable to connect to <b>${failingUrl.escapeHtml()}</b>.</p>
                <div class="badge">${errDesc.escapeHtml()}</div>
            </div>
            <div class="actions">
                <div class="hint">
                    <b>Tip:</b> Make sure your local development server is running in the terminal (e.g. <code>npm run dev</code> or <code>python3 -m http.server 3000</code>).
                </div>
                <button class="btn" onclick="GratuxPreview.retry()">Retry Connection</button>
            </div>
        </div>
    </body>
    </html>
""".trimIndent()

/** Exposed to the error page so its Retry button reloads the URL that failed (not the error page). */
private class PreviewBridge(private val onRetry: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun retry() {
        main.post { onRetry() }
    }
}

/**
 * In-app preview panel for localhost servers with device emulation.
 *
 * Layout: one slim toolbar (device, rotate, scale, link, refresh, dev tools, full screen, close)
 * and the page below it. The link button opens a small "Open URL" dialog.
 *
 * Device emulation: the page is laid out at the emulated device width (375 / 768 / 1280 CSS px,
 * swapped in landscape) by setting the viewport, and the WebView scales that layout to fit the
 * panel. The page therefore always fills the panel width (no empty strip on the right). When the
 * panel is wider than the device (phone preview in a wide panel) the page is centred instead.
 *
 * When opened without a specific file (url path is "/") and [autoDetect] is true, it first
 * looks for a running dev server (npm run dev, flask, http.server ...) on common local ports
 * and previews that; otherwise it falls back to the workspace static server.
 *
 * [isFullScreen] is owned by the caller (so Back / `gratux preview fullscreen` stay in sync);
 * [reloadKey] forces the url to be loaded again even when it did not change.
 * [sideDocked] is true when the panel sits beside the editor (landscape); the toolbar then does
 * not start the vertical resize drag, because the caller resizes it with a vertical divider.
 * [control] carries the `gratux preview reload|devtools|device|rotate` commands, whose state
 * (device, rotation, developer tools) lives inside this panel.
 */
@Composable
fun PreviewPanel(
    url: String,
    staticServer: com.gratux.linux.StaticServer,
    workspace: com.gratux.linux.Workspace,
    onClose: () -> Unit,
    scope: CoroutineScope,
    onDragStart: () -> Unit = {},
    onResize: (Float) -> Unit = {},
    onFullScreen: (Boolean) -> Unit = {},
    isFullScreen: Boolean = false,
    autoDetect: Boolean = true,
    reloadKey: Int = 0,
    sideDocked: Boolean = false,
    control: PreviewControl? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var deviceType by remember { mutableStateOf(DeviceType.MOBILE) }
    var rotation by remember { mutableStateOf(Rotation.PORTRAIT) }
    val webViewClientWrapper = remember { WebViewClientWrapper() }
    val devTools = remember { DevToolsState() }
    var showDevTools by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf(url) }
    var showUrlDialog by remember { mutableStateOf(false) }

    // Commands from the shell (`gratux preview reload|devtools|device|rotate`). A command sent
    // while the panel was closed is applied as soon as the panel exists.
    LaunchedEffect(control?.seq) {
        val c = control ?: return@LaunchedEffect
        if (c.seq == c.handled) return@LaunchedEffect
        c.handled = c.seq
        val arg = c.arg.trim().lowercase()
        when (c.action) {
            "reload" -> webViewClientWrapper.reload()
            "devtools" -> showDevTools = when (arg) {
                "on", "show", "open" -> true
                "off", "hide", "close" -> false
                else -> !showDevTools
            }
            "device" -> deviceType = when (arg) {
                "tablet" -> DeviceType.TABLET
                "desktop" -> DeviceType.DESKTOP
                else -> DeviceType.MOBILE
            }
            "rotate" -> rotation = when (arg) {
                "portrait" -> Rotation.PORTRAIT
                "landscape" -> Rotation.LANDSCAPE
                else -> if (rotation == Rotation.PORTRAIT) Rotation.LANDSCAPE else Rotation.PORTRAIT
            }
        }
    }
    // Report the panel state back for `gratux status`.
    LaunchedEffect(control, deviceType, rotation, showDevTools) {
        control?.let {
            it.device = deviceType.name.lowercase()
            it.orientation = rotation.name.lowercase()
            it.devToolsOpen = showDevTools
        }
    }

    // CSS width of the emulated device (rotation already applied).
    val cssWidth = remember(deviceType, rotation) {
        val (w, _) = when (deviceType) {
            DeviceType.MOBILE -> rotation.dimensions(375, 667) // iPhone SE size
            DeviceType.TABLET -> rotation.dimensions(768, 1024) // iPad size
            DeviceType.DESKTOP -> rotation.dimensions(1280, 800) // Laptop size
            DeviceType.CUSTOM -> rotation.dimensions(375, 667)
        }
        w
    }

    // Size of the area the WebView lives in. The WebView is as wide as the device (capped to the
    // area) and centred, so there is never an empty strip on one side only.
    var areaPx by remember { mutableStateOf(IntSize.Zero) }
    val areaWidthDp = with(density) { areaPx.width.toDp() }
    val viewWidthDp = if (areaPx.width > 0) minOf(areaWidthDp, cssWidth.dp) else 0.dp
    val scale = if (areaPx.width > 0) (viewWidthDp.value / cssWidth).coerceIn(0.05f, 1f) else 1f

    // NOTE: this must NOT be called `loadUrl`. Inside `WebView(ctx).apply { }` a local
    // function named loadUrl shadows WebView.loadUrl, so the WebView never loaded anything
    // (that was the blank white screen).
    fun navigate(target: String) {
        val u = normalizePreviewUrl(target)
        address = u
        webViewClientWrapper.load(u)
    }

    // Load (or reload) whenever the incoming url changes. For a "root" preview, prefer a
    // running dev server (localhost:3000, 5173, ...) over the static workspace server.
    LaunchedEffect(url, reloadKey) {
        var target = url
        val path = android.net.Uri.parse(url).path.orEmpty()
        if (autoDetect && (path.isEmpty() || path == "/")) {
            val ownPort = android.net.Uri.parse(url).port
            val devPort = withContext(Dispatchers.IO) { findDevServerPort(ownPort) }
            if (devPort != null) {
                target = "http://127.0.0.1:$devPort/"
                Toast.makeText(context, "Dev server found on port $devPort", Toast.LENGTH_SHORT).show()
            }
        }
        navigate(target)
    }

    Column(modifier = modifier
        .background(Color(0xFF1E1E1E))
        .fillMaxWidth()
    ) {
        DeviceToolbar(
            deviceType = deviceType,
            rotation = rotation,
            onDeviceChange = { deviceType = it },
            onRotationChange = { rotation = it },
            onRefresh = { webViewClientWrapper.reload() },
            onClose = onClose,
            onEditUrl = { showUrlDialog = true },
            isFullScreen = isFullScreen,
            onToggleFullScreen = { onFullScreen(!isFullScreen) },
            scale = scale,
            onDragStart = onDragStart,
            onResize = onResize,
            dragEnabled = !sideDocked,
            devToolsActive = showDevTools,
            onToggleDevTools = { showDevTools = !showDevTools },
        )

        // Preview WebView
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color(0xFF0D0D0D))
                .onSizeChanged { areaPx = it },
            contentAlignment = Alignment.TopCenter,
        ) {
            AndroidView(
                factory = { ctx ->
                    val webView = WebView(ctx).apply {
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            // Wide viewport + overview: a page that asks for width=1280 is laid out
                            // at 1280 CSS px and scaled down to fit the WebView width.
                            loadWithOverviewMode = true
                            useWideViewPort = true
                            supportZoom()
                            builtInZoomControls = false
                            displayZoomControls = false
                            allowFileAccess = false
                            allowContentAccess = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            cacheMode = WebSettings.LOAD_NO_CACHE
                            userAgentString = deviceType.userAgent(rotation)
                        }
                        addJavascriptInterface(
                            PreviewBridge { webViewClientWrapper.retryFailed() },
                            "GratuxPreview",
                        )
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest,
                            ): WebResourceResponse? {
                                // Called on a background thread; only records the request.
                                devTools.requestStarted(request.method ?: "GET", request.url.toString())
                                return null
                            }

                            override fun onPageFinished(view: WebView, url: String?) {
                                super.onPageFinished(view, url)
                                devTools.pageFinished()
                                webViewClientWrapper.applyViewport()
                            }

                            override fun onPageCommitVisible(view: WebView, url: String?) {
                                super.onPageCommitVisible(view, url)
                                webViewClientWrapper.applyViewport()
                            }

                            override fun onReceivedHttpError(
                                view: WebView,
                                request: WebResourceRequest,
                                errorResponse: WebResourceResponse,
                            ) {
                                super.onReceivedHttpError(view, request, errorResponse)
                                devTools.requestFailed(request.url.toString(), errorResponse.statusCode.toString())
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                super.onReceivedError(view, request, error)
                                val failingUrl = request.url?.toString() ?: "target URL"
                                val errDesc = error.description?.toString() ?: "Connection refused"
                                devTools.requestFailed(failingUrl, "ERR")
                                if (request.isForMainFrame) {
                                    devTools.log("ERROR", "Failed to load $failingUrl: $errDesc")
                                    webViewClientWrapper.errorShown = true
                                    webViewClientWrapper.lastFailingUrl = failingUrl
                                    view.loadDataWithBaseURL(
                                        null,
                                        buildErrorPage(failingUrl, errDesc),
                                        "text/html",
                                        "UTF-8",
                                        null,
                                    )
                                }
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                val source = message.sourceId()
                                    ?.substringAfterLast('/')
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { "$it:${message.lineNumber()}" }
                                devTools.log(message.messageLevel().name, message.message(), source)
                                return false // keep the default logcat output as well
                            }
                        }
                    }
                    webViewClientWrapper.webView = webView
                    // The URL may have been resolved before the WebView existed.
                    webViewClientWrapper.pendingUrl?.let {
                        webViewClientWrapper.pendingUrl = null
                        webView.loadUrl(it)
                    }
                    webView
                },
                update = { webView ->
                    webViewClientWrapper.cssWidth = cssWidth.toInt()
                    val ua = deviceType.userAgent(rotation)
                    if (webView.settings.userAgentString != ua) {
                        // A new user agent only applies to the next load.
                        webView.settings.userAgentString = ua
                        if (!webViewClientWrapper.errorShown) webView.reload()
                    } else {
                        webViewClientWrapper.applyViewport()
                    }
                },
                modifier = if (viewWidthDp > 0.dp) {
                    Modifier.width(viewWidthDp).fillMaxHeight()
                } else {
                    Modifier.fillMaxSize()
                },
            )
        }

        if (showDevTools) {
            DevToolsPanel(
                state = devTools,
                webView = { webViewClientWrapper.webView },
                onClose = { showDevTools = false },
                modifier = Modifier.weight(0.8f).fillMaxWidth(),
            )
        }
    }

    if (showUrlDialog) {
        OpenUrlDialog(
            initial = address,
            onDismiss = { showUrlDialog = false },
            onOpen = { value ->
                showUrlDialog = false
                navigate(value)
            },
        )
    }
}

/** Small "Open URL" dialog: the panel itself no longer carries a big address field. */
@Composable
private fun OpenUrlDialog(
    initial: String,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open URL", fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    placeholder = { Text("localhost:3000", fontSize = 13.sp) },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onOpen(draft) }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QUICK_PORTS.forEach { port ->
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF3C3C3C))
                                .clickable { onOpen(port.toString()) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(":$port", color = Color(0xFFD4D4D4), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onOpen(draft) }) { Text("Go") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Slim toolbar: exactly as tall as its buttons. Left: device / rotate / scale.
 * Right: URL, refresh, dev tools, full screen, close. Dragging the bar resizes the panel
 * vertically when [dragEnabled] is true.
 */
@Composable
fun DeviceToolbar(
    deviceType: DeviceType,
    rotation: Rotation,
    onDeviceChange: (DeviceType) -> Unit,
    onRotationChange: (Rotation) -> Unit,
    onRefresh: () -> Unit,
    onClose: () -> Unit,
    onEditUrl: () -> Unit,
    isFullScreen: Boolean,
    onToggleFullScreen: () -> Unit,
    scale: Float,
    onDragStart: () -> Unit = {},
    onResize: (Float) -> Unit = {},
    dragEnabled: Boolean = true,
    devToolsActive: Boolean = false,
    onToggleDevTools: () -> Unit = {},
) {
    val density = LocalDensity.current
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(TOOLBAR_HEIGHT)
                .background(BarBackground)
                .padding(horizontal = 6.dp)
                .then(
                    if (dragEnabled) {
                        Modifier.pointerInput(density) {
                            detectVerticalDragGestures(
                                onDragStart = { onDragStart() },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    onResize(-with(density) { dragAmount.toDp().value })
                                },
                            )
                        }
                    } else {
                        Modifier
                    }
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Drag grip handle
            Box(
                Modifier
                    .padding(horizontal = 6.dp)
                    .size(width = 14.dp, height = 3.dp)
                    .background(Color(0xFF6B6B6B), RoundedCornerShape(2.dp))
            )

            DeviceButton(DeviceType.MOBILE, deviceType == DeviceType.MOBILE, Icons.Filled.Phone) { onDeviceChange(DeviceType.MOBILE) }
            DeviceButton(DeviceType.TABLET, deviceType == DeviceType.TABLET, Icons.Filled.Tablet) { onDeviceChange(DeviceType.TABLET) }
            DeviceButton(DeviceType.DESKTOP, deviceType == DeviceType.DESKTOP, Icons.Filled.DesktopWindows) { onDeviceChange(DeviceType.DESKTOP) }

            // One rotate toggle (was two buttons): lit up while in landscape.
            ToolbarButton(
                icon = Icons.Filled.ScreenRotation,
                description = if (rotation == Rotation.PORTRAIT) "Rotate to landscape" else "Rotate to portrait",
                selected = rotation == Rotation.LANDSCAPE,
                onClick = {
                    onRotationChange(if (rotation == Rotation.PORTRAIT) Rotation.LANDSCAPE else Rotation.PORTRAIT)
                },
            )

            Text(
                "${(scale * 100).roundToInt()}%",
                color = Color(0xFF8A8A8A),
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 4.dp),
            )

            Spacer(Modifier.weight(1f))

            ToolbarButton(Icons.Filled.Link, "Open URL", onClick = onEditUrl, tint = AccentText)
            ToolbarButton(Icons.Filled.Refresh, "Refresh", onClick = onRefresh)
            ToolbarButton(
                icon = Icons.Filled.BugReport,
                description = if (devToolsActive) "Hide developer tools" else "Developer tools",
                selected = devToolsActive,
                onClick = onToggleDevTools,
            )
            ToolbarButton(
                icon = if (isFullScreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                description = if (isFullScreen) "Exit full screen" else "Full screen",
                onClick = onToggleFullScreen,
            )
            ToolbarButton(Icons.Filled.Close, "Close preview", onClick = onClose)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(BarDivider))
    }
}

/** Fixed-size rounded toolbar button (plain Box, so no hidden 48dp touch-target padding). */
@Composable
private fun ToolbarButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    tint: Color = IconIdle,
) {
    Box(
        Modifier
            .size(BUTTON_SIZE)
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) AccentBlue else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = if (selected) Color.White else tint,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Individual device button in toolbar.
 */
@Composable
fun DeviceButton(
    deviceType: DeviceType,
    selected: Boolean,
    icon: ImageVector,
    onClick: () -> Unit
) {
    ToolbarButton(
        icon = icon,
        description = deviceType.name.lowercase().replaceFirstChar { it.uppercase() },
        onClick = onClick,
        selected = selected,
    )
}

/**
 * Visual device frame overlay (phone notch, tablet bezels, etc.)
 */
@Composable
fun DeviceFrame(
    deviceType: DeviceType,
    rotation: Rotation,
    scale: Float,
    modifier: Modifier = Modifier
) {
    if (deviceType != DeviceType.DESKTOP) {
        Box(
            modifier = modifier
                .pointerInput(Unit) {}
        ) {
            // This could be enhanced with actual device frames (notch, home indicator, etc.)
            // For now, we just apply the scale transform via the WebView
        }
    }
}

enum class DeviceType(
    val widthPx: Int,
    val heightPx: Int,
    val displayName: String
) {
    MOBILE(375, 667, "Mobile"),
    TABLET(768, 1024, "Tablet"),
    DESKTOP(1280, 800, "Desktop"),
    CUSTOM(375, 667, "Custom");

    fun dimensions(portraitW: Int, portraitH: Int): Pair<Int, Int> = Rotation.PORTRAIT.dimensions(portraitW, portraitH)

    fun userAgent(rotation: Rotation): String {
        return when (this) {
            MOBILE -> "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"
            TABLET -> "Mozilla/5.0 (iPad; CPU OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"
            DESKTOP -> "Mozilla/5.0 (Macintosh; Intel Mac OS X 13_0) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Safari/605.1.15"
            CUSTOM -> "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/112.0.0.0 Mobile Safari/537.36"
        }
    }
}

enum class Rotation {
    PORTRAIT,
    LANDSCAPE;

    fun dimensions(portraitW: Int, portraitH: Int): Pair<Int, Int> = when (this) {
        PORTRAIT -> portraitW to portraitH
        LANDSCAPE -> portraitH to portraitW
    }
}

/**
 * WebViewClient wrapper to allow reload/load from Compose.
 * [pendingUrl] holds a URL requested before the WebView was created.
 * [errorShown] is true while the "server not reachable" page is displayed; reloading then
 * retries the URL that failed ([lastFailingUrl]) instead of reloading the error page itself.
 * [cssWidth] is the emulated device width that [applyViewport] pushes into the page.
 */
class WebViewClientWrapper : WebViewClient() {
    var webView: WebView? = null
    var pendingUrl: String? = null
    var lastUrl: String? = null
    var lastFailingUrl: String? = null
    var errorShown: Boolean = false
    var cssWidth: Int = 375

    @Suppress("DEPRECATION")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
        webView = view
        view.loadUrl(url)
        return true
    }

    fun reload() {
        if (errorShown) {
            retryFailed()
        } else {
            webView?.reload()
        }
    }

    fun retryFailed() {
        val target = lastFailingUrl ?: lastUrl ?: return
        load(target)
    }

    fun load(url: String) {
        errorShown = false
        lastUrl = url
        val view = webView
        if (view == null) pendingUrl = url else view.loadUrl(url)
    }

    /**
     * Lay the page out at the emulated device width. Without an initial-scale the wide-viewport
     * WebView scales the layout to fit its own width, so the page fills the panel. Not applied
     * to the error page, which has its own responsive layout.
     */
    fun applyViewport() {
        val view = webView ?: return
        if (errorShown) return
        val script = "(function(){" +
            "var h=document.head||document.documentElement;if(!h)return;" +
            "var m=document.querySelector('meta[name=viewport]');" +
            "if(!m){m=document.createElement('meta');m.setAttribute('name','viewport');h.appendChild(m);}" +
            "m.setAttribute('content','width=$cssWidth');" +
            "})();"
        view.evaluateJavascript(script, null)
    }
}
