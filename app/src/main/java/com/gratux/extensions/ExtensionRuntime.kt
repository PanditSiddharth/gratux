package com.gratux.extensions

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.gratux.BuildConfig
import com.gratux.ai.AiClient
import com.gratux.ai.AiMessage
import com.gratux.ai.AiProviders
import com.gratux.ai.AiSettings
import com.gratux.editor.EditorState
import com.gratux.editor.LanguageServerSpec
import com.gratux.editor.LspManager
import com.gratux.linux.TermuxEnv
import com.gratux.linux.Workspace
import com.gratux.terminal.TermuxTerminalSession
import com.gratux.ui.EditorBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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
    private val random = java.security.SecureRandom()

    /** extension id -> token (one per loaded module). */
    private val tokens = ConcurrentHashMap<String, String>()
    /** token -> extension id. The only source of identity for API calls. */
    private val identities = ConcurrentHashMap<String, String>()
    /** registered command id -> owning extension id. */
    private val commandOwners = ConcurrentHashMap<String, String>()
    private val commandWaiters = ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<Any?>>()
    private val providerWaiters = ConcurrentHashMap<Long, kotlinx.coroutines.CompletableDeferred<JsonResult>>()
    private val requestSequence = AtomicLong(1)
    private val messageSequence = AtomicLong(1)
    private val network = mutableMapOf<String, HttpURLConnection>()

    private var host: ExtensionHost? = null
    private var hostReady = false
    @Volatile private var contributionsReady = false
    private val manifests = ConcurrentHashMap<String, ExtensionManifest>()
    private val disabled = mutableSetOf<String>()
    private val watchCounter = AtomicLong(1)
    @Volatile private var selectionJson: String = "[]"
    @Volatile private var documentVersion: Int = 0
    private val logFiles = ConcurrentHashMap<String, java.io.BufferedWriter>()

    var isStarted: Boolean = false
        private set

    init {
        lsp.setExtensionPermissionChecker { extensionId ->
            allowed(extensionId, Permissions.LSP_REGISTER)
        }
    }

    // --------------------------------------------------------------- lifecycle

    @Volatile
    private var hostContainer: android.view.ViewGroup? = null

    /** 1x1 container that keeps the host WebView attached to the window. */
    fun attachHostView(parent: android.view.ViewGroup) {
        hostContainer = parent
        host?.attach(parent)
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        paths.ensure()
        val view = ExtensionHost(context, this)
        host = view
        view.start()
        hostContainer?.let { view.attach(it) }
    }

    fun stop() {
        deactivateAll()
        host?.dispose()
        host = null
        isStarted = false
        hostReady = false
        contributionsReady = false
        tokens.clear()
        identities.clear()
        commandOwners.clear()
        closeLogs()
    }

    override fun onReady() {
        hostReady = true
        ui.log("platform", "info", "Extension host ready (SDK ${ExtensionPlatform.SDK_VERSION})")
        main.post {
            try {
                loadAll()
            } finally {
                contributionsReady = true
            }
        }
    }

    /** Loads every enabled extension into the JS host. Activation follows its events. */
    private fun loadAll() {
        val host = host ?: return
        ui.views.clear()
        for (entry in store.all().sortedBy { it.id }) {
            if (!entry.enabled) {
                disabled += entry.id
                continue
            }
            val manifest = runCatching { ManifestParser.parse(paths.packageDir(entry.id)) }
                .onFailure { ui.log(entry.id, "error", "Manifest is broken: ${it.message}") }
                .getOrNull() ?: continue
            manifests[entry.id] = manifest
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
            commandOwners[command.id] = manifest.id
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
        val host = host ?: return
        for ((id, manifest) in manifests) {
            if (id in disabled) continue
            if (!store.get(id)?.enabled!!) continue
            if (manifest.hasCode && manifest.activatesOn(event)) {
                host.activate(id, event)
            }
        }
    }

    fun activateExtension(id: String) {
        val manifest = manifests[id] ?: return
        if (!manifest.hasCode) return
        host?.activate(id, "manual")
    }

    fun deactivateAll() {
        tokens.keys.forEach { id -> host?.deactivate(id) }
        manifests.keys.toList().forEach(lsp::unregisterExtensionServers)
        tokens.clear()
        identities.clear()
        commandOwners.clear()
        manifests.clear()
        disabled.clear()
    }

    /** Called by the IDE when the open document changed. */
    fun onDocumentChanged(text: String, path: String, languageId: String, dirty: Boolean) {
        if (!hostReady) return
        documentVersion++
        val payload = JSONObject()
            .put("uri", if (path.startsWith("content:") || path.startsWith("file:")) path else "file://$path")
            .put("path", path)
            .put("languageId", languageId)
            .put("text", text)
            .put("version", documentVersion)
            .put("dirty", dirty)
            .put("selections", runCatching { JSONArray(selectionJson) }.getOrDefault(JSONArray()))
        host?.emit("editor.documentChanged", payload.toString())
        activateForEvent("onLanguage:$languageId")
    }

    fun onSelectionChanged(selectionsJson: String) {
        selectionJson = selectionsJson
        if (!hostReady) return
        val payload = JSONObject().put("selections", runCatching { JSONArray(selectionsJson) }.getOrDefault(JSONArray()))
        host?.emit("editor.selectionChanged", payload.toString())
    }

    fun onActiveDocumentChanged(path: String, languageId: String) {
        if (!hostReady) return
        val payload = if (path.isBlank()) JSONObject.NULL else JSONObject()
            .put("path", path)
            .put("languageId", languageId)
        host?.emit("editor.activeChanged", payload.toString())
        activateForEvent("onLanguage:$languageId")
    }

    fun onSaved(path: String) {
        if (!hostReady) return
        host?.emit("editor.saved", JSONObject().put("path", path).toString())
    }

    fun onFilesChanged(paths: List<String>, kind: String) {
        if (!hostReady) return
        for (path in paths) {
            val payload = JSONObject().put("path", path)
            host?.emit("workspace.file$kind", payload.toString())
            host?.emit("fs.didChange", JSONObject().put("path", path).put("type", kind.lowercase()).toString())
        }
    }

    /** Runs a contributed command from the command palette or a status bar item. */
    fun runCommand(id: String, vararg args: Any?) {
        scope.launch {
            runCatching {
                if (!contributionsReady) {
                    val ready = withTimeoutOrNull(10_000) {
                        while (!contributionsReady) delay(25)
                        true
                    }
                    if (ready != true) throw ApiException("host_not_ready", "Extension host is not ready yet")
                }
                val array = JSONArray()
                args.forEach { array.put(it ?: JSONObject.NULL) }
                executeCommand("__ui__", id, array)
            }.onFailure {
                ui.toast("Command $id failed: ${it.message}")
                ui.log("platform", "error", "command $id failed: ${it.message}")
            }
        }
    }

    fun cancelProgress(id: String) {
        ui.progress.remove(id)
        host?.emit("window.progressCancelled", JSONObject().put("id", id).toString())
    }

    /** Reloads every enabled extension (after install, update, enable or disable). */
    fun reload() {
        deactivateAll()
        ui.views.clear()
        ui.extensionsRevision++
        if (hostReady) {
            contributionsReady = false
            try {
                loadAll()
            } finally {
                contributionsReady = true
            }
        }
        callbacks.notifyExtensionsChanged()
    }

    /** Commands contributed by enabled extensions, for the command palette. */
    fun paletteCommands(): List<CommandContribution> {
        val out = mutableListOf<CommandContribution>()
        for (entry in store.all()) {
            if (!entry.enabled) continue
            val manifest = manifests[entry.id] ?: continue
            out += manifest.contributes.commands
        }
        return out
    }

    fun snippetsJson(): String {
        val snippets = JSONArray()
        for (entry in store.all()) {
            if (!entry.enabled) continue
            val manifest = manifests[entry.id] ?: continue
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

    /** Called by the IDE when the user opens a contributed view. */
    fun openView(viewId: String) {
        ui.activeViewId = viewId
        val view = ui.views.firstOrNull { it.viewId == viewId }
        host?.resolveView(viewId, JSONObject().put("title", view?.title ?: viewId).put("visible", true).toString())
    }

    fun closeView(viewId: String) {
        if (ui.activeViewId == viewId) ui.activeViewId = null
        host?.setViewVisibility(viewId, false)
        // Drop the cached page with the WebView. Reusing it on the next open could load and
        // send `ready` before the extension has registered its message listener again, which
        // loses the first delivery (video/PDF/HTML stayed empty after reopening a view).
        ui.viewHtml.remove(viewId)
        ui.viewRevision++
    }

    /** Resolves a WebView resource only when its canonical path stays in the package. */
    fun resolveWebviewAsset(extensionId: String, relativePath: String): File? {
        if (!extensionId.matches(Regex("^[a-z0-9][a-z0-9.-]*$")) ||
            relativePath.isBlank() || relativePath.contains('\u0000')
        ) return null
        return runCatching {
            val root = paths.packageDir(extensionId).canonicalFile
            val file = File(root, relativePath).canonicalFile
            file.takeIf { it.path.startsWith(root.path + File.separator) && it.isFile }
        }.getOrNull()
    }

    /** Remote content in extension views is subject to the same explicit network grant as fetch(). */
    fun canLoadRemoteViewContent(extensionId: String): Boolean =
        allowed(extensionId, Permissions.NETWORK_REQUEST)

    /** Message posted by the WebView that renders a contributed view. */
    fun onViewHostMessage(viewId: String, message: Any?) {
        val json = when (message) {
            null -> "null"
            is String -> JSONObject.quote(message)
            else -> message.toString()
        }
        host?.deliverViewMessage(viewId, json)
    }

    fun onLifecycle(state: String) {
        if (!hostReady) return
        host?.emit("android.lifecycle", JSONObject().put("state", state).toString())
    }

    // ------------------------------------------------------------- host events

    override fun onSyncCall(extensionId: String, method: String, params: JSONObject): String {
        // extensionId here already went through token resolution in ExtensionHost.
        return try {
            if (extensionId == RUNTIME_ID) {
                return ExtensionHost.fail("forbidden", "runtime channel is internal")
            }
            val manifest = manifests[extensionId] ?: throw ApiException("unknown_extension", "Extension is not loaded")
            val entry = store.get(extensionId) ?: throw ApiException("unknown_extension", "Extension is not installed")
            checkPermission(manifest, entry, method)
            val result = syncDispatch(extensionId, manifest, method, params)
            ExtensionHost.ok(result?.toString() ?: "null")
        } catch (e: ApiException) {
            ExtensionHost.fail(e.code, e.message ?: "error")
        } catch (e: Throwable) {
            ui.log(extensionId, "error", "$method failed: ${e.message}")
            ExtensionHost.fail("internal", e.message ?: e.javaClass.simpleName)
        }
    }

    override fun onAsyncCall(requestId: Long, extensionId: String, method: String, params: JSONObject) {
        if (extensionId == RUNTIME_ID) {
            handleRuntimeReport(method, params)
            return
        }
        val host = host
        if (host == null) {
            host?.reply(requestId, null, "Extension host is not running")
            return
        }
        val manifest = manifests[extensionId]
        val entry = store.get(extensionId)
        if (manifest == null || entry == null) {
            host.reply(requestId, null, "Extension is not installed or not loaded")
            return
        }
        scope.launch {
            try {
                val result = if (method == "permissions.request") {
                    val permission = params.optString("permission").trim()
                    JSONObject().put("granted", requestPermission(extensionId, manifest, permission))
                } else {
                    ensurePermission(extensionId, manifest, method)
                    if (method in IO_METHODS) {
                        withContext(io) { asyncDispatch(extensionId, manifest, method, params) }
                    } else {
                        asyncDispatch(extensionId, manifest, method, params)
                    }
                }
                host.reply(requestId, result?.toString() ?: "null", null)
            } catch (e: ApiException) {
                host.reply(requestId, null, e.message ?: "error")
            } catch (e: Throwable) {
                ui.log(extensionId, "error", "$method failed: ${e.message}")
                host.reply(requestId, null, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    override fun onExtensionLog(extensionId: String, level: String, message: String) {
        main.post {
            ui.log(extensionId, level, message)
            writeLog(extensionId, level, message)
        }
    }

    override fun onCrash(message: String, stack: String?) {
        main.post {
            ui.log("platform", "error", message)
            ui.lastError = message
            if (stack != null) ui.log("platform", "error", stack)
        }
    }

    private fun handleRuntimeReport(method: String, params: JSONObject) {
        when (method) {
            "runtime.loaded" -> {
                val id = params.optString("id", "")
                ui.log(id, "info", "loaded")
            }
            "runtime.activated" -> {
                val id = params.optString("id", "")
                val error = params.optString("error", "")
                if (error.isNotBlank()) {
                    ui.log(id, "error", "activation failed: $error")
                    ui.lastError = "$id: $error"
                } else {
                    ui.log(id, "info", "activated (${params.optString("event", "manual")})")
                }
            }
            "runtime.deactivated" -> ui.log(params.optString("id", ""), "info", "deactivated")
            "runtime.loadFailed" -> {
                val id = params.optString("id", "")
                val error = params.optString("error", "")
                ui.log(id, "error", "failed to load: $error")
                ui.lastError = "$id: $error"
            }
            "runtime.commandResult" -> {
                val requestId = params.optLong("requestId", 0)
                commandWaiters.remove(requestId)?.let { waiter ->
                    if (params.optBoolean("ok", false)) waiter.complete(params.opt("result"))
                    else waiter.completeExceptionally(ApiException("command_failed", params.optString("error", "Command failed")))
                }
            }
            "runtime.providerResult" -> {
                val requestId = params.optLong("requestId", 0)
                providerWaiters.remove(requestId)?.let { waiter ->
                    if (params.optBoolean("ok", false)) waiter.complete(JsonResult(params.opt("result")))
                    else waiter.completeExceptionally(ApiException("provider_failed", params.optString("error", "Provider failed")))
                }
            }
        }
    }

    // --------------------------------------------------------------- permissions

    private fun checkPermission(manifest: ExtensionManifest, entry: InstalledExtension, method: String) {
        val permission = PERMISSIONS[method] ?: return
        if (permission !in manifest.permissions) {
            throw ApiException("permission_missing", "This extension does not declare the '$permission' permission")
        }
        if (permission !in entry.grantedPermissions) {
            throw ApiException(
                "permission_denied",
                "Permission '$permission' is not granted. Call permissions.request('$permission') before this synchronous API.",
            )
        }
    }

    private suspend fun ensurePermission(
        extensionId: String,
        manifest: ExtensionManifest,
        method: String,
    ) {
        val permission = PERMISSIONS[method] ?: return
        if (permission !in manifest.permissions) {
            throw ApiException("permission_missing", "This extension does not declare the '$permission' permission")
        }
        val entry = store.get(extensionId)
            ?: throw ApiException("unknown_extension", "Extension is not installed")
        if (permission in entry.grantedPermissions) return
        if (!requestPermission(extensionId, manifest, permission)) {
            throw ApiException("permission_denied", "Permission '$permission' was not granted")
        }
    }

    private suspend fun requestPermission(
        extensionId: String,
        manifest: ExtensionManifest,
        permission: String,
    ): Boolean {
        if (permission !in manifest.permissions) {
            throw ApiException("permission_missing", "This extension does not declare the '$permission' permission")
        }
        val entry = store.get(extensionId)
            ?: throw ApiException("unknown_extension", "Extension is not installed")
        if (permission in entry.grantedPermissions) return true

        val spec = Permissions.byId[permission]
        val granted = ui.requestPermission(
            ExtensionPermissionRequest(
                id = messageSequence.getAndIncrement(),
                extensionId = extensionId,
                extensionName = manifest.name,
                permission = permission,
                label = spec?.label ?: permission,
                description = spec?.description.orEmpty(),
            ),
        )
        if (!granted) return false
        val updated = store.grant(extensionId, listOf(permission))
            ?: throw ApiException("unknown_extension", "Extension was removed while permission was being requested")
        host?.emit(
            "permissions.didChange",
            JSONObject().put("permission", permission).put("granted", true).toString(),
        )
        return permission in updated.grantedPermissions
    }

    private fun allowed(extensionId: String, permission: String): Boolean {
        val manifest = manifests[extensionId] ?: return false
        val entry = store.get(extensionId) ?: return false
        return permission in manifest.permissions && permission in entry.grantedPermissions
    }

    fun hasExtensionPermission(extensionId: String, permission: String): Boolean =
        allowed(extensionId, permission)

    suspend fun requestExtensionPermission(extensionId: String, permission: String): Boolean {
        val manifest = manifests[extensionId]
            ?: throw ApiException("unknown_extension", "Extension is not loaded")
        return requestPermission(extensionId, manifest, permission)
    }

    // ---------------------------------------------------------------- dispatcher

    private fun syncDispatch(extensionId: String, manifest: ExtensionManifest, method: String, p: JSONObject): Any? {
        return when (method) {
            "env.info" -> envInfo()
            "permissions.list" -> permissionsInfo(extensionId, manifest)
            "editor.getState" -> editorState()
            "fs.readFileSync" -> workspace.read(File(pathOf(p, extensionId, write = false)))
            "fs.writeFileSync" -> {
                ensureInsideWorkspace(pathOf(p, extensionId, write = true), extensionId)
                workspace.write(File(pathOf(p, extensionId, write = true)), p.optString("content", ""))
                true
            }
            "fs.exists" -> File(p.optString("path", "")).exists()
            "fs.stat" -> statOf(File(pathOf(p, extensionId, write = false)))
            "workspace.info" -> workspaceInfo()
            "config.get" -> configGet(extensionId, p)
            "storage.get" -> {
                val raw = storage.get(extensionId, p.optString("key"))
                JSONObject().put("found", raw != null).put("value", raw?.let { parseJson(it) } ?: JSONObject.NULL)
            }
            "storage.keys" -> JSONArray(storage.keys(extensionId))
            "android.deviceInfo" -> deviceInfo()
            "terminal.create" -> createTerminal(extensionId, p)
            "terminal.active" -> JSONObject().put("id", terminalIdOf(callbacks.activeTerminalOrNull()))
            else -> throw ApiException("unknown_method", "Unknown synchronous API '$method'")
        }
    }

    private suspend fun asyncDispatch(
        extensionId: String,
        manifest: ExtensionManifest,
        method: String,
        p: JSONObject,
    ): Any? {
        return when (method) {
            // ---------------------------------------------------------- commands
            "commands.register" -> {
                val id = p.optString("id")
                if (id.isBlank()) throw ApiException("invalid", "Command id is required")
                commandOwners[id] = extensionId
                JSONObject().put("ok", true)
            }
            "commands.unregister" -> {
                val id = p.optString("id")
                commandOwners.remove(id, extensionId)
                JSONObject().put("ok", true)
            }
            "commands.execute" -> executeCommand(extensionId, p.optString("id"), p.optJSONArray("args"))
            "commands.list" -> JSONArray(commandOwners.keys.sorted())

            // ------------------------------------------------------------ window
            "window.showMessage" -> showMessage(extensionId, p)
            "window.showQuickPick" -> showQuickPick(extensionId, p)
            "window.showInputBox" -> showInputBox(extensionId, p)
            "window.showDialog" -> showMessage(
                extensionId,
                JSONObject(p.toString()).put("severity", "info").put("modal", true).put("detail", ""),
            )
            "window.progressStart" -> progressStart(extensionId, p)
            "window.progressReport" -> {
                val id = p.optString("id")
                ui.progress[id]?.let {
                    it.message = p.optString("message", it.message)
                    it.increment = p.optInt("increment", it.increment)
                }
                JSONObject().put("ok", true)
            }
            "window.progressEnd" -> {
                ui.progress.remove(p.optString("id"))
                JSONObject().put("ok", true)
            }
            "window.setStatusBarItem" -> setStatusBarItem(extensionId, p)
            "window.disposeStatusBarItem" -> {
                ui.statusItems.remove("$extensionId/${p.optString("id")}")
                JSONObject().put("ok", true)
            }
            "window.createOutputChannel" -> {
                val id = "$extensionId/${p.optString("id")}"
                ui.outputChannels.putIfAbsent(id, ExtensionOutputChannel(id, extensionId, p.optString("name", "Output")))
                ui.outputRevision++
                JSONObject().put("id", id)
            }
            "window.appendOutput" -> {
                val id = "$extensionId/${p.optString("id")}"
                val channel = ui.outputChannels.getOrPut(id) {
                    ExtensionOutputChannel(id, extensionId, p.optString("name", "Output"))
                }
                channel.lines.append(p.optString("text", ""))
                if (channel.lines.length > 200_000) channel.lines.delete(0, channel.lines.length - 200_000)
                ui.outputRevision++
                JSONObject().put("ok", true)
            }
            "window.clearOutput" -> {
                ui.outputChannels["$extensionId/${p.optString("id")}"]?.lines?.clear()
                ui.outputRevision++
                JSONObject().put("ok", true)
            }
            "window.showOutput" -> {
                ui.activeOutputId = "$extensionId/${p.optString("id")}"
                JSONObject().put("ok", true)
            }
            "window.hideOutput" -> {
                if (ui.activeOutputId == "$extensionId/${p.optString("id")}") ui.activeOutputId = null
                JSONObject().put("ok", true)
            }
            "window.registerWebviewViewProvider" -> {
                val viewId = p.optString("viewId")
                if (ui.views.none { it.viewId == viewId }) {
                    ui.views.add(
                        ExtensionViewInstance(
                            viewId,
                            extensionId,
                            manifest.contributes.views.firstOrNull { it.id == viewId }?.title ?: viewId,
                            manifest.contributes.views.firstOrNull { it.id == viewId }?.location ?: "sidebar",
                            "",
                        ),
                    )
                }
                JSONObject().put("ok", true)
            }
            "window.unregisterWebviewViewProvider" -> JSONObject().put("ok", true)
            "window.webviewHtml" -> {
                val viewId = p.optString("viewId")
                ui.viewHtml[viewId] = p.optString("html", "")
                ui.viewRevision++
                JSONObject().put("ok", true)
            }
            "window.webviewPostMessage" -> {
                JSONObject().put("delivered", ui.postToView(p.optString("viewId"), p.opt("message")))
            }
            "window.showView" -> {
                ui.activeViewId = p.optString("viewId")
                JSONObject().put("ok", true)
            }

            // --------------------------------------------------------- workspace
            "workspace.openFile" -> {
                callbacks.openFile(p.optString("path"), p.optInt("line", 0), p.optInt("column", 0))
                JSONObject().put("ok", true)
            }
            "workspace.saveAll" -> JSONObject().put("saved", callbacks.saveActive())
            "workspace.findFiles" -> findFiles(extensionId, p)
            "workspace.watch" -> JSONObject().put("id", "w${watchCounter.getAndIncrement()}")
            "workspace.unwatch" -> JSONObject().put("ok", true)

            // ---------------------------------------------------------------- fs
            "fs.readFile" -> workspace.read(File(pathOf(p, extensionId, write = false)))
            "fs.readFileBytes" -> {
                val file = File(pathOf(p, extensionId, write = false))
                if (!file.isFile) throw ApiException("io", "Path is not a file")
                file.inputStream().use(::readBase64)
            }
            "fs.stat" -> statOf(File(pathOf(p, extensionId, write = false)))
            "fs.writeFile" -> {
                val file = File(pathOf(p, extensionId, write = true))
                ensureInsideWorkspace(file.path, extensionId)
                workspace.write(file, p.optString("content", ""))
                JSONObject().put("ok", true)
            }
            "fs.readDirectory" -> readDirectory(File(pathOf(p, extensionId, write = false)))
            "fs.createDirectory" -> {
                val file = File(pathOf(p, extensionId, write = true))
                ensureInsideWorkspace(file.path, extensionId)
                if (!file.exists() && !file.mkdirs()) throw ApiException("io", "Could not create ${file.path}")
                JSONObject().put("ok", true)
            }
            "fs.delete" -> {
                val file = File(pathOf(p, extensionId, write = true))
                ensureInsideWorkspace(file.path, extensionId)
                if (!file.deleteRecursively()) throw ApiException("io", "Could not delete ${file.path}")
                JSONObject().put("ok", true)
            }
            "fs.rename" -> {
                val from = File(pathOf(p, "from", extensionId, write = true))
                val to = File(pathOf(p, "to", extensionId, write = true))
                ensureInsideWorkspace(to.path, extensionId)
                if (!from.renameTo(to)) throw ApiException("io", "Could not rename to ${to.path}")
                JSONObject().put("ok", true)
            }
            "fs.copy" -> {
                val from = File(pathOf(p, "from", extensionId, write = true))
                val to = File(pathOf(p, "to", extensionId, write = true))
                ensureInsideWorkspace(to.path, extensionId)
                if (from.isDirectory) copyTree(from, to) else {
                    to.parentFile?.mkdirs()
                    from.copyTo(to, overwrite = true)
                }
                JSONObject().put("ok", true)
            }

            // ------------------------------------------------------------ editor
            "editor.insertText" -> editorEval(
                "GxEditor.insertText(${JSONObject.quote(p.optString("text"))})",
            ) { JSONObject().put("ok", it == "true") }
            "editor.replaceSelection" -> editorEval(
                "GxEditor.replaceSelection(${JSONObject.quote(p.optString("text"))})",
            ) { JSONObject().put("ok", it == "true") }
            "editor.replaceRange" -> {
                val start = offsetOf(p.optJSONObject("start") ?: JSONObject())
                val end = offsetOf(p.optJSONObject("end") ?: JSONObject())
                editorEval("GxEditor.replaceRange($start, $end, ${JSONObject.quote(p.optString("text"))})") {
                    JSONObject().put("ok", it == "true")
                }
            }
            "editor.applyEdits" -> {
                val edits = p.optJSONArray("edits") ?: JSONArray()
                var ok = true
                for (i in edits.length() - 1 downTo 0) {
                    val edit = edits.optJSONObject(i) ?: continue
                    val range = edit.optJSONObject("range") ?: continue
                    val start = offsetOf(range.optJSONObject("start") ?: JSONObject())
                    val end = offsetOf(range.optJSONObject("end") ?: JSONObject())
                    val result = withContext(io) {
                        evaluate("GxEditor.replaceRange($start, $end, ${JSONObject.quote(edit.optString("newText"))})")
                    }
                    if (result != "true") ok = false
                }
                JSONObject().put("ok", ok)
            }
            "editor.setSelection" -> {
                val anchor = offsetOf(p.optJSONObject("anchor") ?: JSONObject())
                val head = offsetOf(p.optJSONObject("head") ?: JSONObject())
                editorEval("GxEditor.setSelection($anchor, $head)") { JSONObject().put("ok", it == "true") }
            }
            "editor.revealLine" -> editorEval(
                "GxEditor.revealLine(${p.optInt("line", 1)}, ${p.optInt("column", 1)})",
            ) { JSONObject().put("ok", it == "true") }
            "editor.save" -> JSONObject().put("saved", callbacks.saveActive())
            "editor.find" -> {
                val query = p.optString("query")
                val opts = JSONObject()
                    .put("caseSensitive", p.optBoolean("caseSensitive", false))
                    .put("limit", p.optInt("limit", 500))
                val raw = withContext(io) {
                    evaluate(
                        "JSON.stringify(GxEditor.find(${JSONObject.quote(query)}, ${JSONObject.quote(opts.toString())}))",
                    )
                }
                runCatching { JSONArray(unquote(raw)) }.getOrDefault(JSONArray())
            }
            "editor.replaceAll" -> {
                val raw = withContext(io) {
                    evaluate(
                        "GxEditor.replaceAll(${JSONObject.quote(p.optString("query"))}, " +
                            "${JSONObject.quote(p.optString("replacement"))}, " +
                            "${JSONObject.quote(JSONObject().put("caseSensitive", p.optBoolean("caseSensitive", false)).toString())})",
                    )
                }
                JSONObject().put("count", raw.toIntOrNull() ?: 0)
            }
            "editor.setDecorations" -> {
                val list = p.optJSONArray("decorations") ?: JSONArray()
                editorEval(
                    "GxEditor.setDecorations(${JSONObject.quote(extensionId)}, ${JSONObject.quote(list.toString())})",
                ) { JSONObject().put("ok", it == "true") }
            }
            "editor.clearDecorations" -> editorEval("GxEditor.clearDecorations(${JSONObject.quote(extensionId)})") {
                JSONObject().put("ok", it == "true")
            }

            // --------------------------------------------------------- languages
            "languages.registerProvider" -> {
                JSONObject().put("ok", true)
            }
            "languages.unregisterProvider" -> JSONObject().put("ok", true)
            "languages.registerLanguage" -> {
                lsp.registerLanguageAlias(p.optString("id"), p.optJSONArray("extensions"))
                JSONObject().put("ok", true)
            }
            "languages.unregisterLanguage" -> JSONObject().put("ok", true)
            "languages.list" -> lsp.languageList()
            "languages.setDiagnostics" -> {
                setDiagnostics(extensionId, p.optString("uri"), p.optJSONArray("diagnostics") ?: JSONArray())
                JSONObject().put("ok", true)
            }
            "languages.getDiagnostics" -> getDiagnostics(p.optString("uri", ""))

            // --------------------------------------------------------------- lsp
            "lsp.registerServer" -> {
                val spec = LanguageServerSpec(
                    id = p.optString("id"),
                    label = p.optString("label", p.optString("id")),
                    languages = p.optJSONArray("languages")?.toStringList()?.toSet() ?: emptySet(),
                    languageId = p.optString("languageId", ""),
                    executable = p.optString("command", ""),
                    args = p.optJSONArray("args")?.toStringList() ?: listOf("--stdio"),
                    installCommand = p.optString("installCommand", ""),
                    description = "Provided by ${manifest.name}",
                )
                if (spec.id.isBlank() || spec.executable.isBlank()) {
                    throw ApiException("invalid", "registerServer needs id and command")
                }
                lsp.registerExtensionServer(spec, extensionId)
                JSONObject().put("ok", true)
            }
            "lsp.unregisterServer" -> {
                lsp.unregisterExtensionServer(p.optString("id"))
                JSONObject().put("ok", true)
            }
            "lsp.start" -> JSONObject().put("ok", lsp.startServerById(p.optString("id")))
            "lsp.stop" -> JSONObject().put("ok", lsp.stopServerById(p.optString("id")))
            "lsp.status" -> lspStatus()

            // ---------------------------------------------------------- terminal
            "terminal.sendText" -> {
                val session = terminalById(p.optString("id")) ?: throw ApiException("no_terminal", "Unknown terminal")
                session.write(p.optString("text") + if (p.optBoolean("addNewline", true)) "\r" else "")
                JSONObject().put("ok", true)
            }
            "terminal.execute" -> {
                val session = terminalById(p.optString("id")) ?: throw ApiException("no_terminal", "Unknown terminal")
                session.execute(p.optString("command"))
                JSONObject().put("ok", true)
            }
            "terminal.read" -> {
                val session = terminalById(p.optString("id")) ?: throw ApiException("no_terminal", "Unknown terminal")
                session.output.value
            }
            "terminal.resize" -> {
                val session = terminalById(p.optString("id")) ?: throw ApiException("no_terminal", "Unknown terminal")
                session.resize(p.optInt("cols", 80), p.optInt("rows", 24))
                JSONObject().put("ok", true)
            }
            "terminal.show" -> {
                val session = terminalById(p.optString("id")) ?: throw ApiException("no_terminal", "Unknown terminal")
                callbacks.showTerminal(session)
                JSONObject().put("ok", true)
            }
            "terminal.close" -> {
                val session = terminalById(p.optString("id"))
                if (session != null) callbacks.closeTerminal(session)
                JSONObject().put("ok", true)
            }
            "terminal.list" -> terminalList()
            "terminal.getProfiles" -> JSONArray().put(
                JSONObject()
                    .put("shellPath", env.bash.absolutePath)
                    .put("name", "bash")
                    .put("environment", JSONObject())
                    .put("cwd", workspace.root.absolutePath),
            )

            // ----------------------------------------------------------- network
            "network.fetch" -> networkFetch(extensionId, p)
            "network.cancelAll" -> {
                synchronized(network) {
                    network.values.forEach { runCatching { it.disconnect() } }
                    network.clear()
                }
                JSONObject().put("ok", true)
            }
            "network.authorizeWebSocket" -> JSONObject().put("ok", true)

            // ----------------------------------------------------------- storage
            "storage.set" -> {
                storage.set(extensionId, p.optString("key"), p.opt("value")?.let { it.toString() })
                JSONObject().put("ok", true)
            }
            "storage.delete" -> {
                storage.set(extensionId, p.optString("key"), null)
                JSONObject().put("ok", true)
            }
            "storage.clear" -> {
                storage.clear(extensionId)
                JSONObject().put("ok", true)
            }
            "storage.secretGet" -> JSONObject().put(
                "value",
                Secrets.get(context, extensionId, p.optString("key")).let { it ?: JSONObject.NULL },
            )
            "storage.secretSet" -> {
                Secrets.set(context, extensionId, p.optString("key"), p.optString("value"))
                JSONObject().put("ok", true)
            }
            "storage.secretDelete" -> {
                Secrets.delete(context, extensionId, p.optString("key"))
                JSONObject().put("ok", true)
            }

            // ------------------------------------------------------------ config
            "config.update" -> {
                val key = p.optString("key")
                val target = p.optString("target", "workspace")
                val values = mapOf(key.substringAfterLast('.') to normalizeJson(p.opt("value")))
                if (target == "global") storage.writeGlobalSettings(extensionId, values)
                else storage.writeWorkspaceSettings(workspace.root, extensionId, values)
                host?.emit(
                    "config.didChange",
                    JSONObject().put("key", key).put("value", p.opt("value")).put("scope", target).toString(),
                )
                JSONObject().put("ok", true)
            }

            // ----------------------------------------------------------- android
            "android.showNotification" -> {
                showAndroidNotification(extensionId, p)
                JSONObject().put("ok", true)
            }
            "android.copyToClipboard" -> {
                clipboard().setPrimaryClip(ClipData.newPlainText("Gratux", p.optString("text")))
                JSONObject().put("ok", true)
            }
            "android.readClipboard" -> clipboard().primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
            "android.share" -> {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    p.optString("text").takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_TEXT, it) }
                    p.optString("subject").takeIf { it.isNotBlank() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
                }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(Intent.createChooser(intent, p.optString("subject", "Share")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                JSONObject().put("ok", true)
            }
            "android.openUrl" -> {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(p.optString("url")))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                JSONObject().put("ok", true)
            }
            "android.pickDocument" -> ui.requestDocumentPick(
                extensionId,
                p.optString("mimeType", "*/*"),
                p.optBoolean("multiple", false),
            )
            "android.readDocument" -> {
                val uri = Uri.parse(p.optString("uri"))
                context.contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                } ?: throw ApiException("io", "Could not open document")
            }
            "android.readDocumentBytes" -> {
                val uri = Uri.parse(p.optString("uri"))
                context.contentResolver.openInputStream(uri)?.use(::readBase64)
                    ?: throw ApiException("io", "Could not open document")
            }
            "android.writeDocument" -> {
                val uri = Uri.parse(p.optString("uri"))
                context.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(p.optString("content").toByteArray(Charsets.UTF_8))
                } ?: throw ApiException("io", "Could not write document")
                JSONObject().put("ok", true)
            }

            // ---------------------------------------------------------------- ai
            "ai.providers" -> aiProviders()
            "ai.request" -> aiRequest(p)
            "ai.stream" -> aiStream(extensionId, p)
            "ai.cancel" -> {
                AiStreams.cancel(p.optString("requestId"))
                JSONObject().put("ok", true)
            }
            "ai.models" -> aiModels(p.optString("provider", ""))

            else -> throw ApiException("unknown_method", "Unknown API '$method'")
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun newToken(extensionId: String): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        tokens[extensionId] = token
        identities[token] = extensionId
        return token
    }

    /** Called by [ExtensionHost] before dispatch; returns the real extension id. */
    override fun resolveToken(token: String): String? = identities[token]

    private fun editorState(): JSONObject {
        val path = editorPath()
        return JSONObject()
            .put("uri", editor.documentUri)
            .put("path", path)
            .put("languageId", languageOf(editor.file))
            .put("text", editor.text)
            .put("version", documentVersion)
            .put("dirty", editor.dirty)
            .put("lineCount", editor.lineCount)
            .put("selections", runCatching { JSONArray(selectionJson) }.getOrDefault(JSONArray()))
    }

    private fun editorPath(): String = editor.file?.absolutePath ?: ""

    private fun workspaceInfo(): JSONObject {
        val root = workspace.root
        return JSONObject()
            .put("root", root.absolutePath)
            .put("name", root.name)
            .put(
                "folders",
                JSONArray().put(
                    JSONObject().put("path", root.absolutePath).put("name", root.name),
                ),
            )
    }

    private fun envInfo(): JSONObject = JSONObject()
        .put("appVersion", BuildConfig.VERSION_NAME)
        .put("sdkVersion", ExtensionPlatform.SDK_VERSION)
        .put("platform", ExtensionPlatform.PLATFORM)
        .put("arch", env.arch)
        .put("prefix", env.prefix.absolutePath)
        .put("home", env.home.absolutePath)
        .put("workspace", workspace.root.absolutePath)
        .put("isTermuxInstalled", env.isInstalled)

    private fun permissionsInfo(extensionId: String, manifest: ExtensionManifest): JSONObject {
        val entry = store.get(extensionId)
        return JSONObject()
            .put("declared", JSONArray(manifest.permissions))
            .put("granted", JSONArray(entry?.grantedPermissions?.toList() ?: emptyList<String>()))
    }

    private fun configGet(extensionId: String, p: JSONObject): JSONObject {
        val key = p.optString("key")
        val section = key.substringBefore('.', "")
        val leaf = key.substringAfterLast('.')
        val workspaceValues = storage.workspaceSettings(workspace.root, extensionId)
        val globalValues = storage.globalSettings(extensionId)
        val value = when {
            workspaceValues.has(leaf) -> normalizeJson(workspaceValues.opt(leaf))
            globalValues.has(leaf) -> normalizeJson(globalValues.opt(leaf))
            else -> null
        }
        @Suppress("UNUSED_VARIABLE") val unused = section
        return JSONObject().put("found", value != null).put("value", value ?: JSONObject.NULL)
    }

    private fun deviceInfo(): JSONObject = JSONObject()
        .put("manufacturer", Build.MANUFACTURER)
        .put("model", Build.MODEL)
        .put("androidVersion", Build.VERSION.RELEASE)
        .put("sdk", Build.VERSION.SDK_INT)
        .put("abi", env.arch)
        .put("appVersion", BuildConfig.VERSION_NAME)
        .put("packageName", context.packageName)

    private fun findFiles(extensionId: String, p: JSONObject): JSONArray {
        val include = p.optString("include", "**/*")
        val exclude = p.optString("exclude", "")
        val max = p.optInt("maxResults", 200).coerceIn(1, 2000)
        val root = workspace.root
        val includeRegex = globToRegex(include)
        val excludeRegex = if (exclude.isBlank()) null else globToRegex(exclude)
        val out = JSONArray()
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty() && out.length() < max) {
            val dir = stack.removeFirst()
            val children = dir.listFiles() ?: continue
            for (file in children) {
                if (file.name == ".git" || file.name == "node_modules" || file.name == ".gratux") continue
                val relative = file.absolutePath.removePrefix(root.absolutePath).removePrefix("/")
                if (file.isDirectory) {
                    stack.add(file)
                    continue
                }
                if (!includeRegex.matches(relative)) continue
                if (excludeRegex?.matches(relative) == true) continue
                out.put(
                    JSONObject()
                        .put("path", file.absolutePath)
                        .put("size", file.length())
                        .put("modified", file.lastModified())
                        .put("isDirectory", false),
                )
                if (out.length() >= max) break
            }
        }
        return out
    }

    private fun readDirectory(file: File): JSONArray {
        val out = JSONArray()
        file.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))?.forEach { child ->
            out.put(
                JSONObject()
                    .put("name", child.name)
                    .put("path", child.absolutePath)
                    .put("type", if (child.isDirectory) "directory" else "file"),
            )
        }
        return out
    }

    private fun statOf(file: File): JSONObject = JSONObject()
        .put("type", if (file.isDirectory) "directory" else if (file.isFile) "file" else "unknown")
        .put("size", if (file.isFile) file.length() else 0)
        .put("modified", file.lastModified())
        .put("path", file.absolutePath)

    private fun pathOf(p: JSONObject, extensionId: String, write: Boolean): String =
        pathOf(p, "path", extensionId, write)

    private fun pathOf(p: JSONObject, key: String, extensionId: String, write: Boolean): String {
        val raw = p.optString(key)
        if (raw.isBlank()) throw ApiException("invalid", "A path is required")
        val file = File(raw).canonicalFile
        val root = workspace.root.canonicalFile
        if (write) ensureInsideWorkspace(file.path, extensionId)
        if (!allowed(extensionId, Permissions.FILESYSTEM_UNRESTRICTED) &&
            file.path != root.path && !file.path.startsWith(root.path + File.separator)
        ) {
            throw ApiException(
                "permission_denied",
                "Path is outside the workspace; declare and grant ${Permissions.FILESYSTEM_UNRESTRICTED}",
            )
        }
        return file.path
    }

    private fun ensureInsideWorkspace(path: String, extensionId: String) {
        if (allowed(extensionId, Permissions.FILESYSTEM_UNRESTRICTED)) return
        val root = workspace.root.canonicalPath
        val target = File(path).canonicalPath
        if (!target.startsWith(root + File.separator) && target != root) {
            throw ApiException("permission_denied", "Writing outside the workspace needs filesystem.unrestricted")
        }
    }

    private fun readBase64(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_BINARY_READ_BYTES) {
                throw ApiException("too_large", "Binary document exceeds the 16 MB SDK read limit")
            }
            output.write(buffer, 0, read)
        }
        return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
    }

    private fun offsetOf(position: JSONObject): Int {
        val line = position.optInt("line", 0)
        val character = position.optInt("character", 0)
        val text = editor.text
        var offset = 0
        var current = 0
        while (current < line) {
            val next = text.indexOf('\n', offset)
            if (next < 0) return text.length
            offset = next + 1
            current++
        }
        val end = text.indexOf('\n', offset).let { if (it < 0) text.length else it }
        return (offset + character).coerceIn(offset, end)
    }

    private fun evaluate(js: String): String {
        val deferred = kotlinx.coroutines.CompletableDeferred<String>()
        EditorBridge.evalWithResult("(function(){try{return String($js);}catch(e){return 'error:'+e.message;}})()") {
            if (!deferred.isCompleted) deferred.complete(it)
        }
        // evaluateJavascript is asynchronous; give it a short window but never block the UI.
        return runBlockingWithTimeout(deferred, 3000)
    }

    private suspend fun editorEval(js: String, wrap: (String) -> JSONObject): JSONObject {
        val value = withContext(io) { evaluate(js) }
        return wrap(value)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun runBlockingWithTimeout(
        deferred: kotlinx.coroutines.CompletableDeferred<String>,
        timeoutMs: Long,
    ): String {
        val start = System.currentTimeMillis()
        while (!deferred.isCompleted && System.currentTimeMillis() - start < timeoutMs) {
            Thread.sleep(10)
        }
        return if (deferred.isCompleted) deferred.getCompleted() else "false"
    }

    private suspend fun executeCommand(extensionId: String, id: String, args: JSONArray?): Any? {
        if (id.isBlank()) throw ApiException("invalid", "Command id is required")
        val owner = commandOwners[id]
        if (owner == null) {
            val builtin = runCatching { callbacks.runBuiltinCommand(id, args?.let { array -> (0 until array.length()).map { array.opt(it) } } ?: emptyList()) }
            if (builtin.isSuccess) return builtin.getOrNull() ?: JSONObject().put("ok", true)
            throw ApiException("no_command", "Unknown command '$id'")
        }
        activateExtension(owner)
        val requestId = requestSequence.getAndIncrement()
        val waiter = kotlinx.coroutines.CompletableDeferred<Any?>()
        commandWaiters[requestId] = waiter
        host?.dispatchCommand(owner, id, (args ?: JSONArray()).toString(), requestId)
        return withContext(kotlinx.coroutines.Dispatchers.Default) {
            try {
                kotlinx.coroutines.withTimeout(15_000) { waiter.await() }
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                commandWaiters.remove(requestId, waiter)
                throw ApiException("command_timeout", "Command '$id' did not answer")
            }
        }
    }

    private suspend fun showMessage(extensionId: String, p: JSONObject): JSONObject {
        val message = ExtensionMessage(
            id = messageSequence.getAndIncrement(),
            extensionId = extensionId,
            severity = p.optString("severity", "info"),
            message = p.optString("message"),
            detail = p.optString("detail"),
            items = p.optJSONArray("items")?.toStringList() ?: emptyList(),
            modal = p.optBoolean("modal", false),
        )
        ui.messages.add(message)
        ui.toast(message.message)
        val index = withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeoutOrNull(120_000) { message.answer.await() } ?: -1
        }
        return JSONObject().put("index", index)
    }

    private suspend fun showQuickPick(extensionId: String, p: JSONObject): JSONObject {
        val items = mutableListOf<ExtensionQuickPickItem>()
        p.optJSONArray("items")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                items += ExtensionQuickPickItem(
                    item.optString("label"),
                    item.optString("description"),
                    item.optString("detail"),
                    item.optBoolean("picked", false),
                )
            }
        }
        val quickPick = ExtensionQuickPick(
            id = messageSequence.getAndIncrement(),
            extensionId = extensionId,
            title = p.optString("title"),
            placeholder = p.optString("placeholder"),
            canPickMany = p.optBoolean("canPickMany", false),
            items = items,
        )
        ui.quickPicks.add(quickPick)
        val indices = withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeoutOrNull(120_000) { quickPick.answer.await() } ?: emptyList()
        }
        val result = JSONObject()
        if (quickPick.canPickMany) result.put("indices", JSONArray(indices))
        result.put("index", indices.firstOrNull() ?: -1)
        return result
    }

    private suspend fun showInputBox(extensionId: String, p: JSONObject): JSONObject {
        val box = ExtensionInputBox(
            id = messageSequence.getAndIncrement(),
            extensionId = extensionId,
            title = p.optString("title"),
            prompt = p.optString("prompt"),
            placeholder = p.optString("placeholder"),
            value = p.optString("value"),
            password = p.optBoolean("password", false),
        )
        ui.inputBoxes.add(box)
        val value = withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeoutOrNull(180_000) { box.answer.await() }
        }
        return JSONObject().put("value", value ?: JSONObject.NULL)
    }

    private fun progressStart(extensionId: String, p: JSONObject): JSONObject {
        val id = "p${messageSequence.getAndIncrement()}"
        ui.progress[id] = ExtensionProgress(
            id = id,
            extensionId = extensionId,
            title = p.optString("title", "Working"),
            cancellable = p.optBoolean("cancellable", false),
        )
        return JSONObject().put("id", id)
    }

    private fun setStatusBarItem(extensionId: String, p: JSONObject): JSONObject {
        val id = p.optString("id")
        val key = "$extensionId/$id"
        ui.statusItems[key] = ExtensionStatusItem(
            key = key,
            extensionId = extensionId,
            id = id,
            text = p.optString("text"),
            tooltip = p.optString("tooltip"),
            command = p.optString("command"),
            alignment = p.optInt("alignment", 0),
            priority = p.optInt("priority", 0),
            visible = p.optBoolean("visible", true),
        )
        return JSONObject().put("ok", true)
    }

    private fun setDiagnostics(owner: String, uri: String, diagnostics: JSONArray) {
        val list = mutableListOf<ExtensionProblem>()
        for (i in 0 until diagnostics.length()) {
            val d = diagnostics.optJSONObject(i) ?: continue
            val range = d.optJSONObject("range")
            val start = range?.optJSONObject("start")
            list += ExtensionProblem(
                uri = uri,
                severity = d.optInt("severity", 1),
                message = d.optString("message"),
                line = (start?.optInt("line", 0) ?: 0) + 1,
                column = (start?.optInt("character", 0) ?: 0) + 1,
                source = owner,
            )
        }
        val existing = ui.problems[uri]?.filterNot { it.source == owner } ?: emptyList()
        val merged = existing + list
        if (merged.isEmpty()) ui.problems.remove(uri) else ui.problems[uri] = merged
        // Paint the current file's problems in the editor.
        if (uri == editor.documentUri) {
            val decorations = JSONArray()
            merged.take(200).forEach { problem ->
                decorations.put(
                    JSONObject()
                        .put("line", problem.line)
                        .put("style", when (problem.severity) {
                            0 -> "error"
                            1 -> "warning"
                            else -> "info"
                        })
                        .put("message", problem.message),
                )
            }
            EditorBridge.eval(
                "GxEditor.setDecorations('diagnostics-${JSONObject.quote(owner)}', " +
                    "${JSONObject.quote(decorations.toString())})",
            )
        }
        host?.emit("languages.diagnosticsChanged", JSONObject().put("uri", uri).put("diagnostics", diagnostics).toString())
    }

    private fun getDiagnostics(uri: String): JSONArray {
        val out = JSONArray()
        ui.problems.forEach { (key, list) ->
            if (uri.isNotBlank() && key != uri) return@forEach
            out.put(
                JSONObject()
                    .put("uri", key)
                    .put("diagnostics", JSONArray(list.map {
                        JSONObject()
                            .put("message", it.message)
                            .put("severity", it.severity)
                            .put("source", it.source)
                            .put(
                                "range",
                                JSONObject()
                                    .put("start", JSONObject().put("line", it.line - 1).put("character", it.column - 1))
                                    .put("end", JSONObject().put("line", it.line - 1).put("character", it.column - 1)),
                            )
                    })),
            )
        }
        return out
    }

    private fun lspStatus(): JSONArray {
        val out = JSONArray()
        lsp.statuses().forEach { status ->
            out.put(
                JSONObject()
                    .put("id", status.spec.id)
                    .put("label", status.spec.label)
                    .put("installed", status.installed)
                    .put("running", status.running),
            )
        }
        return out
    }

    // --------------------------------------------------------------- terminals

    private val terminalIds = ConcurrentHashMap<String, TermuxTerminalSession>()
    private val reverseTerminalIds = ConcurrentHashMap<TermuxTerminalSession, String>()
    private val terminalSequence = AtomicLong(1)

    private fun terminalIdOf(session: TermuxTerminalSession?): String {
        if (session == null) return ""
        return reverseTerminalIds.getOrPut(session) {
            val id = "t${terminalSequence.getAndIncrement()}"
            terminalIds[id] = session
            id
        }
    }

    private fun terminalById(id: String): TermuxTerminalSession? {
        terminalIds[id]?.let { return it }
        val session = callbacks.terminalForId(id)
        if (session != null) terminalIds[id] = session
        return session
    }

    private fun createTerminal(extensionId: String, p: JSONObject): JSONObject {
        val session = callbacks.createTerminal(
            p.optString("cwd").ifBlank { workspace.root.absolutePath },
            p.optString("name"),
            p.optBoolean("showInPanel", true),
        )
        val id = terminalIdOf(session)
        return JSONObject()
            .put("id", id)
            .put("name", p.optString("name", "bash"))
            .put("cwd", session.currentDirectory())
            .put("pid", session.pid())
            .put("shellPath", env.bash.absolutePath)
    }

    private fun terminalList(): JSONArray {
        val out = JSONArray()
        callbacks.terminalSessions().forEach { session ->
            out.put(
                JSONObject()
                    .put("id", terminalIdOf(session))
                    .put("name", "bash")
                    .put("cwd", session.currentDirectory())
                    .put("pid", session.pid()),
            )
        }
        return out
    }

    // ----------------------------------------------------------------- network

    private suspend fun networkFetch(extensionId: String, p: JSONObject): JSONObject {
        val url = p.optString("url")
        if (url.isBlank()) throw ApiException("invalid", "url is required")
        val response = withContext(io) {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = p.optString("method", "GET").uppercase()
                connectTimeout = 15_000
                readTimeout = p.optInt("timeoutMs", 30_000).coerceIn(1000, 120_000)
                p.optJSONObject("headers")?.let { headers ->
                    for (key in headers.keys()) setRequestProperty(key, headers.optString(key))
                }
                val body = p.optString("body", "")
                if (body.isNotEmpty() && requestMethod != "GET" && requestMethod != "HEAD") {
                    doOutput = true
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
            synchronized(network) { network[url] = connection }
            try {
                val status = connection.responseCode
                val stream = if (status in 200..399) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
                val headers = JSONObject()
                connection.headerFields.forEach { (key, values) ->
                    if (key != null && values != null) headers.put(key, values.joinToString(", "))
                }
                JSONObject()
                    .put("url", url)
                    .put("status", status)
                    .put("statusText", connection.responseMessage ?: "")
                    .put("headers", headers)
                    .put("text", text)
                    .put("ok", status in 200..299)
            } finally {
                synchronized(network) { network.remove(url) }
                connection.disconnect()
            }
        }
        host?.emit("network.completed", JSONObject().put("url", url).put("status", response.optInt("status")).toString())
        return response
    }

    // --------------------------------------------------------------------- AI

    private fun aiProviders(): JSONArray {
        val out = JSONArray()
        AiProviders.all.forEach { spec ->
            out.put(
                JSONObject()
                    .put("id", spec.id)
                    .put("label", spec.label)
                    .put("configured", aiSettings.isConfigured(spec.id))
                    .put("protocol", spec.protocol.name),
            )
        }
        return out
    }

    private fun aiRequest(p: JSONObject): JSONObject {
        val provider = p.optString("provider").ifBlank { aiSettings.chatProvider }
        val model = p.optString("model").ifBlank { aiSettings.model(provider) }
        val messages = mutableListOf<AiMessage>()
        p.optJSONArray("messages")?.let { array ->
            for (i in 0 until array.length()) {
                val message = array.optJSONObject(i) ?: continue
                messages += AiMessage(message.optString("role", "user"), message.optString("content"))
            }
        }
        val text = AiClient.complete(
            settings = aiSettings,
            providerId = provider,
            model = model,
            system = p.optString("system"),
            messages = messages,
            maxTokens = p.optInt("maxTokens", 2048),
            temperature = p.optDouble("temperature", 0.2),
        )
        return JSONObject().put("text", text)
    }

    private fun aiStream(extensionId: String, p: JSONObject): JSONObject {
        val requestId = p.optString("requestId", UUID.randomUUID().toString())
        val provider = p.optString("provider").ifBlank { aiSettings.chatProvider }
        val model = p.optString("model").ifBlank { aiSettings.model(provider) }
        val messages = mutableListOf<AiMessage>()
        p.optJSONArray("messages")?.let { array ->
            for (i in 0 until array.length()) {
                val message = array.optJSONObject(i) ?: continue
                messages += AiMessage(message.optString("role", "user"), message.optString("content"))
            }
        }
        AiStreams.start(
            requestId = requestId,
            scope = scope,
            work = {
                AiClient.stream(
                    settings = aiSettings,
                    providerId = provider,
                    model = model,
                    system = p.optString("system"),
                    messages = messages,
                    maxTokens = p.optInt("maxTokens", 2048),
                    temperature = p.optDouble("temperature", 0.2),
                ) { chunk ->
                    host?.emit("ai.chunk", JSONObject().put("requestId", requestId).put("chunk", chunk).toString())
                }
            },
            onDone = { text ->
                host?.emit("ai.done", JSONObject().put("requestId", requestId).put("text", text).toString())
            },
            onError = { error ->
                host?.emit("ai.error", JSONObject().put("requestId", requestId).put("error", error).toString())
            },
        )
        return JSONObject().put("requestId", requestId).put("ok", true)
    }

    private fun aiModels(provider: String): JSONArray {
        val models = if (provider.isBlank()) AiProviders.all.flatMap { it.suggestedModels } else {
            AiProviders.byId(provider)?.suggestedModels ?: emptyList()
        }
        return JSONArray(models)
    }

    // ---------------------------------------------------------------- Android

    private fun clipboard(): ClipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private suspend fun showAndroidNotification(extensionId: String, p: JSONObject) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val granted = ui.requestAndroidPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            if (!granted) {
                throw ApiException("permission_denied", "Android notification permission was not granted")
            }
        }
        val id = p.optInt("id", extensionId.hashCode())
        val notification = NotificationCompat.Builder(context, "gratux_extensions")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(p.optString("title", "Gratux"))
            .setContentText(p.optString("body", ""))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (error: SecurityException) {
            throw ApiException("permission_denied", "Android notification permission is unavailable: ${error.message}")
        }
    }

    // ------------------------------------------------------------------- logs

    private fun writeLog(extensionId: String, level: String, message: String) {
        val writer = logFiles.getOrPut(extensionId) {
            val file = paths.logFile(extensionId)
            file.parentFile?.mkdirs()
            file.appendText("")
            file.bufferedWriter()
        }
        runCatching {
            writer.write("${System.currentTimeMillis()} [$level] $message\n")
            writer.flush()
        }
    }

    private fun closeLogs() {
        logFiles.values.forEach { runCatching { it.close() } }
        logFiles.clear()
    }

    // ------------------------------------------------------------- utilities

    private fun parseJson(value: String): Any? = runCatching { JSONObject(value) }
        .recoverCatching { JSONArray(value) }
        .recoverCatching {
            value.toBooleanStrictOrNull() ?: value.toLongOrNull() ?: value.toDoubleOrNull() ?: value
        }
        .getOrDefault(value)

    private fun normalizeJson(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONArray -> value.toString()
        is JSONObject -> value.toString()
        else -> value
    }

    private fun unquote(raw: String?): String {
        if (raw == null) return ""
        return runCatching { JSONObject("{\"v\":$raw}").optString("v") }.getOrDefault(raw)
    }

    private fun globToRegex(glob: String): Regex {
        val builder = StringBuilder("^")
        var i = 0
        while (i < glob.length) {
            when (val c = glob[i]) {
                '*' -> {
                    if (i + 1 < glob.length && glob[i + 1] == '*') {
                        builder.append(".*")
                        i++
                        if (i + 1 < glob.length && glob[i + 1] == '/') i++
                    } else {
                        builder.append("[^/]*")
                    }
                }
                '?' -> builder.append("[^/]")
                '.', '(', ')', '+', '|', '^', '$', '@', '%', '[', ']', '{', '}', '\\' -> builder.append('\\').append(c)
                else -> builder.append(c)
            }
            i++
        }
        builder.append("$")
        return Regex(builder.toString())
    }

    private fun copyTree(source: File, target: File) {
        target.mkdirs()
        source.listFiles()?.forEach { child ->
            val out = File(target, child.name)
            if (child.isDirectory) copyTree(child, out) else child.copyTo(out, overwrite = true)
        }
    }

    private fun languageOf(file: File?): String {
        if (file == null) return ""
        return file.extension.lowercase()
    }

    class ApiException(val code: String, override val message: String) : Exception(message)

    class JsonResult(val value: Any?)

    private companion object {
        const val RUNTIME_ID = "__runtime__"
        const val MAX_BINARY_READ_BYTES = 16L * 1024 * 1024
        private val IO_METHODS = setOf(
            "workspace.findFiles",
            "fs.readFile",
            "fs.readFileBytes",
            "fs.stat",
            "fs.writeFile",
            "fs.readDirectory",
            "fs.createDirectory",
            "fs.delete",
            "fs.rename",
            "fs.copy",
            "android.readDocument",
            "android.readDocumentBytes",
            "android.writeDocument",
        )

        /** method -> permission that must be declared AND granted. */
        private val PERMISSIONS: Map<String, String> = mapOf(
            "editor.getState" to Permissions.EDITOR_READ,
            "editor.find" to Permissions.EDITOR_READ,
            "editor.replaceAll" to Permissions.EDITOR_WRITE,
            "editor.insertText" to Permissions.EDITOR_WRITE,
            "editor.replaceSelection" to Permissions.EDITOR_WRITE,
            "editor.replaceRange" to Permissions.EDITOR_WRITE,
            "editor.applyEdits" to Permissions.EDITOR_WRITE,
            "editor.save" to Permissions.EDITOR_WRITE,
            "editor.setDecorations" to Permissions.EDITOR_DECORATIONS,
            "editor.clearDecorations" to Permissions.EDITOR_DECORATIONS,
            "fs.readFile" to Permissions.FILESYSTEM_READ,
            "fs.readFileBytes" to Permissions.FILESYSTEM_READ,
            "fs.readFileSync" to Permissions.FILESYSTEM_READ,
            "fs.readDirectory" to Permissions.FILESYSTEM_READ,
            "fs.stat" to Permissions.FILESYSTEM_READ,
            "fs.statSync" to Permissions.FILESYSTEM_READ,
            "fs.exists" to Permissions.FILESYSTEM_READ,
            "fs.writeFile" to Permissions.FILESYSTEM_WRITE,
            "fs.writeFileSync" to Permissions.FILESYSTEM_WRITE,
            "fs.createDirectory" to Permissions.FILESYSTEM_WRITE,
            "fs.delete" to Permissions.FILESYSTEM_WRITE,
            "fs.rename" to Permissions.FILESYSTEM_WRITE,
            "fs.copy" to Permissions.FILESYSTEM_WRITE,
            "workspace.findFiles" to Permissions.WORKSPACE_READ,
            "workspace.openFile" to Permissions.WORKSPACE_READ,
            "workspace.saveAll" to Permissions.WORKSPACE_WRITE,
            "workspace.watch" to Permissions.WORKSPACE_READ,
            "terminal.create" to Permissions.TERMINAL_EXECUTE,
            "terminal.sendText" to Permissions.TERMINAL_EXECUTE,
            "terminal.execute" to Permissions.TERMINAL_EXECUTE,
            "terminal.read" to Permissions.TERMINAL_READ,
            "terminal.list" to Permissions.TERMINAL_READ,
            "network.fetch" to Permissions.NETWORK_REQUEST,
            "network.createWebSocket" to Permissions.NETWORK_WEBSOCKET,
            "network.authorizeWebSocket" to Permissions.NETWORK_WEBSOCKET,
            "ai.request" to Permissions.AI_REQUEST,
            "ai.stream" to Permissions.AI_REQUEST,
            "ai.models" to Permissions.AI_REQUEST,
            "android.showNotification" to Permissions.ANDROID_NOTIFICATIONS,
            "android.copyToClipboard" to Permissions.ANDROID_CLIPBOARD,
            "android.readClipboard" to Permissions.ANDROID_CLIPBOARD,
            "android.share" to Permissions.ANDROID_SHARE,
            "android.openUrl" to Permissions.ANDROID_OPEN_URL,
            "android.pickDocument" to Permissions.ANDROID_DOCUMENTS,
            "android.readDocument" to Permissions.ANDROID_DOCUMENTS,
            "android.readDocumentBytes" to Permissions.ANDROID_DOCUMENTS,
            "android.writeDocument" to Permissions.ANDROID_DOCUMENTS,
            "storage.secretGet" to Permissions.STORAGE_SECRET,
            "storage.secretSet" to Permissions.STORAGE_SECRET,
            "storage.secretDelete" to Permissions.STORAGE_SECRET,
            "config.update" to Permissions.CONFIG_WRITE,
            "lsp.registerServer" to Permissions.LSP_REGISTER,
            "languages.registerProvider" to Permissions.LANGUAGES_REGISTER,
            "languages.setDiagnostics" to Permissions.EDITOR_DECORATIONS,
            "window.setStatusBarItem" to Permissions.UI_STATUS_BAR,
            "window.registerWebviewViewProvider" to Permissions.UI_SIDEBAR,
            "window.webviewHtml" to Permissions.UI_PANEL,
            "window.webviewPostMessage" to Permissions.UI_PANEL,
            "window.showMessage" to Permissions.UI_NOTIFICATIONS,
            "window.showQuickPick" to Permissions.UI_NOTIFICATIONS,
            "window.showInputBox" to Permissions.UI_NOTIFICATIONS,
            "window.showDialog" to Permissions.UI_NOTIFICATIONS,
            "commands.register" to Permissions.COMMANDS_REGISTER,
        )
    }
}
