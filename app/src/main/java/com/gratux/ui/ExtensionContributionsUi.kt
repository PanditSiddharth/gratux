package com.gratux.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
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
import com.gratux.extensions.ExtensionQuickPick
import com.gratux.extensions.ExtensionRuntime
import com.gratux.extensions.ExtensionStatusItem
import com.gratux.extensions.ExtensionUiState
import org.json.JSONObject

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
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ExtensionViewPanel(ui: ExtensionUiState, runtime: ExtensionRuntime, modifier: Modifier = Modifier) {
    val viewId = ui.activeViewId
    val view = ui.views.firstOrNull { it.viewId == viewId } ?: return
    val html = ui.viewHtml[view.viewId] ?: ""
    @Suppress("UNUSED_VARIABLE") val revision = ui.viewRevision
    var webView by remember(view.viewId) { mutableStateOf<WebView?>(null) }
    var loadedHash by remember(view.viewId) { mutableStateOf(0) }

    LaunchedEffect(view.viewId) { runtime.openView(view.viewId) }

    DisposableEffect(view.viewId, webView) {
        ui.viewMessageSink = { id, message ->
            if (id == view.viewId) {
                val json = JSONObject.quote(message?.toString() ?: "null")
                webView?.evaluateJavascript(
                    "window.dispatchEvent(new MessageEvent('message',{data:JSON.parse($json)}));",
                    null,
                )
            }
        }
        onDispose {
            ui.viewMessageSink = null
            webView?.destroy()
            webView = null
            runtime.closeView(view.viewId)
        }
    }

    Column(modifier.background(Color(0xFF1E1E1E))) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFF2D2D30)).padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(view.title, color = Color(0xFFD4D4D4), fontSize = 11.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { runtime.closeView(view.viewId) }) { Text("Close", fontSize = 10.sp) }
        }
        AndroidView(
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    WebView.setWebContentsDebuggingEnabled(true)
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun postMessage(json: String) {
                                Handler(Looper.getMainLooper()).post {
                                    runtime.onViewHostMessage(view.viewId, runCatching { JSONObject(json) }.getOrNull() ?: json)
                                }
                            }
                        },
                        "GratuxView",
                    )
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(w: WebView?, url: String?) {
                            w?.evaluateJavascript(
                                "window.acquireGratuxApi=function(){return {postMessage:function(m){" +
                                    "try{GratuxView.postMessage(JSON.stringify(m));}catch(e){}}};};",
                                null,
                            )
                            w?.evaluateJavascript(
                                "if(window.__gratuxOnLoad)try{window.__gratuxOnLoad();}catch(e){}",
                                null,
                            )
                        }
                    }
                    webView = this
                }
            },
            update = { wv ->
                val hash = html.hashCode()
                if (hash != loadedHash) {
                    loadedHash = hash
                    wv.loadDataWithBaseURL("https://gratux.extension/", html, "text/html", "utf-8", null)
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}
