package com.gratux.extensions

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.gratux.BuildConfig
import org.json.JSONObject

/**
 * The JavaScript side of the extension runtime.
 *
 * A single hidden WebView runs the extension host shim (`assets/extension-host.js`).
 * It is the same model VS Code uses (one extension host process); the difference
 * is that the host here is a WebView renderer instead of Node.js:
 *
 *  - no native dependency is added to the APK and it works offline;
 *  - extensions get a real ES2020 JavaScript engine with promises and WebSocket;
 *  - Android access is only through the [NativeBridge] methods below.
 *
 * Synchronous calls (small filesystem/storage/config reads) return JSON directly
 * from `call()`. Everything that touches UI, the editor or a terminal is
 * asynchronous and answered by [reply]/[emit] into the page.
 *
 * This host is deliberately isolated behind [ExtensionHost] so a future milestone
 * can replace it with a Node.js host (Termux node) or an in-process QuickJS host
 * without changing the SDK or the API dispatcher.
 */
@SuppressLint("SetJavaScriptEnabled")
class ExtensionHost(
    context: Context,
    private val listener: Listener,
) {
    interface Listener {
        /** Resolves the per-extension token to the real extension id; null when forged. */
        fun resolveToken(token: String): String?

        /** A synchronous API call. Must return a JSON object (see [ok]/[fail]). */
        fun onSyncCall(extensionId: String, method: String, params: JSONObject): String

        /** An asynchronous API call; answer later with [ExtensionHost.reply]. */
        fun onAsyncCall(requestId: Long, extensionId: String, method: String, params: JSONObject)

        fun onReady()
        fun onExtensionLog(extensionId: String, level: String, message: String)
        fun onCrash(message: String, stack: String?)
    }

    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var container: android.view.ViewGroup? = null
    private var destroyed = false

    @Volatile
    var isReady: Boolean = false
        private set

    /** Loads the shim. Must run on the main thread. */
    fun start() {
        if (webView != null) return
        val view = WebView(appContext)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            // The shim is a bundled asset; extension code is injected as a string,
            // so the WebView never needs to read app-private files by itself.
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportZoom(false)
            mediaPlaybackRequiresUserGesture = true
        }
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage?): Boolean {
                if (m != null) Log.d("GratuxExtHost", "${m.messageLevel()} ${m.message()} @${m.sourceId()}:${m.lineNumber()}")
                return true
            }
        }
        view.addJavascriptInterface(NativeBridge(), "GratuxNative")
        view.webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView?, url: String?) {
                Log.d("GratuxExtHost", "extension host page loaded: $url")
                // The shim calls GratuxNative.ready() itself; this is a safety net
                // for a failed asset load.
            }

            override fun onReceivedError(
                v: WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceError?,
            ) {
                Log.e("GratuxExtHost", "extension host load error: ${error?.description}")
                listener.onCrash("Could not load the extension host: ${error?.description}", null)
            }
        }
        view.loadUrl("file:///android_asset/extension-host.html")
        webView = view
        attach(container)
    }

    /**
     * Puts the host WebView into a 1x1 container. A WebView that is attached to
     * the window is never throttled/collected by the system, so activation and
     * timers keep running while the IDE is visible.
     */
    fun attach(parent: android.view.ViewGroup?) {
        container = parent
        if (parent == null) return
        main.post {
            val view = webView ?: return@post
            if (view.parent === parent) return@post
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            parent.removeAllViews()
            parent.addView(view, android.view.ViewGroup.LayoutParams(1, 1))
        }
    }

    fun evaluate(js: String) {
        if (destroyed) return
        main.post {
            val view = webView ?: return@post
            runCatching { view.evaluateJavascript(js, null) }
                .onFailure { Log.e("GratuxExtHost", "evaluateJavascript failed", it) }
        }
    }

    /** Kotlin -> JS: load an extension module. */
    fun loadExtension(id: String, token: String, manifestJson: String, code: String) {
        val payload = JSONObject()
            .put("id", id)
            .put("token", token)
            .put("manifest", JSONObject(manifestJson))
            .put("code", code)
            .toString()
        evaluate("GratuxHost.loadExtension(${JSONObject.quote(payload)})")
    }

    /** Kotlin -> JS: activate (or just ensure activation) of an extension. */
    fun activate(id: String, event: String) {
        evaluate("GratuxHost.activate(${JSONObject.quote(id)}, ${JSONObject.quote(event)})")
    }

    fun deactivate(id: String) {
        evaluate("GratuxHost.deactivate(${JSONObject.quote(id)})")
    }

    fun dispose() {
        destroyed = true
        val view = webView
        webView = null
        container = null
        main.post {
            runCatching {
                (view?.parent as? android.view.ViewGroup)?.removeView(view)
                view?.loadUrl("about:blank")
                view?.destroy()
            }
        }
    }

    /** Answer of an asynchronous native call. */
    fun reply(requestId: Long, resultJson: String?, error: String?) {
        val js = if (error == null) {
            "GratuxHost.receive($requestId, true, ${JSONObject.quote(resultJson ?: "null")}, null)"
        } else {
            "GratuxHost.receive($requestId, false, null, ${JSONObject.quote(error)})"
        }
        evaluate(js)
    }

    /** Native -> JS event (workspace changed, terminal output, ...). */
    fun emit(topic: String, payloadJson: String) {
        evaluate("GratuxHost.emit(${JSONObject.quote(topic)}, ${JSONObject.quote(payloadJson)})")
    }

    /** JS -> extension callback (command handlers, providers). */
    fun dispatchToExtension(jsExpression: String) = evaluate(jsExpression)

    fun dispatchCommand(extensionId: String, command: String, argsJson: String, requestId: Long = 0L) {
        evaluate(
            "GratuxHost.dispatchCommand(${JSONObject.quote(extensionId)}, " +
                "${JSONObject.quote(command)}, ${JSONObject.quote(argsJson)}, $requestId)",
        )
    }

    fun resolveView(viewId: String, payloadJson: String) {
        evaluate("GratuxHost.resolveView(${JSONObject.quote(viewId)}, ${JSONObject.quote(payloadJson)})")
    }

    fun deliverViewMessage(viewId: String, messageJson: String) {
        evaluate("GratuxHost.deliverViewMessage(${JSONObject.quote(viewId)}, ${JSONObject.quote(messageJson)})")
    }

    fun setViewVisibility(viewId: String, visible: Boolean) {
        evaluate("GratuxHost.setViewVisibility(${JSONObject.quote(viewId)}, $visible)")
    }

    fun requestProvider(extensionId: String, providerId: Long, providerType: String, payloadJson: String) {
        evaluate(
            "GratuxHost.requestProvider(${JSONObject.quote(extensionId)}, $providerId, " +
                "${JSONObject.quote(providerType)}, ${JSONObject.quote(payloadJson)})",
        )
    }

    private inner class NativeBridge {

        @JavascriptInterface
        fun ready() {
            isReady = true
            main.post { listener.onReady() }
        }

        @JavascriptInterface
        fun call(payload: String): String {
            return try {
                val json = JSONObject(payload)
                val token = json.optString("token", "")
                val extensionId = if (token == "__runtime__") {
                    json.optString("extensionId", "")
                } else {
                    // Never trust the id the page sends: it comes from the token.
                    listener.resolveToken(token) ?: ""
                }
                if (extensionId.isBlank()) return fail("unknown_extension", "Unknown extension token")
                val method = json.optString("method", "")
                val params = json.optJSONObject("params") ?: JSONObject()
                listener.onSyncCall(extensionId, method, params)
            } catch (t: Throwable) {
                Log.e("GratuxExtHost", "sync call failed", t)
                fail("internal", t.message ?: t.javaClass.simpleName)
            }
        }

        @JavascriptInterface
        fun post(payload: String) {
            try {
                val json = JSONObject(payload)
                val requestId = json.optLong("id", 0L)
                val token = json.optString("token", "")
                val method = json.optString("method", "")
                val extensionId = when {
                    token == "__runtime__" -> "__runtime__"
                    method.startsWith("runtime.") -> "__runtime__"
                    else -> listener.resolveToken(token) ?: ""
                }
                if (extensionId.isBlank()) {
                    reply(requestId, null, "Unknown extension token")
                    return
                }
                val params = json.optJSONObject("params") ?: JSONObject()
                listener.onAsyncCall(requestId, extensionId, method, params)
            } catch (t: Throwable) {
                Log.e("GratuxExtHost", "async call failed", t)
            }
        }

        @JavascriptInterface
        fun log(extensionId: String, level: String, message: String) {
            listener.onExtensionLog(extensionId, level, message)
        }

        @JavascriptInterface
        fun crash(message: String, stack: String?) {
            listener.onCrash(message, stack)
        }

        @JavascriptInterface
        fun toast(message: String) {
            Log.d("GratuxExtHost", "toast: $message")
        }
    }

    companion object {
        fun ok(resultJson: String): String = """{"ok":true,"result":$resultJson}"""

        fun fail(code: String, message: String): String {
            val error = JSONObject()
                .put("code", code)
                .put("message", message)
            return JSONObject().put("ok", false).put("error", error).toString()
        }
    }
}
