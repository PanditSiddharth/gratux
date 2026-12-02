package com.gratux.extensions

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Version of the extension platform / SDK contract understood by this app build. */
object ExtensionPlatform {
    /** Version of the SDK API surface (semver). Extensions declare `engines.gratux`. */
    const val SDK_VERSION = "1.0.0"

    /** Manifest schema version understood by this build. */
    const val MANIFEST_SCHEMA_VERSION = 1

    /** Android platform id reported to extensions. */
    const val PLATFORM = "android"
}

enum class ExtensionType { TYPESCRIPT, JAVASCRIPT, DECLARATIVE }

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

/**
 * A parsed and validated `gratux.json`.
 *
 * `meta` holds the raw JSON so the extension host can hand the manifest to the
 * SDK without re-serialising a lossy Kotlin model.
 */
data class ExtensionManifest(
    val schemaVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val publisher: String,
    val description: String,
    val main: String,
    val type: ExtensionType,
    val engines: Map<String, String>,
    val permissions: List<String>,
    val activationEvents: List<String>,
    val dependencies: List<String>,
    val contributes: ExtensionContributions,
    val supportedArchitectures: List<String>,
    val root: File,
    val raw: JSONObject,
    /** Non-fatal hints produced while parsing (unknown permissions are fatal). */
    val warnings: List<String> = emptyList(),
) {
    val mainFile: File get() = File(root, main)

    /** Stable activation event matching, e.g. "onCommand:foo.bar". */
    fun activatesOn(event: String): Boolean {
        return activationEvents.any { declared ->
            declared == "*" || declared == event ||
                (declared.endsWith("*") && event.startsWith(declared.dropLast(1)))
        }
    }

    /** True when the extension needs a real JS entry point. */
    val hasCode: Boolean get() = type != ExtensionType.DECLARATIVE && main.isNotBlank()
}

class ManifestException(message: String) : Exception(message)

object ManifestParser {

