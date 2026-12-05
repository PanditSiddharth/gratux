package com.gratux.extensions

import org.json.JSONArray
import org.json.JSONObject

/**
 * Matches an SDK `DocumentSelector` against the active document. Kept outside
 * [ExtensionRuntime] so it can be unit-tested without constructing the whole
 * extension platform.
 */
internal object ProviderSelectors {

    fun matches(selector: Any?, languageId: String, uri: String): Boolean {
        if (selector == null || selector == JSONObject.NULL) return true
        if (selector is String) return selector == "*" || selector == languageId
        if (selector is JSONObject) {
            val language = selector.optString("language", "")
            if (language.isNotBlank() && language != languageId) return false
            val pattern = selector.optString("pattern", "")
            if (pattern.isNotBlank() && !globToRegex(pattern).matches(uri)) return false
            return true
        }
        if (selector is JSONArray) {
            for (i in 0 until selector.length()) {
                if (matches(selector.opt(i), languageId, uri)) return true
            }
            return false
        }
        return true
    }

    fun globToRegex(glob: String): Regex {
        val builder = StringBuilder("^")
        var i = 0
        while (i < glob.length) {
            when (val c = glob[i]) {
                '*' -> {
                    if (i + 1 < glob.length && glob[i + 1] == '*') {
                        builder.append(".*")
                        i++
                        if (i + 1 < glob.length && glob[i + 1] == '/') i++
                    } else {
                        builder.append("[^/]*")
                    }
                }
                '?' -> builder.append("[^/]")
                '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' ->
                    builder.append('\\').append(c)
                else -> builder.append(c)
            }
            i++
        }
        builder.append("$")
        return Regex(builder.toString())
    }
}
