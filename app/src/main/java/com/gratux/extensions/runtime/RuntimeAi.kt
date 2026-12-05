package com.gratux.extensions.runtime

import com.gratux.ai.AiClient
import com.gratux.ai.AiMessage
import com.gratux.ai.AiProviders
import com.gratux.ai.AiSettings
import com.gratux.extensions.AiStreams
import kotlinx.coroutines.CoroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** `ai.*` API implementation. */
internal class RuntimeAi(
    private val aiSettings: AiSettings,
    private val scope: CoroutineScope,
    private val emit: (event: String, payload: String) -> Unit,
) {

    fun providers(): JSONArray {
        val out = JSONArray()
        AiProviders.all.forEach { spec ->
            out.put(
                JSONObject()
                    .put("id", spec.id)
                    .put("label", spec.label)
                    .put("configured", aiSettings.isConfigured(spec.id))
                    .put("protocol", spec.protocol.name),
            )
        }
        return out
    }

    fun request(p: JSONObject): JSONObject {
        val provider = p.optString("provider").ifBlank { aiSettings.chatProvider }
        val model = p.optString("model").ifBlank { aiSettings.model(provider) }
        val text = AiClient.complete(
            settings = aiSettings,
            providerId = provider,
            model = model,
            system = p.optString("system"),
            messages = parseMessages(p),
            maxTokens = p.optInt("maxTokens", 2048),
            temperature = p.optDouble("temperature", 0.2),
        )
        return JSONObject().put("text", text)
    }

    fun stream(p: JSONObject): JSONObject {
        val requestId = p.optString("requestId", UUID.randomUUID().toString())
        val provider = p.optString("provider").ifBlank { aiSettings.chatProvider }
        val model = p.optString("model").ifBlank { aiSettings.model(provider) }
        val messages = parseMessages(p)
        AiStreams.start(
            requestId = requestId,
            scope = scope,
            work = {
                AiClient.stream(
                    settings = aiSettings,
                    providerId = provider,
                    model = model,
                    system = p.optString("system"),
                    messages = messages,
                    maxTokens = p.optInt("maxTokens", 2048),
                    temperature = p.optDouble("temperature", 0.2),
                ) { chunk ->
                    emit("ai.chunk", JSONObject().put("requestId", requestId).put("chunk", chunk).toString())
                }
            },
            onDone = { text ->
                emit("ai.done", JSONObject().put("requestId", requestId).put("text", text).toString())
            },
            onError = { error ->
                emit("ai.error", JSONObject().put("requestId", requestId).put("error", error).toString())
            },
        )
        return JSONObject().put("requestId", requestId).put("ok", true)
    }

    fun cancel(requestId: String): JSONObject {
        AiStreams.cancel(requestId)
        return JSONObject().put("ok", true)
    }

    fun models(provider: String): JSONArray {
        val models = if (provider.isBlank()) AiProviders.all.flatMap { it.suggestedModels } else {
            AiProviders.byId(provider)?.suggestedModels ?: emptyList()
        }
        return JSONArray(models)
    }

    private fun parseMessages(p: JSONObject): List<AiMessage> {
        val messages = mutableListOf<AiMessage>()
        p.optJSONArray("messages")?.let { array ->
            for (i in 0 until array.length()) {
                val message = array.optJSONObject(i) ?: continue
                messages += AiMessage(message.optString("role", "user"), message.optString("content"))
            }
        }
        return messages
    }
}
