package com.gratux.editor

import android.util.Log
import com.gratux.linux.Shell
import com.gratux.linux.TermuxEnv
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class LanguageServerSpec(
    val id: String,
    val label: String,
    val languages: Set<String>,
    val languageId: String,
    val executable: String,
    val args: List<String> = listOf("--stdio"),
    val installCommand: String,
    val description: String,
)

data class ServerStatus(val spec: LanguageServerSpec, val installed: Boolean, val running: Boolean)

/** Manages one LSP process per language and exposes completions to the editor. */
class LspManager(private val env: TermuxEnv) {

    private val clients = ConcurrentHashMap<String, LspClient>()
    private val extensionSpecs = java.util.concurrent.ConcurrentHashMap<String, LanguageServerSpec>()
    private val extensionOwners = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val languageAliases = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    @Volatile private var extensionPermissionChecker: (String) -> Boolean = { true }

    /** (serverId, uri, LSP diagnostics array) -> painted by the extension runtime. */
    @Volatile private var diagnosticsListener: ((String, String, org.json.JSONArray) -> Unit)? = null

    /** Every server is contributed by an installed extension package. */
    val specs: List<LanguageServerSpec>
        get() = extensionSpecs.values.toList()

    fun specFor(lang: String): LanguageServerSpec? {
        val l = lang.lowercase().trim()
        val aliases = languageAliases[l].orEmpty()
        return specs.firstOrNull { l in it.languages || aliases.any { alias -> alias in it.languages } }
    }

    fun spec(id: String): LanguageServerSpec? = specs.firstOrNull { it.id == id }

    /** Registers a language server declared or created by an extension. */
    fun registerExtensionServer(spec: LanguageServerSpec, extensionId: String) {
        if (spec.id.isBlank()) return
        extensionSpecs[spec.id] = spec
        extensionOwners[spec.id] = extensionId
    }

    fun setExtensionPermissionChecker(checker: (String) -> Boolean) {
        extensionPermissionChecker = checker
    }

    /**
     * Receives every `publishDiagnostics` batch from every running server, so the
     * editor can paint errors as soon as the server reports them.
     */
    fun setDiagnosticsListener(listener: ((serverId: String, uri: String, diagnostics: org.json.JSONArray) -> Unit)?) {
        diagnosticsListener = listener
    }

    fun ownerOfServer(id: String): String? = extensionOwners[id]

    fun isServerAuthorized(id: String): Boolean =
        extensionOwners[id]?.let(extensionPermissionChecker) ?: true

    fun unregisterExtensionServer(id: String) {
        extensionSpecs.remove(id)
        extensionOwners.remove(id)
        clients.remove(id)?.let { runCatching { it.close() } }
    }

    fun unregisterExtensionServers(extensionId: String) {
        extensionOwners.filterValues { it == extensionId }.keys.toList().forEach(::unregisterExtensionServer)
    }
    /** Maps a language id contributed by an extension to file extensions. */
    fun registerLanguageAlias(id: String, extensions: org.json.JSONArray?) {
        if (id.isBlank() || extensions == null) return
        val set = languageAliases.getOrPut(id.lowercase()) { java.util.Collections.synchronizedSet(mutableSetOf()) }
        for (i in 0 until extensions.length()) set.add(extensions.optString(i).removePrefix(".").lowercase())
    }

    fun languageList(): org.json.JSONArray {
        val out = org.json.JSONArray()
        val seen = mutableSetOf<String>()
        specs.forEach { spec ->
            if (seen.add(spec.id)) {
                out.put(
                    org.json.JSONObject()
                        .put("id", spec.id)
                        .put("extensions", org.json.JSONArray(spec.languages.toList()))
                        .put("aliases", org.json.JSONArray(listOf(spec.label))),
                )
            }
        }
        languageAliases.forEach { (language, extensions) ->
            if (seen.add(language)) {
                out.put(
                    org.json.JSONObject()
                        .put("id", language)
                        .put("extensions", org.json.JSONArray(extensions.toList()))
                        .put("aliases", org.json.JSONArray()),
                )
            }
        }
        return out
    }

    /** Creates a client and hooks it up to the diagnostics listener. */
    private fun newClient(spec: LanguageServerSpec): LspClient {
        val client = LspClient(spec, env, env.workspace.apply { mkdirs() })
        client.onDiagnostics = { uri, diagnostics ->
            diagnosticsListener?.invoke(spec.id, uri, diagnostics)
        }
        return client
    }

    fun startServerById(id: String): Boolean {
        val spec = spec(id) ?: return false
        if (!isServerAuthorized(id)) return false
        if (!isInstalled(spec)) return false
        clients.computeIfAbsent(spec.id) { newClient(spec) }
        return true
    }

    fun stopServerById(id: String): Boolean {
        clients.remove(id)?.let { runCatching { it.close() } }
        return true
    }

