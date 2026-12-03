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

    /** Installs and configures a server contributed by an enabled language extension. */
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
