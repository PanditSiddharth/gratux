package com.gratux.ai

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class AiMessage(val role: String, val content: String) // role: "user" | "assistant"

class AiException(message: String) : Exception(message)

/**
 * Minimal blocking client for the three API styles in use today:
 *  - OpenAI-compatible /chat/completions (OpenAI, Grok, DeepSeek, Mistral, Groq, OpenRouter, Ollama, ...)
 *  - Anthropic /messages
 *  - Google Gemini generateContent
 * Call from a background thread.
 */
object AiClient {

    fun complete(
        settings: AiSettings,
        providerId: String,
        model: String,
        system: String,
        messages: List<AiMessage>,
        maxTokens: Int = 4096,
        temperature: Double = 0.2,
        timeoutMs: Int = 120_000,
    ): String {
        val spec = AiProviders.byId(providerId) ?: throw AiException("Unknown provider: $providerId")
        val key = settings.apiKey(providerId)
        validate(spec, key, settings.baseUrl(providerId), model)
        val base = settings.baseUrl(providerId).trimEnd('/')
        val msgs = normalize(messages)
        if (msgs.isEmpty()) throw AiException("Nothing to send")

        return when (spec.protocol) {
            AiProtocol.OPENAI -> openAi(providerId, base, key, model, system, msgs, maxTokens, temperature, timeoutMs)
            AiProtocol.ANTHROPIC -> anthropic(base, key, model, system, msgs, maxTokens, temperature, timeoutMs)
            AiProtocol.GEMINI -> gemini(base, key, model, system, msgs, maxTokens, temperature, timeoutMs)
        }
    }

    /**
     * Streaming variant of [complete]. Calls [onChunk] for every text delta and
     * returns the full text. Uses real server-sent events for OpenAI-compatible
     * and Anthropic providers; Gemini falls back to one non-streaming request
     * because its SSE format is optional on some deployments.
     */
    fun stream(
        settings: AiSettings,
        providerId: String,
        model: String,
        system: String,
        messages: List<AiMessage>,
        maxTokens: Int = 4096,
        temperature: Double = 0.2,
        timeoutMs: Int = 120_000,
        onChunk: (String) -> Unit,
    ): String {
        val spec = AiProviders.byId(providerId) ?: throw AiException("Unknown provider: $providerId")
        val key = settings.apiKey(providerId)
        validate(spec, key, settings.baseUrl(providerId), model)
        val base = settings.baseUrl(providerId).trimEnd('/')
        val msgs = normalize(messages)
        if (msgs.isEmpty()) throw AiException("Nothing to send")

        return when (spec.protocol) {
            AiProtocol.OPENAI -> streamOpenAi(providerId, base, key, model, system, msgs, maxTokens, temperature, timeoutMs, onChunk)
            AiProtocol.ANTHROPIC -> streamAnthropic(base, key, model, system, msgs, maxTokens, temperature, timeoutMs, onChunk)
            AiProtocol.GEMINI -> {
                val text = gemini(base, key, model, system, msgs, maxTokens, temperature, timeoutMs)
                if (text.isNotEmpty()) onChunk(text)
                text
            }
        }
    }

    private fun streamOpenAi(
        providerId: String, base: String, key: String, model: String, system: String,
        msgs: List<AiMessage>, maxTokens: Int, temperature: Double, timeoutMs: Int,
        onChunk: (String) -> Unit,
    ): String {
        val arr = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        msgs.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject().put("model", model).put("messages", arr).put("stream", true)
        if (providerId == "openai") body.put("max_completion_tokens", maxTokens)
        else {
            body.put("max_tokens", maxTokens)
            body.put("temperature", temperature)
        }
        val headers = mutableMapOf("Accept" to "text/event-stream")
        if (key.isNotBlank()) headers["Authorization"] = "Bearer $key"
        if (providerId == "openrouter") headers["X-Title"] = "Gratux"
        val text = StringBuilder()
        streamPost("$base/chat/completions", headers, body.toString(), timeoutMs) { data ->
            if (data == "[DONE]") return@streamPost
            val json = runCatching { JSONObject(data) }.getOrNull() ?: return@streamPost
            val delta = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return@streamPost
            val piece = delta.optString("content", "")
            if (piece.isNotEmpty()) {
                text.append(piece)
                onChunk(piece)
            }
        }
        return text.toString()
    }

