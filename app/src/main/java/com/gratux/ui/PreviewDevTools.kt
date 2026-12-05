package com.gratux.ui

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import org.json.JSONTokener

private const val MAX_ENTRIES = 500
private const val MAX_HTML_CHARS = 40_000

private val DevBackground = Color(0xFF1E1E1E)
private val DevBar = Color(0xFF252526)
private val DevDivider = Color(0xFF3C3C3C)
private val DevText = Color(0xFFD4D4D4)
private val DevMuted = Color(0xFF8A8A8A)
private val DevAccent = Color(0xFF4FC1FF)
private val DevError = Color(0xFFF48771)
private val DevWarn = Color(0xFFCCA700)
private val DevOk = Color(0xFF6A9955)

class ConsoleLine(val level: String, val text: String, val source: String?)

class NetEntry(val method: String, val url: String) {
    var status by mutableStateOf("…")
}

/**
 * Everything the dev tools show. Fed by the preview WebView clients (console messages,
 * requests, errors); the list mutations all happen on the main thread.
 */
class DevToolsState {
    val console = mutableStateListOf<ConsoleLine>()
    val network = mutableStateListOf<NetEntry>()
    private val main = Handler(Looper.getMainLooper())
    private val pending = HashMap<String, NetEntry>() // main thread only

    /** level: LOG, WARNING, ERROR, DEBUG, TIP, INPUT, RESULT */
    fun log(level: String, text: String, source: String? = null) {
        console.add(ConsoleLine(level, text, source))
        while (console.size > MAX_ENTRIES) console.removeAt(0)
    }

    /** Safe to call from any thread (shouldInterceptRequest runs on a background thread). */
    fun requestStarted(method: String, url: String) {
        main.post {
            val entry = NetEntry(method, url)
            network.add(entry)
            pending[url] = entry
            while (network.size > MAX_ENTRIES) network.removeAt(0)
        }
    }

    fun requestFailed(url: String, status: String) {
        main.post {
            val entry = pending.remove(url) ?: NetEntry("GET", url).also { network.add(it) }
            entry.status = status
        }
    }

    /** Anything still waiting when the page finished loaded fine. */
    fun pageFinished() {
        main.post {
            network.forEach { if (it.status == "…") it.status = "done" }
            pending.clear()
        }
    }

    fun clearConsole() = console.clear()

    fun clearNetwork() {
        network.clear()
        pending.clear()
    }
}

private enum class DevTab(val title: String) {
    CONSOLE("Console"),
    NETWORK("Network"),
    ELEMENTS("Elements"),
    INFO("Info"),
}

/** evaluateJavascript() returns JSON; strings come back quoted and escaped. */
private fun decodeJs(raw: String?): String {
    if (raw == null || raw == "null") return ""
    return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: raw
}

/** Basic browser-style developer tools for the preview WebView. */
@Composable
fun DevToolsPanel(
    state: DevToolsState,
    webView: () -> WebView?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tab by remember { mutableStateOf(DevTab.CONSOLE) }
    var refreshToken by remember { mutableStateOf(0) }

    Column(modifier.background(DevBackground)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(DevDivider))
        Row(
            Modifier
                .fillMaxWidth()
                .height(32.dp)
                .background(DevBar)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            DevTab.values().forEach { t ->
                Box(
                    Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (tab == t) Color(0xFF37373D) else Color.Transparent)
                        .clickable { tab = t }
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Text(
                        t.title,
                        color = if (tab == t) Color.White else DevMuted,
                        fontSize = 12.sp,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            when (tab) {
                DevTab.CONSOLE -> DevIconButton(Icons.Filled.Delete, "Clear console") { state.clearConsole() }
                DevTab.NETWORK -> DevIconButton(Icons.Filled.Delete, "Clear network log") { state.clearNetwork() }
                DevTab.ELEMENTS, DevTab.INFO -> DevIconButton(Icons.Filled.Refresh, "Refresh") { refreshToken++ }
            }
            DevIconButton(Icons.Filled.Close, "Close developer tools", onClose)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DevDivider))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                DevTab.CONSOLE -> ConsoleTab(state, webView)
                DevTab.NETWORK -> NetworkTab(state)
                DevTab.ELEMENTS -> ElementsTab(webView, refreshToken)
                DevTab.INFO -> InfoTab(webView, refreshToken)
            }
        }
    }
}

