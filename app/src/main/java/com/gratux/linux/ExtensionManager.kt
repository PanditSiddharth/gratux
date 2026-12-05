package com.gratux.linux

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ExtensionCommand(val id: String, val title: String, val action: String)
data class ExtensionSnippet(val language: String, val prefix: String, val body: String)
data class ExtensionTheme(val name: String, val colors: Map<String, String>)
data class ExtensionKeybinding(val key: String, val command: String)

data class ExtensionManifest(
    val id: String,
    val name: String,
    val version: String,
    val description: String,
    val enabled: Boolean,
    val commands: List<ExtensionCommand>,
    val snippets: List<ExtensionSnippet>,
    val themes: List<ExtensionTheme>,
    val keybindings: List<ExtensionKeybinding>,
    val path: File,
    /** Language server id from `contributes.languageServer`, if this is a language extension. */
    val languageServerId: String? = null,
    /** File extensions this extension provides language support for. */
    val languages: List<String> = emptyList(),
)

/**
 * Gratux Extension API.
 *
 * An extension is a folder under filesDir/extensions/<id>/ containing a manifest.json:
 * {
 *   "name": "...", "version": "...", "description": "...", "enabled": true,
 *   "contributes": {
 *     "commands": [ { "id": "...", "title": "...", "action": "shell or builtin:..." } ],
 *     "snippets": [ { "language": "js|py|*", "prefix": "...", "body": "..." } ],
 *     "themes":   [ { "name": "...", "colors": { "background": "#...", "foreground": "#..." } } ],
 *     "keybindings": [ { "key": "Ctrl+Shift+P", "command": "..." } ],
 *     "languageServer": "typescript", "languages": ["js", "ts"]
 *   }
 * }
 *
 * A `languageServer` contribution makes this a language extension: running its
 * `builtin:lsp:<id>` command installs and configures that server.
 *
 * Shell command actions run in the terminal inside the workspace folder; the
 * placeholder ${file} is replaced by the quoted path of the open file.
 */
class ExtensionManager(private val env: TermuxEnv) {
    private val root = File(env.filesDir, "extensions")
    private val themeChoice = File(env.filesDir, "state/theme.txt")

    fun ensureRoot() {
        root.mkdirs()
    }

    fun rootPath(): String = root.absolutePath

