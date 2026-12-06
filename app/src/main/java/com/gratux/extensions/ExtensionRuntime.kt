package com.gratux.extensions

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.gratux.ai.AiSettings
import com.gratux.editor.EditorState
import com.gratux.editor.LspManager
import com.gratux.extensions.runtime.RuntimeAi
import com.gratux.extensions.runtime.RuntimeAndroidApi
import com.gratux.extensions.runtime.RuntimeApiTable
import com.gratux.extensions.runtime.RuntimeCommands
import com.gratux.extensions.runtime.RuntimeDiagnostics
import com.gratux.extensions.runtime.RuntimeDispatcher
import com.gratux.extensions.runtime.RuntimeEditorApi
import com.gratux.extensions.runtime.RuntimeEvents
import com.gratux.extensions.runtime.RuntimeFileOps
import com.gratux.extensions.runtime.RuntimeFsApi
import com.gratux.extensions.runtime.RuntimeLanguagesApi
import com.gratux.extensions.runtime.RuntimeLoader
import com.gratux.extensions.runtime.RuntimeLogs
import com.gratux.extensions.runtime.RuntimeNetwork
import com.gratux.extensions.runtime.RuntimePermissionGate
import com.gratux.extensions.runtime.RuntimeProviders
import com.gratux.extensions.runtime.RuntimeState
import com.gratux.extensions.runtime.RuntimeStorageApi
import com.gratux.extensions.runtime.RuntimeTerminals
import com.gratux.extensions.runtime.RuntimeWindowApi
import com.gratux.linux.TermuxEnv
import com.gratux.linux.Workspace
import com.gratux.terminal.TermuxTerminalSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Hooks into the IDE that the extension runtime needs but does not own. */
interface IdeCallbacks {
    fun openFile(path: String, line: Int, column: Int)
    fun saveActive(): Boolean
    fun createTerminal(cwd: String, name: String, show: Boolean): TermuxTerminalSession
    fun showTerminal(session: TermuxTerminalSession)
    fun closeTerminal(session: TermuxTerminalSession)
    fun terminalSessions(): List<TermuxTerminalSession>
    fun activeTerminalOrNull(): TermuxTerminalSession? = terminalSessions().lastOrNull()
    fun terminalForId(id: String): TermuxTerminalSession? = null
    fun notifyExtensionsChanged() {}
    fun runBuiltinCommand(id: String, args: List<Any?>): Any? = throw IllegalArgumentException("Unknown command $id")
}

/**
 * The Kotlin half of the extension platform: keeps the installed set, enforces
 * permissions, routes API calls from the JavaScript host to real Android
 * services, and dispatches events to extensions.
 *
 * This class is the stable public facade; the work is done by the classes in
 * the `runtime/` folder next to it:
 *  - [RuntimeState]          shared mutable state
 *  - [RuntimeLoader]         load / activate / reload / deactivate extensions
 *  - [RuntimeDispatcher]     routes host calls to the API classes below
 *  - [RuntimePermissionGate] declared + granted permission checks
 *  - [RuntimeEvents]         IDE -> extension events
 *  - [RuntimeCommands], [RuntimeWindowApi], [RuntimeFsApi], [RuntimeEditorApi],
 *    [RuntimeLanguagesApi], [RuntimeStorageApi], [RuntimeAndroidApi],
 *    [RuntimeTerminals], [RuntimeNetwork], [RuntimeAi]   the `*.` APIs
 *  - [RuntimeProviders], [RuntimeDiagnostics]            editor providers / problems
 *
 * Security model:
 *  - every load gets a random token; [ExtensionHost] never trusts the extension
 *    id that arrives from JavaScript, it looks the id up from the token;
 *  - permissions are re-checked on every call, so revoking one takes effect at
 *    once without restarting the extension;
 *  - only `callSync` reads are allowed without an explicit permission check on
 *    paths outside the workspace.
 */