    fun isInstalled(spec: LanguageServerSpec): Boolean {
        if (!File(env.prefix, "bin/${spec.executable}").isFile) return false
        // typescript-language-server needs the classic tsserver. TypeScript 7's
        // native-preview package has no lib/tsserver.js and no Android binary, so a
        // `npm install -g typescript` (without @5) leaves a server that starts but
        // cannot answer completion. Treat that as "not installed" so the editor
        // offers Install, which runs the extension's pinned `typescript@5` command.
        if (spec.id == "typescript" &&
            !File(env.prefix, "lib/node_modules/typescript/lib/tsserver.js").isFile
        ) {
            return false
        }
        return true
    }

    fun statuses(): List<ServerStatus> = specs.map {
        ServerStatus(it, isInstalled(it), clients.containsKey(it.id))
    }

    /** True when [lang] has a contributed server that is installed and authorized. */
    fun isReady(lang: String): Boolean {
        val spec = specFor(lang) ?: return false
        return isServerReady(spec)
    }

    fun isServerReady(spec: LanguageServerSpec): Boolean =
        isServerAuthorized(spec.id) && isInstalled(spec)

    /** The running client for [lang], or null when the server is missing/unauthorized. */
    private fun clientFor(lang: String): LspClient? {
        val spec = specFor(lang) ?: run {
            Log.d("GratuxLSP", "No language server for '$lang'")
            return null
        }
        if (!isServerAuthorized(spec.id)) {
            Log.w("GratuxLSP", "${spec.id}: lsp.register permission is not granted")
            return null
        }
        if (!isInstalled(spec)) {
            Log.w("GratuxLSP", "${spec.id}: ${spec.executable} is not installed")
            return null
        }
        return try {
            clients.computeIfAbsent(spec.id) { newClient(spec) }
        } catch (e: Exception) {
            Log.e("GratuxLSP", "Could not start ${spec.id}", e)
            null
        }
    }

    fun complete(lang: String, uri: String, text: String, line: Int, character: Int): List<LspCompletion> {
        val client = clientFor(lang) ?: return emptyList()
        return runCatching { client.complete(uri, text, line, character) }
            .onFailure { Log.e("GratuxLSP", "Completion failed for $lang", it) }
            .getOrDefault(emptyList())
    }

    fun hover(lang: String, uri: String, text: String, line: Int, character: Int): String? {
        val client = clientFor(lang) ?: return null
        return runCatching { client.hover(uri, text, line, character) }
            .onFailure { Log.e("GratuxLSP", "Hover failed for $lang", it) }
            .getOrNull()
    }

    fun definition(lang: String, uri: String, text: String, line: Int, character: Int): org.json.JSONArray {
        val client = clientFor(lang) ?: return org.json.JSONArray()
        return runCatching { client.definition(uri, text, line, character) }
            .onFailure { Log.e("GratuxLSP", "Definition failed for $lang", it) }
            .getOrDefault(org.json.JSONArray())
    }

    fun diagnostics(lang: String, uri: String, text: String): org.json.JSONArray {
        val client = clientFor(lang) ?: return org.json.JSONArray()
        return runCatching { client.diagnostics(uri, text) }
            .onFailure { Log.e("GratuxLSP", "Diagnostics failed for $lang", it) }
            .getOrDefault(org.json.JSONArray())
    }

    /** Installs a language server and rewrites npm's /usr/bin/env node shebangs. */
    suspend fun install(spec: LanguageServerSpec, onLine: (String) -> Unit): Int {
        val shell = Shell(env)
        env.ensureDirs()
        val command = when {
            spec.installCommand.startsWith("npm ") ->
                "export npm_config_prefix=\"\$PREFIX\"; export NODE_EXTRA_CA_CERTS=\"\$PREFIX/etc/tls/cert.pem\"; ${spec.installCommand}"
            spec.installCommand.startsWith("sid ") ->
                spec.installCommand.replaceFirst("sid ", "\"\$PREFIX/bin/sid\" ")
            else -> spec.installCommand
        }
        val code = shell.run(command, onLine = onLine)
        fixNodeShebangs()
        return code
    }

    private fun fixNodeShebangs() {
        val bin = File(env.prefix, "bin")
        val node = File(env.prefix, "bin/node").absolutePath
        bin.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val head = runCatching { file.useLines { it.firstOrNull() } }.getOrNull() ?: return@forEach
            if (head.contains("/usr/bin/env node")) {
                runCatching {
                    val lines = file.readLines().toMutableList()
                    if (lines.isNotEmpty()) lines[0] = "#!$node"
                    file.writeText(lines.joinToString("\n") + "\n")
                    file.setExecutable(true, false)
                }
            }
        }
    }

    fun stopAll() {
        clients.values.forEach { runCatching { it.close() } }
        clients.clear()
    }
}