@Composable
private fun DevIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(5.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = Color(0xFFBBBBBB), modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun ConsoleTab(state: DevToolsState, webView: () -> WebView?) {
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("") }

    LaunchedEffect(state.console.size) {
        if (state.console.isNotEmpty()) listState.scrollToItem(state.console.lastIndex)
    }

    fun run() {
        val code = input.trim()
        if (code.isEmpty()) return
        state.log("INPUT", "> $code")
        input = ""
        val view = webView()
        if (view == null) {
            state.log("ERROR", "No page is loaded yet.")
        } else {
            view.evaluateJavascript(code) { result -> state.log("RESULT", result ?: "undefined") }
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            items(state.console) { line ->
                val color = when (line.level) {
                    "ERROR" -> DevError
                    "WARNING" -> DevWarn
                    "RESULT" -> DevAccent
                    "INPUT" -> DevMuted
                    else -> DevText
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp)) {
                    Text(
                        line.text,
                        color = color,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (!line.source.isNullOrBlank()) {
                        Text(line.source, color = DevMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2A2A2A)))
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(DevDivider))
        Row(
            Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(">", color = DevAccent, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f)) {
                if (input.isEmpty()) {
                    Text("Run JavaScript…", color = DevMuted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    textStyle = TextStyle(color = DevText, fontSize = 12.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(DevAccent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { run() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            DevIconButton(Icons.Filled.PlayArrow, "Run") { run() }
        }
    }
}

@Composable
private fun NetworkTab(state: DevToolsState) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.network.size) {
        if (state.network.isNotEmpty()) listState.scrollToItem(state.network.lastIndex)
    }
    if (state.network.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("No requests yet. Reload the page to record them.", color = DevMuted, fontSize = 12.sp)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        items(state.network) { entry ->
            val status = entry.status
            val color = when {
                status == "…" -> DevMuted
                status == "done" -> DevOk
                status.startsWith("ERR") -> DevError
                (status.toIntOrNull() ?: 0) >= 400 -> DevError
                else -> DevOk
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(entry.method, color = DevAccent, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(38.dp))
                Text(status, color = color, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(44.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(entry.url, color = DevText, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2A2A2A)))
        }
    }
}

@Composable
private fun ElementsTab(webView: () -> WebView?, refreshToken: Int) {
    var html by remember { mutableStateOf("Loading…") }
    LaunchedEffect(refreshToken) {
        val view = webView()
        if (view == null) {
            html = "No page is loaded yet."
        } else {
            view.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                val text = decodeJs(raw)
                html = when {
                    text.isEmpty() -> "(empty document)"
                    text.length > MAX_HTML_CHARS ->
                        text.take(MAX_HTML_CHARS) + "\n\n… truncated, ${text.length} characters in total"
                    else -> text
                }
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .horizontalScroll(rememberScrollState())
            .padding(8.dp),
    ) {
        SelectionContainer {
            Text(html, color = DevText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

private const val INFO_SCRIPT = """
(function(){
  var o = {url: location.href, title: document.title, readyState: document.readyState,
           userAgent: navigator.userAgent, language: navigator.language,
           viewport: innerWidth + ' x ' + innerHeight, devicePixelRatio: String(window.devicePixelRatio)};
  try { o.localStorage = Object.keys(localStorage).length + ' keys'; } catch (e) { o.localStorage = 'not available'; }
  try { o.sessionStorage = Object.keys(sessionStorage).length + ' keys'; } catch (e) { o.sessionStorage = 'not available'; }
  try { o.cookies = document.cookie ? document.cookie.split(';').length + ' cookies' : 'none'; } catch (e) { o.cookies = 'not available'; }
  return JSON.stringify(o);
})()
"""

@Composable
private fun InfoTab(webView: () -> WebView?, refreshToken: Int) {
    var rows by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var message by remember { mutableStateOf("Loading…") }
    LaunchedEffect(refreshToken) {
        val view = webView()
        if (view == null) {
            message = "No page is loaded yet."
        } else {
            view.evaluateJavascript(INFO_SCRIPT) { raw ->
                val json = decodeJs(raw)
                val parsed = runCatching {
                    val obj = JSONObject(json)
                    obj.keys().asSequence().map { it to obj.optString(it) }.toList()
                }.getOrNull()
                if (parsed.isNullOrEmpty()) {
                    message = "Could not read page info (the page may not be ready)."
                } else {
                    rows = parsed
                }
            }
        }
    }
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(message, color = DevMuted, fontSize = 12.sp)
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)) {
        rows.forEach { (key, value) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(key, color = DevAccent, fontSize = 11.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.width(96.dp))
                SelectionContainer(Modifier.weight(1f)) {
                    Text(value, color = DevText, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}