    private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*)+$")
    private const val MAX_ID_LENGTH = 128

    fun parse(root: File): ExtensionManifest {
        val file = File(root, "gratux.json")
        if (!file.isFile) throw ManifestException("gratux.json not found in ${root.name}")
        val raw = try {
            JSONObject(file.readText())
        } catch (e: Exception) {
            throw ManifestException("gratux.json is not valid JSON: ${e.message}")
        }
        return parse(raw, root)
    }

    fun parse(raw: JSONObject, root: File): ExtensionManifest {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val schemaVersion = raw.optInt("schemaVersion", 1)
        if (schemaVersion > ExtensionPlatform.MANIFEST_SCHEMA_VERSION) {
            errors += "Manifest schema $schemaVersion is newer than supported (${ExtensionPlatform.MANIFEST_SCHEMA_VERSION})"
        }

        val id = raw.optString("id", "").trim()
        if (id.isBlank()) {
            errors += "id is required"
        } else if (id.length > MAX_ID_LENGTH) {
            errors += "id is longer than $MAX_ID_LENGTH characters"
        } else if (!ID_PATTERN.matches(id)) {
            errors += "id '$id' must look like 'publisher.name' (lowercase letters, digits, '-' and one '.')"
        }

        val name = raw.optString("name", "").trim()
        if (name.isBlank()) errors += "name is required"

        val version = raw.optString("version", "").trim()
        if (version.isBlank()) errors += "version is required"
        else if (!Versions.isValid(version)) errors += "version '$version' is not semver (x.y.z)"

        val publisher = raw.optString("publisher", "").trim().ifBlank {
            id.substringBefore('.').ifBlank { "" }
        }
        if (publisher.isBlank()) errors += "publisher is required"

        val description = raw.optString("description", "")

        val type = when (raw.optString("type", "").lowercase()) {
            "", "typescript", "ts" -> ExtensionType.TYPESCRIPT
            "javascript", "js" -> ExtensionType.JAVASCRIPT
            "declarative", "manifest" -> ExtensionType.DECLARATIVE
            else -> {
                errors += "type must be one of typescript, javascript, declarative"
                ExtensionType.JAVASCRIPT
            }
        }

        var main = raw.optString("main", "").trim()
        if (main.isBlank() && type != ExtensionType.DECLARATIVE) main = "dist/extension.js"
        if (main.contains("..")) errors += "main must stay inside the extension folder"
        if (type != ExtensionType.DECLARATIVE && main.isBlank()) errors += "main is required"

        val engines = mutableMapOf<String, String>()
        raw.optJSONObject("engines")?.let { obj ->
            for (key in obj.keys()) engines[key] = obj.optString(key)
        }
        val range = engines["gratux"]
        when {
            range.isNullOrBlank() -> warnings += "engines.gratux is missing; compatibility is not enforced"
            !Versions.satisfies(ExtensionPlatform.SDK_VERSION, range) ->
                errors += "requires Gratux SDK $range, this build provides ${ExtensionPlatform.SDK_VERSION}"
        }

        val permissions = mutableListOf<String>()
        val permissionArray = raw.optJSONArray("permissions") ?: JSONArray()
        for (i in 0 until permissionArray.length()) {
            val permission = permissionArray.optString(i).trim()
            if (permission.isBlank()) continue
            if (!Permissions.isKnown(permission)) {
                errors += "unknown permission '$permission'"
            } else if (permission !in permissions) {
                permissions += permission
            }
        }

        val activationEvents = mutableListOf<String>()
        val activationArray = raw.optJSONArray("activationEvents") ?: JSONArray()
        for (i in 0 until activationArray.length()) {
            val event = activationArray.optString(i).trim()
            if (event.isNotBlank() && event !in activationEvents) activationEvents += event
        }
        if (type != ExtensionType.DECLARATIVE && activationEvents.isEmpty()) {
            activationEvents += "onStartupFinished"
        }
        for (event in activationEvents) {
            if (event != "*" && !SUPPORTED_ACTIVATION.matches(event)) {
                warnings += "unsupported activation event '$event'"
            }
        }

        val dependencies = mutableListOf<String>()
        val dependencyArray = raw.optJSONArray("dependencies") ?: JSONArray()
        for (i in 0 until dependencyArray.length()) {
            val dep = dependencyArray.optString(i).trim()
            if (dep.isNotBlank()) dependencies += dep
        }

        val arch = mutableListOf<String>()
        raw.optJSONObject("platform")?.optJSONArray("arch")?.let { arr ->
            for (i in 0 until arr.length()) arch += arr.optString(i).lowercase()
        }

        val contributes = parseContributions(raw.optJSONObject("contributes"), errors, warnings)

        if (errors.isNotEmpty()) throw ManifestException(errors.joinToString("; "))

        return ExtensionManifest(
            schemaVersion = schemaVersion,
            id = id,
            name = name,
            version = version,
            publisher = publisher,
            description = description,
            main = main,
            type = type,
            engines = engines,
            permissions = permissions,
            activationEvents = activationEvents,
            dependencies = dependencies,
            contributes = contributes,
            supportedArchitectures = arch,
            root = root,
            raw = raw,
            warnings = warnings,
        )
    }

    private val SUPPORTED_ACTIVATION = Regex(
        "^(" +
            "onStartupFinished|onCommand:.+|onLanguage:.+|onView:.+|onTerminal:.+|" +
            "onFileSystem:.+|workspaceContains:.+|onDebug|onUri" +
            ")$",
    )

    private fun parseContributions(
        obj: JSONObject?,
        errors: MutableList<String>,
        warnings: MutableList<String>,
    ): ExtensionContributions {
        if (obj == null) return ExtensionContributions()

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

        val languages = mutableListOf<LanguageContribution>()
        obj.optJSONArray("languages")?.let { arr ->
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
        }

        val languageServers = mutableListOf<LanguageServerContribution>()
        obj.optJSONArray("languageServers")?.let { arr ->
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
        }

        val configuration = mutableListOf<ConfigurationProperty>()
        obj.optJSONObject("configuration")?.optJSONObject("properties")?.let { props ->
            for (key in props.keys()) {
                val p = props.optJSONObject(key) ?: continue
                configuration += ConfigurationProperty(
                    key = key,
                    type = p.optString("type", "string"),
                    default = if (p.has("default")) p.opt("default") else null,
                    description = p.optString("description", ""),
                )
            }
        }

        val snippets = mutableListOf<LegacySnippet>()
        obj.optJSONArray("snippets")?.let { arr ->
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                snippets += LegacySnippet(
                    s.optString("language", "*"),
                    s.optString("prefix", ""),
                    s.optString("body", ""),
                )
            }
        }

        val themes = mutableListOf<LegacyTheme>()
        obj.optJSONArray("themes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val colors = mutableMapOf<String, String>()
                t.optJSONObject("colors")?.let { c ->
                    for (key in c.keys()) colors[key] = c.optString(key)
                }
                themes += LegacyTheme(t.optString("name", "Theme $i"), colors)
            }
        }

        if (obj.has("grammars")) warnings += "contributes.grammars is not supported yet (syntax highlighting is built in)"

        return ExtensionContributions(
            commands = commands,
            keybindings = keybindings,
            menus = menus,
            views = views,
            fileOpeners = fileOpeners,
            languages = languages,
            languageServers = languageServers,
            configuration = configuration,
            snippets = snippets,
            themes = themes,
        )
    }
}

