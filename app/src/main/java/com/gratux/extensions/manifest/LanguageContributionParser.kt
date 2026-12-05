package com.gratux.extensions

import org.json.JSONArray
import org.json.JSONObject

/** Parsers for the language, language server, configuration, snippet and theme sections. */
internal object LanguageContributionParser {

    fun languages(arr: JSONArray?, errors: MutableList<String>): List<LanguageContribution> {
        val languages = mutableListOf<LanguageContribution>()
        if (arr == null) return languages
        for (i in 0 until arr.length()) {
            val l = arr.optJSONObject(i)
            if (l == null) {
                // The legacy format used ["js", "ts"] for file extensions.
                val legacy = arr.optString(i, "")
                if (legacy.isNotBlank()) {
                    languages += LanguageContribution(legacy.removePrefix("."), listOf(legacy.removePrefix(".")))
                }
                continue
            }
            val id = l.optString("id", "").trim()
            if (id.isBlank()) {
                errors += "contributes.languages[$i].id is required"
                continue
            }
            val extensions = mutableListOf<String>()
            l.optJSONArray("extensions")?.let { ext ->
                for (j in 0 until ext.length()) {
                    extensions += ext.optString(j).trim().removePrefix(".")
                }
            }
            val aliases = mutableListOf<String>()
            l.optJSONArray("aliases")?.let { alias ->
                for (j in 0 until alias.length()) aliases += alias.optString(j)
            }
            languages += LanguageContribution(id, extensions, aliases)
        }
        return languages
    }

    fun languageServers(arr: JSONArray?, errors: MutableList<String>): List<LanguageServerContribution> {
        val languageServers = mutableListOf<LanguageServerContribution>()
        if (arr == null) return languageServers
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            val id = s.optString("id", "").trim()
            val command = s.optString("command", "").trim()
            if (id.isBlank() || command.isBlank()) {
                errors += "contributes.languageServers[$i] needs id and command"
                continue
            }
            val langs = mutableListOf<String>()
            s.optJSONArray("languages")?.let { l ->
                for (j in 0 until l.length()) langs += l.optString(j).lowercase()
            }
            languageServers += LanguageServerContribution(
                id = id,
                label = s.optString("label", id),
                languages = langs,
                languageId = s.optString("languageId", langs.firstOrNull() ?: id),
                command = command,
                args = s.optJSONArray("args")?.let { a ->
                    (0 until a.length()).map { a.optString(it) }
                } ?: listOf("--stdio"),
                installCommand = s.optString("installCommand", ""),
            )
        }
        return languageServers
    }

    /** [configuration] is the `contributes.configuration` object. */
    fun configuration(configuration: JSONObject?): List<ConfigurationProperty> {
        val out = mutableListOf<ConfigurationProperty>()
        configuration?.optJSONObject("properties")?.let { props ->
            for (key in props.keys()) {
                val p = props.optJSONObject(key) ?: continue
                out += ConfigurationProperty(
                    key = key,
                    type = p.optString("type", "string"),
                    default = if (p.has("default")) p.opt("default") else null,
                    description = p.optString("description", ""),
                )
            }
        }
        return out
    }

    fun snippets(arr: JSONArray?): List<LegacySnippet> {
        val snippets = mutableListOf<LegacySnippet>()
        if (arr == null) return snippets
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            snippets += LegacySnippet(
                s.optString("language", "*"),
                s.optString("prefix", ""),
                s.optString("body", ""),
            )
        }
        return snippets
    }

    fun themes(arr: JSONArray?): List<LegacyTheme> {
        val themes = mutableListOf<LegacyTheme>()
        if (arr == null) return themes
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val colors = mutableMapOf<String, String>()
            t.optJSONObject("colors")?.let { c ->
                for (key in c.keys()) colors[key] = c.optString(key)
            }
            themes += LegacyTheme(t.optString("name", "Theme $i"), colors)
        }
        return themes
    }
}
