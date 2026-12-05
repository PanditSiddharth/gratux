package com.gratux.extensions.runtime

import org.json.JSONArray
import org.json.JSONObject

/** Small JSON coercion helpers shared by the dispatcher. */
internal object RuntimeJson {

    fun parse(value: String): Any? = runCatching { JSONObject(value) }
        .recoverCatching { JSONArray(value) }
        .recoverCatching {
            value.toBooleanStrictOrNull() ?: value.toLongOrNull() ?: value.toDoubleOrNull() ?: value
        }
        .getOrDefault(value)

    fun normalize(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONArray -> value.toString()
        is JSONObject -> value.toString()
        else -> value
    }

    fun unquote(raw: String?): String {
        if (raw == null) return ""
        return runCatching { JSONObject("{\"v\":$raw}").optString("v") }.getOrDefault(raw)
    }
}