    fun list(): List<ExtensionManifest> {
        ensureRoot()
        val result = mutableListOf<ExtensionManifest>()
        root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val manifestFile = File(dir, "manifest.json")
            if (!manifestFile.isFile) return@forEach
            runCatching {
                val json = JSONObject(manifestFile.readText())
                val contributes = json.optJSONObject("contributes")

                val commands = mutableListOf<ExtensionCommand>()
                val cmdArr = contributes?.optJSONArray("commands")
                if (cmdArr != null) {
                    for (i in 0 until cmdArr.length()) {
                        val c = cmdArr.getJSONObject(i)
                        commands += ExtensionCommand(
                            id = c.optString("id", "$dir.cmd$i"),
                            title = c.optString("title", "Command $i"),
                            action = c.optString("action", ""),
                        )
                    }
                }

                val snippets = mutableListOf<ExtensionSnippet>()
                val snipArr = contributes?.optJSONArray("snippets")
                if (snipArr != null) {
                    for (i in 0 until snipArr.length()) {
                        val s = snipArr.getJSONObject(i)
                        snippets += ExtensionSnippet(
                            language = s.optString("language", "*"),
                            prefix = s.optString("prefix", ""),
                            body = s.optString("body", ""),
                        )
                    }
                }

                val themes = mutableListOf<ExtensionTheme>()
                val themeArr = contributes?.optJSONArray("themes")
                if (themeArr != null) {
                    for (i in 0 until themeArr.length()) {
                        val t = themeArr.getJSONObject(i)
                        val colors = mutableMapOf<String, String>()
                        val c = t.optJSONObject("colors")
                        if (c != null) {
                            for (key in c.keys()) colors[key] = c.optString(key)
                        }
                        themes += ExtensionTheme(t.optString("name", "Theme $i"), colors)
                    }
                }

                val keybindings = mutableListOf<ExtensionKeybinding>()
                val keyArr = contributes?.optJSONArray("keybindings")
                if (keyArr != null) {
                    for (i in 0 until keyArr.length()) {
                        val k = keyArr.getJSONObject(i)
                        keybindings += ExtensionKeybinding(
                            key = k.optString("key", ""),
                            command = k.optString("command", ""),
                        )
                    }
                }

                val serverId = contributes?.optString("languageServer", "")?.ifBlank { null }
                val languages = mutableListOf<String>()
                val langArr = contributes?.optJSONArray("languages")
                if (langArr != null) {
                    for (i in 0 until langArr.length()) languages += langArr.optString(i).lowercase()
                }

                result += ExtensionManifest(
                    id = dir.name,
                    name = json.optString("name", dir.name),
                    version = json.optString("version", "0.0.0"),
                    description = json.optString("description", ""),
                    enabled = json.optBoolean("enabled", true),
                    commands = commands,
                    snippets = snippets,
                    themes = themes,
                    keybindings = keybindings,
                    path = dir,
                    languageServerId = serverId,
                    languages = languages,
                )
            }
        }
        return result.sortedBy { it.name }
    }

    /** JSON consumed by the CodeMirror snippet source. */
    fun snippetsJson(): String {
        val arr = JSONArray()
        list().filter { it.enabled }.flatMap { it.snippets }.forEach { s ->
            arr.put(
                JSONObject()
                    .put("language", s.language)
                    .put("prefix", s.prefix)
                    .put("body", s.body),
            )
        }
        return arr.toString()
    }

    /** Every colour theme contributed by an enabled extension. */
    fun availableThemes(): List<ExtensionTheme> =
        list().filter { it.enabled }.flatMap { it.themes }.distinctBy { it.name }

    fun selectedThemeName(): String? =
        runCatching { themeChoice.readText().trim() }.getOrNull()?.ifBlank { null }

    fun selectTheme(name: String) {
        runCatching {
            themeChoice.parentFile?.mkdirs()
            themeChoice.writeText(name)
        }
    }

    /** The chosen theme (default "Gratux Dark"), as JSON consumed by window.applyTheme. */
    fun themeJson(): String {
        val themes = availableThemes()
        val chosen = selectedThemeName()?.let { n -> themes.firstOrNull { it.name == n } }
            ?: themes.firstOrNull { it.name == "Gratux Dark" }
            ?: themes.firstOrNull()
            ?: return "{}"
        val obj = JSONObject().put("name", chosen.name)
        val colors = JSONObject()
        chosen.colors.forEach { (k, v) -> colors.put(k, v) }
        obj.put("colors", colors)
        return obj.toString()
    }

    fun enabledCommands(): List<Pair<ExtensionCommand, String>> =
        list().filter { it.enabled }.flatMap { ext -> ext.commands.map { it to ext.id } }

    fun setEnabled(id: String, enabled: Boolean): Boolean {
        val file = File(File(root, id), "manifest.json")
        if (!file.isFile) return false
        return runCatching {
            val json = JSONObject(file.readText())
            json.put("enabled", enabled)
            file.writeText(json.toString(2))
            true
        }.getOrDefault(false)
    }

    fun delete(id: String): Boolean {
        if (id.isBlank() || id.contains("/") || id.contains("..")) return false
        return runCatching { File(root, id).deleteRecursively() }.getOrDefault(false)
    }

    /** Install an extension from a SAF folder (document tree) picked by the user. */
    fun install(context: Context, uri: Uri): String {
        ensureRoot()
        val tree = DocumentFile.fromTreeUri(context, uri) ?: error("Could not read the selected folder")
        val manifest = tree.findFile("manifest.json") ?: error("manifest.json not found in the selected folder")
        val content = context.contentResolver.openInputStream(manifest.uri)?.use {
            it.readBytes().toString(Charsets.UTF_8)
        } ?: error("Could not read manifest.json")
        val json = JSONObject(content)
        var id = json.optString("id", "").ifBlank { tree.name ?: "extension" }
        id = id.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        if (id.isBlank() || id == "." || id == "..") error("Invalid extension id")
        val target = File(root, id)
        if (target.exists()) target.deleteRecursively()
        target.mkdirs()
        copyTree(context, tree, target)
        return json.optString("name", id)
    }

    private fun copyTree(context: Context, source: DocumentFile, target: File) {
        for (child in source.listFiles()) {
            val name = child.name ?: continue
            if (child.isDirectory) {
                val dir = File(target, name)
                dir.mkdirs()
                copyTree(context, child, dir)
            } else if (child.isFile) {
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    File(target, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    fun sampleExtension() {
        ensureRoot()
        val dir = File(root, "hello-gratux")
        if (dir.exists()) return
        dir.mkdirs()
        File(dir, "manifest.json").writeText(
            """
            {
              "id": "hello-gratux",
              "name": "Hello Gratux",
              "version": "0.1.0",
              "description": "Sample extension: a command, a JS snippet, a theme and a keybinding.",
              "enabled": true,
              "contributes": {
                "commands": [
                  { "id": "hello.say", "title": "Say Hello from Gratux", "action": "builtin:hello" },
                  { "id": "hello.date", "title": "Show date in terminal", "action": "date" }
                ],
                "snippets": [
                  { "language": "js", "prefix": "log", "body": "console.log('${'$'}{1:value}');" },
                  { "language": "js", "prefix": "fn", "body": "function ${'$'}{1:name}(${'$'}{2:args}) {\n  ${'$'}{0}\n}" },
                  { "language": "*", "prefix": "todo", "body": "// TODO: ${'$'}{0}" }
                ],
                "themes": [
                  { "name": "Gratux Dark", "colors": { "background": "#1e1e1e", "foreground": "#d4d4d4", "gutter": "#252526", "accent": "#2a2d2e" } }
                ],
                "keybindings": [
                  { "key": "Ctrl+Shift+P", "command": "workbench.action.showCommands" }
                ]
              }
            }
            """.trimIndent(),
        )
    }
}
