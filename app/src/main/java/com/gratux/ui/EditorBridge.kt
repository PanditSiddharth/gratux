package com.gratux.ui

import android.webkit.WebView
import java.lang.ref.WeakReference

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

    fun undo() = run("gxKey('z', false)")

    fun redo() = run("gxKey('y', false)")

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
