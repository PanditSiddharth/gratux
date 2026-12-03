package com.gratux.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.webkit.WebView
import java.lang.ref.WeakReference
import org.json.JSONArray
import org.json.JSONObject

/**
 * Holds a reference to the CodeMirror WebView so the native side can drive the editor:
 * MainActivity forwards Ctrl+Z / Ctrl+Y here (CodeMirror swallows or mishandles some
 * hardware-key combinations on Android), and the command palette exposes the same
 * commands for users who only have a soft keyboard.
 *
 * Only one editor exists at a time; a weak reference keeps a destroyed WebView from
 * leaking through the object.
 */
object EditorBridge {

    @Volatile
    private var webView: WeakReference<WebView>? = null

    fun attach(view: WebView) {
        webView = WeakReference(view)
    }

    fun detach(view: WebView) {
        if (webView?.get() === view) webView = null
        IdeShortcuts.editorFocused = false
    }

    private fun run(js: String) {
        val view = webView?.get() ?: return
        runCatching { view.evaluateJavascript(js, null) }
    }

    fun undo() = run("gxKey('z', true, false, false)")

    fun redo() = run("gxKey('y', true, false, false)")

    fun dispatchKey(key: String, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false) {
        run(
            "gxKey(${JSONObject.quote(key)}, ${ctrl}, ${alt}, ${shift})",
        )
    }

    fun insertText(text: String) {
        run("GxEditor.insertText(${JSONObject.quote(text)})")
    }

    fun selectAll() {
        run("GxEditor.selectAll()")
    }

    fun copySelection() {
        selectedText { text ->
            if (text.isNotEmpty()) clipboard()?.setPrimaryClip(ClipData.newPlainText("editor", text))
        }
    }

    fun cutSelection() {
        selectedText { text ->
            if (text.isNotEmpty()) {
                clipboard()?.setPrimaryClip(ClipData.newPlainText("editor", text))
                run("GxEditor.insertText('')")
            }
        }
    }

    fun pasteClipboard() {
        val view = webView?.get() ?: return
        val manager = view.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val text = manager.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(view.context)?.toString() ?: return
        insertText(text)
    }

    private fun selectedText(onText: (String) -> Unit) {
        evalWithResult("GxEditor.getSelectionText()") { result ->
            val text = runCatching { JSONArray("[$result]").getString(0) }.getOrNull()
            if (text != null) onText(text)
        }
    }

    private fun clipboard(): ClipboardManager? =
        webView?.get()?.context?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

    /** Runs arbitrary JS in the editor page (used by the extension runtime). */
    fun eval(js: String) = run(js)

    /** Runs JS and reports the result (JSON string) on the UI thread. */
    fun evalWithResult(js: String, onResult: (String) -> Unit) {
        val view = webView?.get() ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { view.evaluateJavascript(js) { result -> onResult(result ?: "null") } }
        }
    }

    fun isAttached(): Boolean = webView?.get() != null
}
