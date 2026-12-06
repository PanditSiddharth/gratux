package com.gratux.editor

import com.gratux.linux.ExtensionManager
import com.gratux.linux.TermuxEnv
import org.json.JSONObject
import java.io.File

/** Installs language servers declared by the installed language extension packages. */
class LanguageExtensions(
    private val env: TermuxEnv,
    private val lsp: LspManager,
    private val extensions: ExtensionManager,
) {
    private val markers = File(env.filesDir, "state/lsp")
    private val legacyServers = listOf(
        "language-javascript" to "typescript",
        "language-python" to "pyright",
        "language-html" to "html",
        "language-css" to "css",
        "language-json" to "json",
        "language-cpp" to "clangd",
        "language-shell" to "shell",
        "language-yaml" to "yaml",
        "language-go" to "go",
        "language-rust" to "rust",
        "language-lua" to "lua",
    )

    /** Reads enabled state only from the exact legacy manifests previously generated here. */
    fun legacyEnabledStates(): Map<String, Boolean> = legacyServers.mapNotNull { (legacyId, serverId) ->
        val manifest = readLegacyManifest(legacyId, serverId) ?: return@mapNotNull null
        "gratux.${legacyId.removePrefix("language-")}" to manifest.optBoolean("enabled", true)
    }.toMap()

    /** Removes generated legacy manifests after their modern packages have been installed. */
    fun removeLegacyManifests() {
        legacyServers.forEach { (legacyId, serverId) ->
            val manifestFile = File(File(extensions.rootPath(), legacyId), "manifest.json")
            if (readLegacyManifest(legacyId, serverId) == null) return@forEach
            manifestFile.delete()
            manifestFile.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
        }
    }

    private fun readLegacyManifest(legacyId: String, serverId: String): JSONObject? {
        val file = File(File(extensions.rootPath(), legacyId), "manifest.json")
        if (!file.isFile) return null
        return runCatching {
            JSONObject(file.readText()).takeIf { manifest ->
                manifest.optString("id") == legacyId &&
                    manifest.optJSONObject("contributes")?.optString("languageServer") == serverId
            }
        }.getOrNull()
    }

    /**
     * Installs every language server declared in an extension manifest
     * (contributes.languageServers). Used right after an extension is installed, so the
     * user does not have to open the Language servers screen and press Install.
     * Returns 0 when everything is ready, otherwise the last failing exit code.
     */
    suspend fun setupForExtension(extensionId: String, manifestRaw: JSONObject, onLine: (String) -> Unit): Int {
        val arr = manifestRaw.optJSONObject("contributes")?.optJSONArray("languageServers") ?: return 0
        var worst = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            val spec = lsp.spec(id) ?: run {
                val langs = mutableSetOf<String>()
                o.optJSONArray("languages")?.let { a -> for (k in 0 until a.length()) langs += a.optString(k).lowercase() }
                val argArr = o.optJSONArray("args")
                val args = mutableListOf<String>()
                if (argArr != null) for (k in 0 until argArr.length()) args += argArr.optString(k)
                LanguageServerSpec(
                    id = id,
                    label = o.optString("label", id),
                    languages = langs,
                    languageId = o.optString("languageId", id),
                    executable = o.optString("command", id),
                    args = if (argArr != null) args else listOf("--stdio"),
                    installCommand = o.optString("installCommand", ""),
                    description = o.optString("description", ""),
                ).also { lsp.registerExtensionServer(it, extensionId) }
            }
            if (spec.installCommand.isBlank()) continue
            if (lsp.isInstalled(spec)) {
                onLine("${spec.label} is already installed.\n")
                continue
            }
            val code = setup(id, onLine)
            if (code != 0) worst = code
        }
        return worst
    }

    /** Installs and configures a server contributed by an enabled language extension. */
    suspend fun setup(serverId: String, onLine: (String) -> Unit): Int {
        val spec = lsp.spec(serverId)
        if (spec == null) {
            onLine("Unknown language server: $serverId\n")
            return -1
        }
        // npm based servers need Node.js; install it first instead of failing with "npm: not found".
        if (spec.installCommand.startsWith("npm ") &&
            !File(env.prefix, "bin/npm").isFile && !File(env.prefix, "bin/node").isFile
        ) {
            onLine("Node.js is missing, installing it first...\n")
            val nodeCode = com.gratux.linux.Shell(env).run("\"\$PREFIX/bin/sid\" install nodejs", onLine = onLine)
            if (nodeCode != 0) {
                onLine("Could not install Node.js (exit $nodeCode). Run 'sid install nodejs' in the terminal.\n")
                return nodeCode
            }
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
