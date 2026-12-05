package com.gratux.extensions

data class CommandContribution(
    val id: String,
    val title: String,
    val category: String = "",
    val enablement: String = "",
    val icon: String = "",
)

data class KeybindingContribution(val key: String, val command: String, val whenCondition: String = "")

/** Locations an extension may contribute a menu entry to. */
object MenuLocations {
    const val EDITOR_TITLE = "editor/title"
    const val EDITOR_CONTEXT = "editor/context"
    const val EXPLORER_CONTEXT = "explorer/context"
    const val TERMINAL_TITLE = "terminal/title"
    const val COMMAND_PALETTE = "commandPalette"

    val all = setOf(EDITOR_TITLE, EDITOR_CONTEXT, EXPLORER_CONTEXT, TERMINAL_TITLE, COMMAND_PALETTE)
}

data class MenuContribution(
    val command: String,
    val location: String,
    val group: String = "navigation",
    val whenCondition: String = "",
)

data class ViewContribution(
    val id: String,
    val title: String,
    val location: String, // "sidebar" | "panel"
    val icon: String = "",
)

data class FileOpenerContribution(
    val title: String,
    val extensions: Set<String>,
    val command: String,
    val priority: Int = 0,
)

data class LanguageContribution(
    val id: String,
    val extensions: List<String>,
    val aliases: List<String> = emptyList(),
)

data class LanguageServerContribution(
    val id: String,
    val label: String,
    val languages: List<String>,
    val languageId: String,
    val command: String,
    val args: List<String> = listOf("--stdio"),
    val installCommand: String = "",
)

data class ConfigurationProperty(
    val key: String,
    val type: String,
    val default: Any?,
    val description: String,
)

data class ExtensionContributions(
    val commands: List<CommandContribution> = emptyList(),
    val keybindings: List<KeybindingContribution> = emptyList(),
    val menus: List<MenuContribution> = emptyList(),
    val views: List<ViewContribution> = emptyList(),
    val fileOpeners: List<FileOpenerContribution> = emptyList(),
    val languages: List<LanguageContribution> = emptyList(),
    val languageServers: List<LanguageServerContribution> = emptyList(),
    val configuration: List<ConfigurationProperty> = emptyList(),
    val snippets: List<LegacySnippet> = emptyList(),
    val themes: List<LegacyTheme> = emptyList(),
)

/** Snippet contributions keep the format of the original manifest-based extensions. */
data class LegacySnippet(val language: String, val prefix: String, val body: String)
data class LegacyTheme(val name: String, val colors: Map<String, String>)
