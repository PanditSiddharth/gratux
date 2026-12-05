package com.gratux.extensions

import org.json.JSONObject

/**
 * Parses the `contributes` block of `gratux.json`. UI-facing sections live here;
 * language, configuration, snippet and theme sections are in [LanguageContributionParser].
 */
internal object ContributionParser {

    fun parse(
        obj: JSONObject?,
        errors: MutableList<String>,
        warnings: MutableList<String>,
    ): ExtensionContributions {
        if (obj == null) return ExtensionContributions()

        val commands = commands(obj, errors)

        if (obj.has("grammars")) warnings += "contributes.grammars is not supported yet (syntax highlighting is built in)"

        return ExtensionContributions(
            commands = commands,
            keybindings = keybindings(obj, errors),
            menus = menus(obj, errors),
            views = views(obj, errors),
            fileOpeners = fileOpeners(obj, commands, errors),
            languages = LanguageContributionParser.languages(obj.optJSONArray("languages"), errors),
            languageServers = LanguageContributionParser.languageServers(obj.optJSONArray("languageServers"), errors),
            configuration = LanguageContributionParser.configuration(obj.optJSONObject("configuration")),
            snippets = LanguageContributionParser.snippets(obj.optJSONArray("snippets")),
            themes = LanguageContributionParser.themes(obj.optJSONArray("themes")),
        )
    }

    private fun commands(obj: JSONObject, errors: MutableList<String>): List<CommandContribution> {
        val commands = mutableListOf<CommandContribution>()
        obj.optJSONArray("commands")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val id = c.optString("id", "").trim()
                if (id.isBlank()) {
                    errors += "contributes.commands[$i].id is required"
                    continue
                }
                commands += CommandContribution(
                    id = id,
                    title = c.optString("title", id),
                    category = c.optString("category", ""),
                    enablement = c.optString("enablement", ""),
                    icon = c.optString("icon", ""),
                )
            }
        }
        return commands
    }

    private fun keybindings(obj: JSONObject, errors: MutableList<String>): List<KeybindingContribution> {
        val keybindings = mutableListOf<KeybindingContribution>()
        obj.optJSONArray("keybindings")?.let { arr ->
            for (i in 0 until arr.length()) {
                val k = arr.optJSONObject(i) ?: continue
                val key = k.optString("key", "").trim()
                val command = k.optString("command", "").trim()
                if (key.isBlank() || command.isBlank()) {
                    errors += "contributes.keybindings[$i] needs key and command"
                    continue
                }
                keybindings += KeybindingContribution(key, command, k.optString("when", ""))
            }
        }
        return keybindings
    }

    private fun menus(obj: JSONObject, errors: MutableList<String>): List<MenuContribution> {
        val menus = mutableListOf<MenuContribution>()
        obj.optJSONArray("menus")?.let { arr ->
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val command = m.optString("command", "").trim()
                val location = m.optString("location", "").trim()
                if (command.isBlank()) {
                    errors += "contributes.menus[$i].command is required"
                    continue
                }
                if (location !in MenuLocations.all) {
                    errors += "contributes.menus[$i] has unknown location '$location'"
                    continue
                }
                menus += MenuContribution(
                    command = command,
                    location = location,
                    group = m.optString("group", "navigation"),
                    whenCondition = m.optString("when", ""),
                )
            }
        }
        return menus
    }

    private fun views(obj: JSONObject, errors: MutableList<String>): List<ViewContribution> {
        val views = mutableListOf<ViewContribution>()
        obj.optJSONArray("views")?.let { arr ->
            for (i in 0 until arr.length()) {
                val v = arr.optJSONObject(i) ?: continue
                val id = v.optString("id", "").trim()
                val location = v.optString("location", "sidebar").trim()
                if (id.isBlank()) {
                    errors += "contributes.views[$i].id is required"
                    continue
                }
                if (location != "sidebar" && location != "panel") {
                    errors += "contributes.views[$i].location must be sidebar or panel"
                    continue
                }
                views += ViewContribution(
                    id = id,
                    title = v.optString("title", id),
                    location = location,
                    icon = v.optString("icon", ""),
                )
            }
        }
        return views
    }

    private fun fileOpeners(
        obj: JSONObject,
        commands: List<CommandContribution>,
        errors: MutableList<String>,
    ): List<FileOpenerContribution> {
        val fileOpeners = mutableListOf<FileOpenerContribution>()
        obj.optJSONArray("fileOpeners")?.let { arr ->
            for (i in 0 until arr.length()) {
                val opener = arr.optJSONObject(i) ?: continue
                val command = opener.optString("command", "").trim()
                if (command.isBlank()) {
                    errors += "contributes.fileOpeners[$i].command is required"
                    continue
                }
                if (commands.none { it.id == command }) {
                    errors += "contributes.fileOpeners[$i] references undeclared command '$command'"
                    continue
                }
                val extensions = linkedSetOf<String>()
                opener.optJSONArray("extensions")?.let { ext ->
                    for (j in 0 until ext.length()) {
                        val value = ext.optString(j).trim().removePrefix(".").lowercase()
                        if (value.isBlank()) continue
                        if (!value.matches(Regex("^[a-z0-9]+$"))) {
                            errors += "contributes.fileOpeners[$i].extensions[$j] is invalid"
                        } else {
                            extensions += value
                        }
                    }
                }
                if (extensions.isEmpty()) {
                    errors += "contributes.fileOpeners[$i].extensions must contain a file extension"
                    continue
                }
                fileOpeners += FileOpenerContribution(
                    title = opener.optString("title", command).trim().ifBlank { command },
                    extensions = extensions,
                    command = command,
                    priority = opener.optInt("priority", 0),
                )
            }
        }
        return fileOpeners
    }
}