class ExtensionRuntime(
    private val context: Context,
    private val env: TermuxEnv,
    private val workspace: Workspace,
    private val editor: EditorState,
    private val lsp: LspManager,
    private val aiSettings: AiSettings,
    val ui: ExtensionUiState,
    private val paths: ExtensionPaths,
    private val store: ExtensionStore,
    private val storage: ExtensionStorage,
    private val installer: ExtensionInstaller,
    val registry: ExtensionRegistryProvider,
    private val callbacks: IdeCallbacks,
) : ExtensionHost.Listener {

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = Dispatchers.IO

    private val state = RuntimeState()
    private val gate = RuntimePermissionGate(state, store, ui)
    private val logs = RuntimeLogs(paths)
    private val loader = RuntimeLoader(
        state, store, paths, lsp, ui, callbacks,
        // Deactivating drops the JS-side providers, so drop the native copies too
        // (otherwise each reload multiplies completion results). Invoked lazily,
        // long after `providers` below has been initialised.
        onDeactivateAll = { providers.unregisterAll() },
    )
    private val diagnostics = RuntimeDiagnostics(ui, editor, state::emit)
    private val providers = RuntimeProviders(
        editor = editor,
        host = { state.host },
        selectionJson = { state.selectionJson },
        nextId = { state.requestSequence.getAndIncrement() },
    )
    private val commands = RuntimeCommands(state, ui, callbacks, scope, loader::activateExtension)
    private val window = RuntimeWindowApi(state, ui, paths, gate)
    private val events = RuntimeEvents(state, diagnostics, main, loader::activateForEvent)
    private val dispatcher = RuntimeDispatcher(
        state = state,
        store = store,
        ui = ui,
        scope = scope,
        io = io,
        gate = gate,
        commands = commands,
        window = window,
        fs = RuntimeFsApi(workspace, gate, callbacks),
        editor = RuntimeEditorApi(state, editor, callbacks, io),
        languages = RuntimeLanguagesApi(lsp, providers, diagnostics, ui, io),
        storage = RuntimeStorageApi(context, storage, workspace, state),
        android = RuntimeAndroidApi(context, env, ui) { workspace.root.absolutePath },
        terminals = RuntimeTerminals(env, workspace, callbacks),
        network = RuntimeNetwork(io, state::emit),
        ai = RuntimeAi(aiSettings, scope, state::emit),
        providers = providers,
    )

    @Volatile
    private var hostContainer: android.view.ViewGroup? = null

    /** Pending debounced "send this document to its language server" job. */
    private var serverSyncJob: Job? = null

    var isStarted: Boolean = false
        private set

    init {
        lsp.setExtensionPermissionChecker { extensionId ->
            allowed(extensionId, Permissions.LSP_REGISTER)
        }
        // Paint errors the moment the language server publishes them. The extension's
        // own pull (lsp.diagnostics) has to be answered within a timeout and could
        // return a stale batch, which is why red lines were missing. The owner is the
        // extension that registered the server, so a later pull from the extension
        // replaces this entry instead of adding a second copy.
        lsp.setDiagnosticsListener { serverId, uri, raw ->
            val owner = lsp.ownerOfServer(serverId) ?: serverId
            val converted = JSONArray()
            for (i in 0 until raw.length()) {
                val d = raw.optJSONObject(i) ?: continue
                // LSP severity is 1-based (1 Error); the SDK / RuntimeDiagnostics is 0-based.
                val lspSeverity = if (d.has("severity") && !d.isNull("severity")) d.optInt("severity", 1) else 1
                val entry = JSONObject()
                    .put("message", d.optString("message"))
                    .put("severity", (lspSeverity - 1).coerceIn(0, 3))
                d.optJSONObject("range")?.let { entry.put("range", it) }
                if (d.has("code") && !d.isNull("code")) entry.put("code", d.get("code").toString())
                if (d.has("source") && !d.isNull("source")) entry.put("source", d.optString("source"))
                d.optJSONObject("codeDescription")?.optString("href", "")?.takeIf { it.isNotBlank() }
                    ?.let { entry.put("href", it) }
                converted.put(entry)
            }
            main.post { diagnostics.set(owner, uri, converted) }
        }
    }

    // --------------------------------------------------------------- lifecycle

    /** 1x1 container that keeps the host WebView attached to the window. */
    fun attachHostView(parent: android.view.ViewGroup) {
        hostContainer = parent
        state.host?.attach(parent)
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        paths.ensure()
        val view = ExtensionHost(context, this)
        state.host = view
        view.start()
        hostContainer?.let { view.attach(it) }
    }

    fun stop() {
        deactivateAll()
        serverSyncJob?.cancel()
        lsp.setDiagnosticsListener(null)
        state.host?.dispose()
        state.host = null
        isStarted = false
        state.hostReady = false
        state.contributionsReady = false
        logs.close()
    }

    override fun onReady() {
        state.hostReady = true
        ui.log("platform", "info", "Extension host ready (SDK ${ExtensionPlatform.SDK_VERSION})")
        main.post {
            try {
                loader.loadAll()
            } finally {
                state.contributionsReady = true
            }
        }
    }

    fun reload() = loader.reload()

    fun activateForEvent(event: String) = loader.activateForEvent(event)

    fun activateExtension(id: String) = loader.activateExtension(id)

    fun deactivateAll() = loader.deactivateAll()

    /** Commands contributed by enabled extensions, for the command palette. */
    fun paletteCommands(): List<CommandContribution> = loader.paletteCommands()

    fun snippetsJson(): String = loader.snippetsJson()

    // ------------------------------------------------------------- IDE events

    /** Called by the IDE when the open document changed. */
    fun onDocumentChanged(text: String, path: String, languageId: String, dirty: Boolean) {
        events.onDocumentChanged(text, path, languageId, dirty)
        syncDocumentWithServer(text, path, languageId)
    }

    /**
     * Sends the edited document to its language server shortly after typing stops.
     *
     * Only the JavaScript/TypeScript extension contains code that asks for diagnostics.
     * Declarative language packs (Python, CSS, Go, JSON, YAML, Rust, C++, Lua, Shell,
     * HTML) are just a manifest, so for them the server only ever saw the document when
     * a completion or hover happened to run, and errors never appeared. The server's
     * answer comes back through the diagnostics listener registered in `init`.
     */
    private fun syncDocumentWithServer(text: String, path: String, languageId: String) {
        if (path.isBlank() || languageId.isBlank()) return
        serverSyncJob?.cancel()
        val uri = if (path.startsWith("content:") || path.startsWith("file:")) path else "file://$path"
        serverSyncJob = scope.launch(io) {
            delay(500)
            if (!lsp.isReady(languageId)) return@launch
            // Syncs the text (didOpen/didChange) and waits for the server's reply.
            lsp.diagnostics(languageId, uri, text)
        }
    }

    fun onSelectionChanged(selectionsJson: String) = events.onSelectionChanged(selectionsJson)

    fun onActiveDocumentChanged(path: String, languageId: String) =
        events.onActiveDocumentChanged(path, languageId)

    fun onSaved(path: String) = events.onSaved(path)

    fun onFilesChanged(paths: List<String>, kind: String) = events.onFilesChanged(paths, kind)

    fun onLifecycle(state: String) = events.onLifecycle(state)

    // ---------------------------------------------------- commands and views

    /** Runs a contributed command from the command palette or a status bar item. */
    fun runCommand(id: String, vararg args: Any?) = commands.run(id, args)

    fun cancelProgress(id: String) = window.cancelProgress(id)

    /** Called by the IDE when the user opens a contributed view. */
    fun openView(viewId: String) = window.openView(viewId)

    fun closeView(viewId: String) = window.closeView(viewId)

    /** Resolves a WebView resource only when its canonical path stays in the package. */
    fun resolveWebviewAsset(extensionId: String, relativePath: String): File? =
        window.resolveWebviewAsset(extensionId, relativePath)

    /** Remote content in extension views is subject to the same explicit network grant as fetch(). */
    fun canLoadRemoteViewContent(extensionId: String): Boolean =
        window.canLoadRemoteViewContent(extensionId)

    /** Message posted by the WebView that renders a contributed view. */
    fun onViewHostMessage(viewId: String, message: Any?) = window.onViewHostMessage(viewId, message)

    // ------------------------------------------------------------- host events

    override fun onSyncCall(extensionId: String, method: String, params: JSONObject): String =
        dispatcher.onSyncCall(extensionId, method, params)

    override fun onAsyncCall(requestId: Long, extensionId: String, method: String, params: JSONObject) =
        dispatcher.onAsyncCall(requestId, extensionId, method, params)

    override fun onExtensionLog(extensionId: String, level: String, message: String) {
        main.post {
            ui.log(extensionId, level, message)
            logs.write(extensionId, level, message)
        }
    }

    override fun onCrash(message: String, stack: String?) {
        main.post {
            ui.log("platform", "error", message)
            ui.lastError = message
            if (stack != null) ui.log("platform", "error", stack)
        }
    }

    /** Called by [ExtensionHost] before dispatch; returns the real extension id. */
    override fun resolveToken(token: String): String? = state.identities[token]

    // --------------------------------------------------------------- permissions

    private fun allowed(extensionId: String, permission: String): Boolean =
        gate.allowed(extensionId, permission)

    fun hasExtensionPermission(extensionId: String, permission: String): Boolean =
        allowed(extensionId, permission)

    suspend fun requestExtensionPermission(extensionId: String, permission: String): Boolean {
        val manifest = state.manifests[extensionId]
            ?: throw ApiException("unknown_extension", "Extension is not loaded")
        return gate.request(extensionId, manifest, permission)
    }

    // ------------------------------------------------------ editor providers

    /** True when an extension registered a provider of [type] for this document. */
    fun hasProvider(type: String, languageId: String, uri: String): Boolean =
        providers.has(type, languageId, uri)

    /**
     * Asks every matching extension provider for [type] and merges the results.
     * The provider runs in the extension host WebView; the native side only
     * supplies the document snapshot and waits for the JSON result.
     */
    suspend fun provide(
        type: String,
        uri: String,
        languageId: String,
        text: String,
        line: Int,
        character: Int,
        extra: JSONObject = JSONObject(),
    ): List<JSONObject> = providers.provide(type, uri, languageId, text, line, character, extra)

    /** Hover text at the caret, or null when no provider/server has anything. */
    suspend fun hoverAtCaret(): String? = providers.hoverAtCaret()

    /** Definition locations at the caret: (path, line, column), 1-based. */
    suspend fun definitionAtCaret(): List<Triple<String, Int, Int>> = providers.definitionAtCaret()

    class ApiException(val code: String, override val message: String) : Exception(message)

    class JsonResult(val value: Any?)

    internal companion object {
        const val RUNTIME_ID = "__runtime__"
        const val MAX_BINARY_READ_BYTES = RuntimeFileOps.MAX_BINARY_READ_BYTES

        /** method -> permission that must be declared AND granted. */
        internal val PERMISSIONS: Map<String, String> = RuntimeApiTable.PERMISSIONS
    }
}
