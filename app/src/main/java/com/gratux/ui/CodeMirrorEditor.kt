package com.gratux.ui

import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.gratux.ai.AiCompletion
import com.gratux.editor.LspCompletion
import com.gratux.editor.LspManager
import com.gratux.editor.WordCompletions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Composable
fun CodeMirrorEditor(
    text: String,
    language: String,
    revision: Int,
    onTextChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
    snippetsJson: () -> String = { "[]" },
    themeJson: () -> String = { "{}" },
    themeRevision: Int = 0,
    lsp: LspManager? = null,
    ai: AiCompletion? = null,
    extensionRuntime: com.gratux.extensions.ExtensionRuntime? = null,
    fileUri: String = "",
    onSelectionChanged: (String) -> Unit = {},
    onExplainDiagnostic: (String) -> Unit = {},
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var ready by remember { mutableStateOf(false) }

    val textRef = rememberUpdatedState(text)
    val langRef = rememberUpdatedState(language)
    val uriRef = rememberUpdatedState(fileUri)
    val onTextRef = rememberUpdatedState(onTextChanged)
    val snippetsRef = rememberUpdatedState(snippetsJson)
    val themeRef = rememberUpdatedState(themeJson)
    val lspRef = rememberUpdatedState(lsp)
    val aiRef = rememberUpdatedState(ai)
    val extensionRuntimeRef = rememberUpdatedState(extensionRuntime)
    val selectionRef = rememberUpdatedState(onSelectionChanged)
    val explainRef = rememberUpdatedState(onExplainDiagnostic)
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose {
            webView?.let {
                EditorBridge.detach(it)
                it.destroy()
            }
            webView = null
        }
    }

    AndroidView(
        factory = { ctx: Context ->
            val wv = WebView(ctx)
            wv.apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = true
                settings.loadsImagesAutomatically = false
                isFocusable = true
                isFocusableInTouchMode = true
                // Tells IdeShortcuts whether Ctrl+Z/Ctrl+Y belong to the editor or (when the
                // terminal has focus) must be left to the shell.
                setOnFocusChangeListener { _, hasFocus -> IdeShortcuts.editorFocused = hasFocus }
                android.webkit.WebView.setWebContentsDebuggingEnabled(true)

                webChromeClient = object : android.webkit.WebChromeClient() {
                    override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                        android.util.Log.d(
                            "GratuxEditor",
                            "${m?.messageLevel()} ${m?.message()} @${m?.sourceId()}:${m?.lineNumber()}",
                        )
                        return true
                    }
                }

                addJavascriptInterface(
                    object {
                        @JavascriptInterface
                        fun onTextChanged(t: String) {
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                onTextRef.value(t)
                            }
                        }

                        @JavascriptInterface
                        fun onSelectionChanged(json: String) {
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                selectionRef.value(json)
                            }
                        }

                        /** "Explain with AI" on the error sheet: the editor sends a ready-made prompt. */
                        @JavascriptInterface
                        fun explainDiagnostic(prompt: String) {
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                explainRef.value(prompt)
                            }
                        }

                        /** Opens a documentation link in the browser (http/https only). */
                        @JavascriptInterface
                        fun openUrl(url: String) {
                            if (!url.startsWith("https://") && !url.startsWith("http://")) return
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                runCatching {
                                    ctx.startActivity(
                                        android.content.Intent(
                                            android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse(url),
                                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            }
                        }

                        @JavascriptInterface
                        fun copyText(text: String) {
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                val manager = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as? android.content.ClipboardManager
                                manager?.setPrimaryClip(android.content.ClipData.newPlainText("diagnostic", text))
                            }
                        }

                        @JavascriptInterface
                        fun getSnippets(): String = runCatching { snippetsRef.value() }.getOrDefault("[]")

                        @JavascriptInterface
                        fun getTheme(): String = runCatching { themeRef.value() }.getOrDefault("{}")

                        /** True when a language server/provider or AI autocomplete can answer. */
                        @JavascriptInterface
                        fun hasLspSupport(): Boolean {
                            val lspReady = lspRef.value?.isReady(langRef.value) ?: false
                            val extensionReady = extensionRuntimeRef.value
                                ?.hasProvider("completion", langRef.value, uriRef.value) == true
                            return lspReady || extensionReady || (aiRef.value?.active == true)
                        }

                        @JavascriptInterface
                        fun requestLspCompletions(id: Int, line: Int, character: Int, doc: String) {
                            val manager = lspRef.value
                            val aiEngine = aiRef.value
                            scope.launch(Dispatchers.IO) {
                                // Language server and AI run in parallel; both feed one popup.
                                val lspJob = async {
                                    val runtime = extensionRuntimeRef.value
                                    if (runtime != null &&
                                        runtime.hasProvider("completion", langRef.value, uriRef.value)
                                    ) {
                                        // The extension is the bridge: its provider calls
                                        // lsp.complete() through the SDK, so the extension owns
                                        // the server lifecycle and the editor only consumes items.
                                        runtime.provide(
                                            "completion",
                                            uriRef.value,
                                            langRef.value,
                                            doc,
                                            line,
                                            character,
                                        ).mapNotNull { jsonToCompletion(it) }
                                    } else if (manager != null) {
                                        manager.complete(langRef.value, uriRef.value, doc, line, character)
                                    } else {
                                        emptyList()
                                    }
                                }
                                val aiJob = async {
                                    if (aiEngine == null || !aiEngine.active) {
                                        emptyList<LspCompletion>()
                                    } else {
                                        aiEngine.suggest(langRef.value, uriRef.value, doc, line, character)
                                    }
                                }
                                val items = aiJob.await() + lspJob.await()
                                // An untyped JS project (for example express without
                                // @types/express) makes the server answer with no members.
                                // Fall back to identifiers from the open document so typing
                                // after a dot still offers something useful.
                                val shown = if (items.isEmpty()) {
                                    WordCompletions.suggest(doc, line, character)
                                } else {
                                    items
                                }
                                val arr = JSONArray()
                                shown.forEach { item ->
                                    arr.put(
                                        JSONObject()
                                            .put("label", item.label)
                                            .put("insertText", item.insertText)
                                            .put("detail", item.detail)
                                            .put("kind", item.kind)
                                            .put("rangeStart", item.editStart)
                                            .put("rangeEnd", item.editEnd),
                                    )
                                }
                                withContext(Dispatchers.Main) {
                                    wv.evaluateJavascript(
                                        "lspResult($id, ${JSONObject.quote(arr.toString())})",
                                        null,
                                    )
                                }
                            }
                        }
                    },
                    "Android",
                )

                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        ready = true
                        push(view, textRef.value, langRef.value)
                        view?.evaluateJavascript(
                            "applyTheme(${JSONObject.quote(themeRef.value())})",
                            null,
                        )
                        if (uriRef.value.isNotBlank()) {
                            view?.evaluateJavascript(
                                "GxEditor.setFilePath(${JSONObject.quote(uriRef.value)})",
                                null,
                            )
                        }
                        view?.requestFocus()
                    }
                }

                loadUrl("file:///android_asset/editor.html")
            }
            webView = wv
            EditorBridge.attach(wv)
            wv
        },
        modifier = modifier,
    )

    LaunchedEffect(revision, ready) {
        val wv = webView
        if (ready && wv != null) {
            push(wv, textRef.value, langRef.value)
            wv.evaluateJavascript("applyTheme(${JSONObject.quote(themeRef.value())})", null)
        }
    }

    // Let the extension runtime and language servers know which file is open.
    LaunchedEffect(fileUri, ready) {
        val wv = webView
        if (ready && wv != null && fileUri.isNotBlank()) {
            wv.evaluateJavascript("GxEditor.setFilePath(${JSONObject.quote(fileUri)})", null)
        }
    }

    // Colour theme picked from the palette: restyle without reloading the text.
    LaunchedEffect(themeRevision, ready) {
        val wv = webView
        if (ready && wv != null) {
            wv.evaluateJavascript("applyTheme(${JSONObject.quote(themeRef.value())})", null)
        }
    }
}

private fun push(view: WebView?, text: String, language: String) {
    if (view == null) return
    val jsText = JSONObject.quote(text)
    val jsLang = JSONObject.quote(language)
    view.evaluateJavascript("loadContent($jsText, $jsLang)", null)
}

/** Maps a completion item returned by an extension provider to the editor model. */
private fun jsonToCompletion(item: JSONObject): LspCompletion? {
    val label = item.optString("label", "")
    if (label.isBlank()) return null
    val insert = item.optString("insertText", label).ifBlank { label }
    return LspCompletion(
        label = label,
        insertText = insert,
        detail = item.optString("detail", ""),
        kind = item.optInt("kind", 0),
        editStart = item.optInt("editStart", item.optInt("rangeStart", -1)),
        editEnd = item.optInt("editEnd", item.optInt("rangeEnd", -1)),
    )
}
