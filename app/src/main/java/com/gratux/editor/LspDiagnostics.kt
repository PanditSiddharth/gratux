package com.gratux.editor

import org.json.JSONArray
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Thread-safe store for `textDocument/publishDiagnostics` notifications.
 *
 * The LSP reader thread publishes; the editor/extension thread waits for the next
 * batch or falls back to the last known one. Keeping this separate from
 * [LspClient] makes the notification handling testable without starting a
 * language-server process.
 */
internal class LspDiagnostics {

    private val byUri = ConcurrentHashMap<String, JSONArray>()
    private val waiters = ConcurrentHashMap<String, CompletableFuture<JSONArray>>()

    fun publish(uri: String, diagnostics: JSONArray) {
        if (uri.isBlank()) return
        byUri[uri] = diagnostics
        waiters.remove(uri)?.complete(diagnostics)
    }

    fun cached(uri: String): JSONArray? = byUri[uri]

    /**
     * Waits for the next publish for [uri], or returns the cached value on timeout.
     * [beforeWait] runs after the waiter is registered, so a notification that the
     * request itself triggers (didOpen/didChange) cannot be missed.
     */
    fun await(uri: String, timeoutMs: Long, beforeWait: () -> Unit = {}): JSONArray {
        val future = CompletableFuture<JSONArray>()
        waiters[uri] = future
        return try {
            beforeWait()
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            byUri[uri] ?: JSONArray()
        } finally {
            waiters.remove(uri, future)
        }
    }

    /** Fails every waiter and drops the cache when the server connection closes. */
    fun clear() {
        byUri.clear()
        waiters.values.forEach {
            it.completeExceptionally(IllegalStateException("LSP connection closed"))
        }
        waiters.clear()
    }
}