    private fun streamAnthropic(
        base: String, key: String, model: String, system: String,
        msgs: List<AiMessage>, maxTokens: Int, temperature: Double, timeoutMs: Int,
        onChunk: (String) -> Unit,
    ): String {
        val arr = JSONArray()
        msgs.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("system", system)
            .put("messages", arr)
            .put("temperature", temperature)
            .put("stream", true)
        val headers = mapOf(
            "x-api-key" to key,
            "anthropic-version" to "2023-06-01",
            "Accept" to "text/event-stream",
        )
        val text = StringBuilder()
        streamPost("$base/messages", headers, body.toString(), timeoutMs) { data ->
            if (data == "[DONE]") return@streamPost
            val json = runCatching { JSONObject(data) }.getOrNull() ?: return@streamPost
            val type = json.optString("type")
            if (type == "content_block_delta") {
                val piece = json.optJSONObject("delta")?.optString("text").orEmpty()
                if (piece.isNotEmpty()) {
                    text.append(piece)
                    onChunk(piece)
                }
            } else if (type == "error") {
                throw AiException(json.optJSONObject("error")?.optString("message") ?: "Streaming failed")
            }
        }
        return text.toString()
    }

    private fun streamPost(
        url: String,
        headers: Map<String, String>,
        body: String,
        timeoutMs: Int,
        onData: (String) -> Unit,
    ) {
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw AiException("Bad URL: $url")
        }
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            applyHeaders(conn, headers)
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val error = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                throw AiException("HTTP $code: ${errorMessage(error)}")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    onData(line.removePrefix("data:").trim())
                }
            }
        } catch (e: AiException) {
            throw e
        } catch (e: java.net.SocketTimeoutException) {
            throw AiException("Request timed out")
        } catch (e: IllegalArgumentException) {
            // Do not echo the exception text here: it can contain the pasted key value.
            throw AiException("Invalid AI settings (base URL, API key or model). Open AI settings, remove line breaks and try again.")
        } catch (e: Exception) {
            throw AiException(e.message ?: e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    /** Providers require strictly alternating roles starting with "user". */
    private fun normalize(messages: List<AiMessage>): List<AiMessage> {
        val out = mutableListOf<AiMessage>()
        for (m in messages) {
            if (m.content.isBlank()) continue
            val last = out.lastOrNull()
            if (last != null && last.role == m.role) {
                out[out.lastIndex] = AiMessage(m.role, last.content + "\n\n" + m.content)
            } else {
                out += m
            }
        }
        while (out.isNotEmpty() && out.first().role != "user") out.removeAt(0)
        return out
    }

    private fun openAi(
        providerId: String, base: String, key: String, model: String, system: String,
        msgs: List<AiMessage>, maxTokens: Int, temperature: Double, timeoutMs: Int,
    ): String {
        val arr = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        msgs.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject().put("model", model).put("messages", arr)
        if (providerId == "openai") {
            // Newer OpenAI models reject max_tokens / custom temperature.
            body.put("max_completion_tokens", maxTokens)
        } else {
            body.put("max_tokens", maxTokens)
            body.put("temperature", temperature)
        }
        val headers = mutableMapOf<String, String>()
        if (key.isNotBlank()) headers["Authorization"] = "Bearer $key"
        if (providerId == "openrouter") headers["X-Title"] = "Gratux"

        val resp = JSONObject(post("$base/chat/completions", headers, body.toString(), timeoutMs))
        val choice = resp.optJSONArray("choices")?.optJSONObject(0)
            ?: throw AiException("Empty response from provider")
        return when (val content = choice.optJSONObject("message")?.opt("content")) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    content.optJSONObject(i)?.optString("text")?.let { append(it) }
                }
            }
            else -> ""
        }
    }

    private fun anthropic(
        base: String, key: String, model: String, system: String,
        msgs: List<AiMessage>, maxTokens: Int, temperature: Double, timeoutMs: Int,
    ): String {
        val arr = JSONArray()
        msgs.forEach { arr.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("system", system)
            .put("messages", arr)
            .put("temperature", temperature)
        val headers = mapOf(
            "x-api-key" to key,
            "anthropic-version" to "2023-06-01",
        )
        val resp = JSONObject(post("$base/messages", headers, body.toString(), timeoutMs))
        val content = resp.optJSONArray("content") ?: throw AiException("Empty response from provider")
        return buildString {
            for (i in 0 until content.length()) {
                val block = content.optJSONObject(i) ?: continue
                if (block.optString("type") == "text") append(block.optString("text"))
            }
        }
    }

    private fun gemini(
        base: String, key: String, model: String, system: String,
        msgs: List<AiMessage>, maxTokens: Int, temperature: Double, timeoutMs: Int,
    ): String {
        val contents = JSONArray()
        msgs.forEach {
            contents.put(
                JSONObject()
                    .put("role", if (it.role == "assistant") "model" else "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", it.content))),
            )
        }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject().put("maxOutputTokens", maxTokens).put("temperature", temperature),
            )
        val headers = mapOf("x-goog-api-key" to key)
        val resp = JSONObject(post("$base/models/$model:generateContent", headers, body.toString(), timeoutMs))
        val parts = resp.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
        if (parts == null) {
            val reason = resp.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
            throw AiException(if (reason.isNotBlank()) "Blocked by Gemini: $reason" else "Empty response from provider")
        }
        return buildString {
            for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text").orEmpty())
        }
    }

    private fun post(url: String, headers: Map<String, String>, body: String, timeoutMs: Int): String {
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            throw AiException("Bad URL: $url")
        }
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            applyHeaders(conn, headers)
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw AiException("HTTP $code: ${errorMessage(text)}")
            return text
        } catch (e: AiException) {
            throw e
        } catch (e: java.net.SocketTimeoutException) {
            throw AiException("Request timed out")
        } catch (e: IllegalArgumentException) {
            // Do not echo the exception text here: it can contain the pasted key value.
            throw AiException("Invalid AI settings (base URL, API key or model). Open AI settings, remove line breaks and try again.")
        } catch (e: Exception) {
            throw AiException(e.message ?: e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    /** Shared checks so a broken setting fails with a readable message, not a header crash. */
    private fun validate(spec: AiProviderSpec, key: String, baseUrl: String, model: String) {
        if (spec.needsKey) {
            if (key.isBlank()) throw AiException("No API key set for ${spec.label}")
            AiSettings.keyProblem(key)?.let {
                throw AiException("${spec.label}: $it Open AI settings and paste the key again.")
            }
        }
        if (baseUrl.isBlank()) throw AiException("No base URL set for ${spec.label}")
        AiSettings.fieldProblem(baseUrl, "Base URL", AiSettings.MAX_URL_LENGTH)?.let {
            throw AiException("${spec.label}: $it")
        }
        if (model.isBlank()) throw AiException("No model set for ${spec.label}")
        AiSettings.fieldProblem(model, "Model", AiSettings.MAX_MODEL_LENGTH)?.let {
            throw AiException("${spec.label}: $it")
        }
    }

    /**
     * HttpURLConnection rejects CR/LF in header values with a cryptic
     * "Unexpected char 0x0a ... in header value" message that also prints the value.
     * Check first so the UI can show a clear, non-leaking error instead.
     */
    private fun applyHeaders(conn: HttpURLConnection, headers: Map<String, String>) {
        headers.forEach { (name, value) ->
            if (name.any { it == '\r' || it == '\n' } || value.any { it == '\r' || it == '\n' }) {
                throw AiException("Invalid AI settings: a line break was found in a request header. Paste the API key again.")
            }
            conn.setRequestProperty(name, value)
        }
    }

    private fun errorMessage(raw: String): String {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return raw.take(300)
        val err = json.opt("error")
        val msg = when (err) {
            is JSONObject -> err.optString("message")
            is String -> err
            else -> ""
        }
        return msg.ifBlank { raw.take(300) }
    }
}