/** Minimal semver handling: comparison plus `^`, `~`, `>=`, `>`, `<=`, `<`, `x.y.z`, `*`. */
object Versions {

    private val PATTERN = Regex("^(\\d+)\\.(\\d+)\\.(\\d+)(-[0-9A-Za-z.-]+)?$")

    fun isValid(version: String): Boolean = PATTERN.matches(version.trim())

    fun parse(version: String): List<Int>? {
        val m = PATTERN.matchEntire(version.trim().removePrefix("v")) ?: return null
        return listOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }

    fun compare(a: String, b: String): Int {
        val pa = parse(a) ?: return 0
        val pb = parse(b) ?: return 0
        for (i in 0..2) {
            if (pa[i] != pb[i]) return pa[i].compareTo(pb[i])
        }
        return 0
    }

    /** Supports a comma-free set of ranges such as ">=1.0.0" or "^1.2.0". */
    fun satisfies(version: String, range: String): Boolean {
        val r = range.trim()
        if (r.isEmpty() || r == "*" || r == "x") return true
        val alternatives = r.split("||").map { it.trim() }
        return alternatives.any { satisfiesSingle(version, it) }
    }

    private fun satisfiesSingle(version: String, range: String): Boolean {
        val parts = range.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return true
        return parts.all { part ->
            when {
                part.startsWith(">=") -> compare(version, part.drop(2)) >= 0
                part.startsWith("<=") -> compare(version, part.drop(2)) <= 0
                part.startsWith(">") -> compare(version, part.drop(1)) > 0
                part.startsWith("<") -> compare(version, part.drop(1)) < 0
                part.startsWith("^") -> {
                    val base = parse(part.drop(1)) ?: return@all false
                    val min = base.joinToString(".")
                    val upper = if (base[0] > 0) "${base[0] + 1}.0.0" else "0.${base[1] + 1}.0"
                    compare(version, min) >= 0 && compare(version, upper) < 0
                }
                part.startsWith("~") -> {
                    val base = parse(part.drop(1)) ?: return@all false
                    val min = base.joinToString(".")
                    val upper = "${base[0]}.${base[1] + 1}.0"
                    compare(version, min) >= 0 && compare(version, upper) < 0
                }
                else -> compare(version, part) == 0
            }
        }
    }
}
