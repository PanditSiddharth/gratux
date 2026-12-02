package com.gratux.ai

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Persists AI provider configuration (API keys, base URLs, models, feature toggles)
 * in app-private SharedPreferences. Values are readable from Compose: every getter
 * subscribes to [revision], which is bumped on each write.
 */
class AiSettings(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("gratux_ai", Context.MODE_PRIVATE)

    var revision by mutableIntStateOf(0)
        private set

    private fun str(key: String, def: String = ""): String {
        @Suppress("UNUSED_VARIABLE") val subscribe = revision
        return prefs.getString(key, def) ?: def
    }

    private fun bool(key: String, def: Boolean): Boolean {
        @Suppress("UNUSED_VARIABLE") val subscribe = revision
        return prefs.getBoolean(key, def)
    }

    private fun put(key: String, value: String) {
        prefs.edit().putString(key, value.trim()).apply()
        revision++
    }

    private fun put(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
        revision++
    }

    /** Provider used by the chat panel and the coding agent. */
    var chatProvider: String
        get() = str("chat_provider", "anthropic")
        set(value) = put("chat_provider", value)

    /** Provider for inline autocomplete. Blank = same as chat. */
    var completionProviderRaw: String
        get() = str("comp_provider", "")
        set(value) = put("comp_provider", value)

    val completionProvider: String
        get() = completionProviderRaw.ifBlank { chatProvider }

    /** Optional faster/cheaper model for autocomplete. Blank = provider's normal model. */
    var completionModelRaw: String
        get() = str("comp_model", "")
        set(value) = put("comp_model", value)

    val completionModel: String
        get() = completionModelRaw.ifBlank { model(completionProvider) }

    var completionEnabled: Boolean
        get() = bool("comp_enabled", false)
        set(value) = put("comp_enabled", value)

    /** When true the agent runs file writes and shell commands without asking. */
    var autoApprove: Boolean
        get() = bool("auto_approve", false)
        set(value) = put("auto_approve", value)

    /** Send the open file to the model as context. */
    var includeFile: Boolean
        get() = bool("include_file", true)
        set(value) = put("include_file", value)

    fun apiKey(id: String): String = str("key_$id")
    fun setApiKey(id: String, value: String) = put("key_$id", value)

    fun baseUrl(id: String): String =
        str("url_$id").ifBlank { AiProviders.byId(id)?.baseUrl ?: "" }

    fun setBaseUrl(id: String, value: String) = put("url_$id", value)

    fun model(id: String): String =
        str("model_$id").ifBlank { AiProviders.byId(id)?.defaultModel ?: "" }

    fun setModel(id: String, value: String) = put("model_$id", value)

    fun isConfigured(id: String): Boolean {
        val spec = AiProviders.byId(id) ?: return false
        if (spec.needsKey && apiKey(id).isBlank()) return false
        return baseUrl(id).isNotBlank() && model(id).isNotBlank()
    }

    /** Autocomplete only runs when enabled and its provider is usable. */
    val completionActive: Boolean
        get() = completionEnabled && isConfigured(completionProvider)
}
