package com.gratux.extensions.runtime

import com.gratux.editor.LanguageServerSpec
import com.gratux.editor.LspManager
import com.gratux.extensions.*
import org.json.JSONArray
import org.json.JSONObject

/** Loads, activates, reloads and deactivates extensions in the JS host. */
internal class RuntimeLoader(
    private val state: RuntimeState,
    private val store: ExtensionStore,
    private val paths: ExtensionPaths,
    private val lsp: LspManager,
    private val ui: ExtensionUiState,
    private val callbacks: IdeCallbacks,
    /** Runs when every extension is deactivated, to drop native-side provider registrations. */
    private val onDeactivateAll: () -> Unit = {},
) {
    private val random = java.security.SecureRandom()

    /** Loads every enabled extension into the JS host. Activation follows its events. */
    fun loadAll() {
        val host = state.host ?: return
        ui.views.clear()
        for (entry in store.all().sortedBy { it.id }) {
            if (!entry.enabled) {
                state.disabled += entry.id
                continue
            }
            val manifest = runCatching { ManifestParser.parse(paths.packageDir(entry.id)) }
                .onFailure { ui.log(entry.id, "error", "Manifest is broken: ${it.message}") }
                .getOrNull() ?: continue
            state.manifests[entry.id] = manifest
            // Bundled, verified language packs are first-party. Grant the permissions
            // they need to register a server, expose editor providers and publish
            // diagnostics automatically, so an extension installed by an older build
            // (or before the grant existed) works without the user hunting for the
            // Language servers screen.
            if (entry.verified && manifest.publisher == "gratux") {
                val autoGrant = listOf(
                    Permissions.LSP_REGISTER,
                    Permissions.LANGUAGES_REGISTER,
                    Permissions.EDITOR_DECORATIONS,
                    Permissions.COMMANDS_REGISTER,
                    Permissions.UI_NOTIFICATIONS,
                ).filter { it in manifest.permissions && it !in entry.grantedPermissions }
                if (autoGrant.isNotEmpty()) store.grant(entry.id, autoGrant)
            }
            registerContributions(manifest)
            if (!manifest.hasCode) continue
            val code = runCatching { manifest.mainFile.readText() }.getOrNull() ?: continue
            val token = newToken(entry.id)
            val manifestJson = JSONObject(manifest.raw.toString())
                .put("__extensionPath", paths.packageDir(entry.id).absolutePath)
            host.loadExtension(entry.id, token, manifestJson.toString(), code)
        }
        // Ask every extension that wants startup activation to activate.
        host.emit("platform.started", "{}")
        activateForEvent("onStartupFinished")
        ui.extensionsRevision++
    }

    private fun registerContributions(manifest: ExtensionManifest) {
        for (command in manifest.contributes.commands) {
            state.commandOwners[command.id] = manifest.id
        }
        for (view in manifest.contributes.views) {
            if (ui.views.none { it.viewId == view.id }) {
                ui.views.add(
                    ExtensionViewInstance(
                        viewId = view.id,
                        extensionId = manifest.id,
                        title = view.title,
                        location = view.location,
                        icon = view.icon,
                    ),
                )
            }
        }
        manifest.contributes.languageServers.forEach { server ->
            lsp.registerExtensionServer(
                LanguageServerSpec(
                    id = server.id,
                    label = server.label,
                    languages = server.languages.toSet(),
                    languageId = server.languageId,
                    executable = server.command,
                    args = server.args,
                    installCommand = server.installCommand,
                    description = "Provided by ${manifest.name}",
                ),
                manifest.id,
            )
        }
    }

    fun activateForEvent(event: String) {
        val host = state.host ?: return
        for ((id, manifest) in state.manifests) {
            if (id in state.disabled) continue
            if (!store.get(id)?.enabled!!) continue
            if (manifest.hasCode && manifest.activatesOn(event)) {
                host.activate(id, event)
            }
        }
    }

    fun activateExtension(id: String) {
        val manifest = state.manifests[id] ?: return
        if (!manifest.hasCode) return
        state.host?.activate(id, "manual")
    }

    fun deactivateAll() {
        state.tokens.keys.forEach { id -> state.host?.deactivate(id) }
        state.manifests.keys.toList().forEach(lsp::unregisterExtensionServers)
        // The JS host forgets its providers on deactivate; forget the native copies
        // too, otherwise every reload leaves one more duplicate registration behind.
        onDeactivateAll()
        state.tokens.clear()
        state.identities.clear()
        state.commandOwners.clear()
        state.manifests.clear()
        state.disabled.clear()
    }

    /** Reloads every enabled extension (after install, update, enable or disable). */
    fun reload() {
        deactivateAll()
        ui.views.clear()
        ui.extensionsRevision++
        if (state.hostReady) {
            state.contributionsReady = false
            try {
                loadAll()
            } finally {
                state.contributionsReady = true
            }
        }
        callbacks.notifyExtensionsChanged()
    }

    /** Commands contributed by enabled extensions, for the command palette. */
    fun paletteCommands(): List<CommandContribution> {
        val out = mutableListOf<CommandContribution>()
        for (entry in store.all()) {
            if (!entry.enabled) continue
            val manifest = state.manifests[entry.id] ?: continue
            out += manifest.contributes.commands
        }
        return out
    }

    fun snippetsJson(): String {
        val snippets = JSONArray()
        for (entry in store.all()) {
            if (!entry.enabled) continue
            val manifest = state.manifests[entry.id] ?: continue
            manifest.contributes.snippets.forEach { snippet ->
                snippets.put(
                    JSONObject()
                        .put("language", snippet.language)
                        .put("prefix", snippet.prefix)
                        .put("body", snippet.body),
                )
            }
        }
        return snippets.toString()
    }

    private fun newToken(extensionId: String): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        state.tokens[extensionId] = token
        state.identities[token] = extensionId
        return token
    }
}
