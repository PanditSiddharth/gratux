package com.gratux.extensions.runtime

import com.gratux.extensions.ExtensionRuntime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** `network.fetch` / `network.cancelAll` implementation. */
internal class RuntimeNetwork(
    private val io: CoroutineDispatcher,
    private val emit: (event: String, payload: String) -> Unit,
) {
    private val connections = mutableMapOf<String, HttpURLConnection>()

    suspend fun fetch(p: JSONObject): JSONObject {
        val url = p.optString("url")
        if (url.isBlank()) throw ExtensionRuntime.ApiException("invalid", "url is required")
        val response = withContext(io) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = p.optString("method", "GET").uppercase()
                connectTimeout = 15_000
                readTimeout = p.optInt("timeoutMs", 30_000).coerceIn(1000, 120_000)
                p.optJSONObject("headers")?.let { headers ->
                    for (key in headers.keys()) setRequestProperty(key, headers.optString(key))
                }
                val body = p.optString("body", "")
                if (body.isNotEmpty() && requestMethod != "GET" && requestMethod != "HEAD") {
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            synchronized(connections) { connections[url] = connection }
            try {
                val status = connection.responseCode
                val stream = if (status in 200..399) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                val headers = JSONObject()
                connection.headerFields.forEach { (key, values) ->
                    if (key != null && values != null) headers.put(key, values.joinToString(", "))
                }
                JSONObject()
                    .put("url", url)
                    .put("status", status)
                    .put("statusText", connection.responseMessage ?: "")
                    .put("headers", headers)
                    .put("text", text)
                    .put("ok", status in 200..299)
            } finally {
                synchronized(connections) { connections.remove(url) }
                connection.disconnect()
            }
        }
        emit("network.completed", JSONObject().put("url", url).put("status", response.optInt("status")).toString())
        return response
    }

    fun cancelAll() {
        synchronized(connections) {
            connections.values.forEach { runCatching { it.disconnect() } }
            connections.clear()
        }
    }
}
