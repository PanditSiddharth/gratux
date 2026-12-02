package com.gratux.editor

import com.gratux.linux.ExtensionManager
import com.gratux.linux.ExtensionSnippet
import com.gratux.linux.TermuxEnv
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class BundledLanguage(
    val id: String,
    val name: String,
    val serverId: String,
    val languages: List<String>,
    val description: String,
    val snippets: List<ExtensionSnippet>,
)

/**
 * Bundled "language extensions" in the same format as user-installed Gratux
 * extensions. Each one contributes a `languageServer` id and a command that
 * installs and configures the matching server. This gives every language the
 * same install/run workflow instead of a separate hard-coded settings screen.
 */
class LanguageExtensions(
    private val env: TermuxEnv,
    private val lsp: LspManager,
    private val extensions: ExtensionManager,
) {
    private val markers = File(env.filesDir, "state/lsp")

    val bundled = listOf(
        BundledLanguage(
            id = "language-javascript",
            name = "JavaScript / TypeScript",
            serverId = "typescript",
            languages = listOf("js", "jsx", "ts", "tsx", "mjs", "cjs"),
            description = "Real IntelliSense for JS/TS via typescript-language-server.",
            snippets = listOf(
                ExtensionSnippet("js", "log", "console.log(${'$'}{1:value});"),
                ExtensionSnippet("js", "fn", "function ${'$'}{1:name}(${'$'}{2:args}) {\n  ${'$'}{0}\n}"),
                ExtensionSnippet("js", "arrow", "const ${'$'}{1:name} = (${'$'}{2:args}) => ${'$'}{0};"),
                ExtensionSnippet("ts", "iface", "interface ${'$'}{1:Name} {\n  ${'$'}{0}\n}"),
            ),
        ),
        BundledLanguage(
            id = "language-python",
            name = "Python",
            serverId = "pyright",
            languages = listOf("py", "pyw"),
            description = "Pyright completions and type checking for Python.",
            snippets = listOf(
                ExtensionSnippet("py", "def", "def ${'$'}{1:name}(${'$'}{2:args}):\n    ${'$'}{0}"),
                ExtensionSnippet("py", "class", "class ${'$'}{1:Name}:\n    ${'$'}{0}"),
                ExtensionSnippet("py", "main", "if __name__ == \"__main__\":\n    ${'$'}{0}"),
            ),
        ),
        BundledLanguage(
            id = "language-html",
            name = "HTML",
            serverId = "html",
            languages = listOf("html", "htm", "xml"),
            description = "VS Code HTML language server: tag and attribute completions.",
            snippets = listOf(
                ExtensionSnippet("html", "html", "<!doctype html>\n<html>\n<head>\n  <meta charset=\"utf-8\">\n  <title>${'$'}{1:title}</title>\n</head>\n<body>\n  ${'$'}{0}\n</body>\n</html>"),
            ),
        ),
        BundledLanguage(
            id = "language-css",
            name = "CSS / SCSS",
            serverId = "css",
            languages = listOf("css", "scss", "less"),
            description = "VS Code CSS language server for properties and values.",
            snippets = listOf(
                ExtensionSnippet("css", "flex", "display: flex;\nalign-items: center;\njustify-content: center;"),
            ),
        ),
        BundledLanguage(
            id = "language-json",
            name = "JSON",
            serverId = "json",
            languages = listOf("json"),
            description = "VS Code JSON language server with schema-aware completions.",
            snippets = emptyList(),
        ),
        BundledLanguage(
            id = "language-cpp",
            name = "C / C++",
            serverId = "clangd",
            languages = listOf("c", "cc", "cpp", "cxx", "h", "hpp"),
            description = "clangd completions for C and C++.",
            snippets = listOf(
                ExtensionSnippet("c", "main", "int main(int argc, char **argv) {\n  ${'$'}{0}\n  return 0;\n}"),
                ExtensionSnippet("cpp", "inc", "#include <${'$'}{1:header}>"),
            ),
        ),
        BundledLanguage(
            id = "language-shell",
            name = "Shell",
            serverId = "shell",
            languages = listOf("sh", "bash", "zsh"),
            description = "bash-language-server for shell scripts.",
            snippets = listOf(
                ExtensionSnippet("sh", "fn", "${'$'}{1:name}() {\n  ${'$'}{0}\n}"),
                ExtensionSnippet("sh", "if", "if [ ${'$'}{1:cond} ]; then\n  ${'$'}{0}\nfi"),
            ),
        ),
        BundledLanguage(
            id = "language-yaml",
            name = "YAML",
            serverId = "yaml",
            languages = listOf("yaml", "yml"),
            description = "YAML language server for keys and schema validation.",
            snippets = emptyList(),
        ),
        BundledLanguage(
            id = "language-go",
            name = "Go",
            serverId = "go",
            languages = listOf("go"),
            description = "gopls completions for Go source files.",
            snippets = listOf(
                ExtensionSnippet("go", "main", "package main\n\nfunc main() {\n  ${'$'}{0}\n}"),
                ExtensionSnippet("go", "func", "func ${'$'}{1:name}(${'$'}{2:args}) {\n  ${'$'}{0}\n}"),
            ),
        ),
        BundledLanguage(
            id = "language-rust",
            name = "Rust",
            serverId = "rust",
            languages = listOf("rs"),
            description = "rust-analyzer completions for Rust.",
            snippets = listOf(
                ExtensionSnippet("rs", "main", "fn main() {\n    ${'$'}{0}\n}"),
                ExtensionSnippet("rs", "struct", "struct ${'$'}{1:Name} {\n    ${'$'}{0}\n}"),
            ),
        ),
        BundledLanguage(
            id = "language-lua",
            name = "Lua",
            serverId = "lua",
            languages = listOf("lua"),
            description = "lua-language-server completions for Lua.",
            snippets = listOf(
                ExtensionSnippet("lua", "fn", "function ${'$'}{1:name}(${'$'}{2:args})\n  ${'$'}{0}\nend"),
            ),
        ),
    )

    fun bundledFor(serverId: String): BundledLanguage? = bundled.firstOrNull { it.serverId == serverId }

    /** Writes/refreshes manifests so bundled extensions appear in the Extensions screen. */
    fun ensureManifests() {
        extensions.ensureRoot()
        bundled.forEach { b ->
            val dir = File(extensions.rootPath(), b.id)
            val file = File(dir, "manifest.json")
            val enabled = if (file.isFile) {
                runCatching { JSONObject(file.readText()).optBoolean("enabled", true) }.getOrDefault(true)
            } else true
            dir.mkdirs()
            file.writeText(manifest(b, enabled).toString(2))
        }
    }

    private fun manifest(b: BundledLanguage, enabled: Boolean): JSONObject {
        val commands = JSONArray().put(
            JSONObject()
                .put("id", "lsp.${b.serverId}.setup")
                .put("title", "${b.name}: Install / configure language server")
                .put("action", "builtin:lsp:${b.serverId}"),
        )
        val snippets = JSONArray()
        b.snippets.forEach { s ->
            snippets.put(JSONObject().put("language", s.language).put("prefix", s.prefix).put("body", s.body))
        }
        val langs = JSONArray()
        b.languages.forEach { langs.put(it) }
        return JSONObject()
            .put("id", b.id)
            .put("name", b.name + " Language Support")
            .put("version", "1.0.0")
            .put("description", b.description)
            .put("enabled", enabled)
            .put("contributes", JSONObject()
                .put("languageServer", b.serverId)
                .put("languages", langs)
                .put("commands", commands)
                .put("snippets", snippets))
    }

    fun isInstalled(serverId: String): Boolean {
        val spec = lsp.spec(serverId) ?: return false
        return lsp.isInstalled(spec)
    }

    fun isConfigured(serverId: String): Boolean =
        isInstalled(serverId) && File(markers, "$serverId.ok").isFile

    /** Installs and configures a server; streams output back to the caller. */
    suspend fun setup(serverId: String, onLine: (String) -> Unit): Int {
        val spec = lsp.spec(serverId)
        if (spec == null) {
            onLine("Unknown language server: $serverId\n")
            return -1
        }
        onLine("Installing ${spec.label}...\n")
        val code = lsp.install(spec, onLine)
        if (code == 0) {
            markers.mkdirs()
            File(markers, "$serverId.ok").writeText("${spec.installCommand}\n")
            onLine("Configured ${spec.label}. It starts automatically for matching files.\n")
        } else {
            onLine("Setup failed (exit $code).\n")
        }
        return code
    }
}
