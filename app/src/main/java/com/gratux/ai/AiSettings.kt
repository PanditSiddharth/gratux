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
        prefs.edit().putString(key, cleanSingleLine(value)).apply()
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

    fun apiKey(id: String): String {
        // Also sanitise on read: an older build may have stored a pasted chat export before
        // the field validated its input. Such a value is treated as "no key".
        val cleaned = stripBearer(cleanSingleLine(str("key_$id")))
        return if (cleaned.length <= MAX_KEY_LENGTH && keyProblem(cleaned) == null) cleaned else ""
    }

    fun setApiKey(id: String, value: String) {
        // Be forgiving about a copied "Bearer " prefix and trailing newlines, but never
        // store a multi-line blob (an exported chat pasted by mistake used to end up in
        // the Authorization header and crash the request with "Unexpected char 0x0a").
        val cleaned = stripBearer(cleanSingleLine(value))
        val usable = cleaned.length <= MAX_KEY_LENGTH && keyProblem(cleaned) == null
        prefs.edit().putString("key_$id", if (usable) cleaned else "").apply()
        revision++
    }

    fun baseUrl(id: String): String =
        str("url_$id").ifBlank { AiProviders.byId(id)?.baseUrl ?: "" }

    fun setBaseUrl(id: String, value: String) {
        val cleaned = cleanSingleLine(value)
        val usable = cleaned.length <= MAX_URL_LENGTH && fieldProblem(cleaned, "Base URL", MAX_URL_LENGTH) == null
        put("url_$id", if (usable) cleaned else "")
    }

    fun model(id: String): String =
        str("model_$id").ifBlank { AiProviders.byId(id)?.defaultModel ?: "" }

    fun setModel(id: String, value: String) {
        val cleaned = cleanSingleLine(value)
        val usable = cleaned.length <= MAX_MODEL_LENGTH && fieldProblem(cleaned, "Model", MAX_MODEL_LENGTH) == null
        put("model_$id", if (usable) cleaned else "")
    }

    fun isConfigured(id: String): Boolean {
        val spec = AiProviders.byId(id) ?: return false
        if (spec.needsKey) {
            val key = apiKey(id)
            if (key.isBlank() || keyProblem(key) != null) return false
        }
        val url = baseUrl(id)
        val modelName = model(id)
        return url.isNotBlank() && fieldProblem(url, "Base URL", MAX_URL_LENGTH) == null &&
            modelName.isNotBlank() && fieldProblem(modelName, "Model", MAX_MODEL_LENGTH) == null
    }

    /** Autocomplete only runs when enabled and its provider is usable. */
    val completionActive: Boolean
        get() = completionEnabled && isConfigured(completionProvider)

    companion object {
        const val MAX_KEY_LENGTH = 512
        const val MAX_MODEL_LENGTH = 200
        const val MAX_URL_LENGTH = 2048

        /**
         * HTTP header values must not contain CR/LF or other control characters. This also
         * removes the line breaks from text pasted out of a chat or a document; the result
         * is then rejected by [keyProblem]/[fieldProblem] when it is too long to be a real key.
         */
        fun cleanSingleLine(value: String): String =
            value.filterNot { it == '\r' || it == '\n' || it.code < 0x20 || it.code == 0x7F }.trim()

        fun stripBearer(value: String): String {
            val trimmed = value.trim()
            return if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
                trimmed.substring(7).trim()
            } else {
                trimmed
            }
        }

        /** A human-readable reason a single-line setting cannot be used, or null when it is fine. */
        fun fieldProblem(value: String, label: String, maxLength: Int): String? = when {
            value.length > maxLength ->
                "$label is too long (${value.length} characters). It looks like pasted text — paste only the $label."
            value.any { it.isWhitespace() } ->
                "$label cannot contain spaces or line breaks."
            else -> null
        }

        fun keyProblem(value: String): String? {
            if (value.isBlank()) return null
            fieldProblem(value, "API key", MAX_KEY_LENGTH)?.let { return it }
            if (value.startsWith("Bearer ", ignoreCase = true)) {
                return "Paste the key alone, without the \"Bearer \" prefix."
            }
            return null
        }
    }
}
