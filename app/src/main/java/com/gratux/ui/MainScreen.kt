package com.gratux.ui

import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Source
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.gratux.ai.AiChatState
import com.gratux.ai.AiCompletion
import com.gratux.ai.AiPrompts
import com.gratux.ai.AiSettings
import com.gratux.editor.BinaryFiles
import com.gratux.editor.EditorState
import com.gratux.editor.LanguageExtensions
import com.gratux.editor.LspManager
import com.gratux.extensions.CompositeRegistryProvider
import com.gratux.extensions.ExtensionInstaller
import com.gratux.extensions.ExtensionPaths
import com.gratux.extensions.ExtensionRuntime
import com.gratux.extensions.ExtensionStorage
import com.gratux.extensions.ExtensionStore
import com.gratux.extensions.ExtensionUiState
import com.gratux.extensions.FileOpeners
import com.gratux.extensions.IdeCallbacks
import com.gratux.extensions.LocalAssetRegistryProvider
import com.gratux.extensions.PickedDocumentInfo
import com.gratux.extensions.Permissions
import com.gratux.extensions.RemoteRegistryProvider
import com.gratux.extensions.Versions
import com.gratux.extensions.WorkspaceFileServer
import com.gratux.linux.BootstrapInstaller
import com.gratux.linux.ExtensionManager
import com.gratux.linux.RunConfig
import com.gratux.linux.Shell
import com.gratux.linux.StaticServer
import com.gratux.linux.TermuxEnv
import com.gratux.linux.Workspace
import com.gratux.terminal.TermuxTerminalSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val MIN_EXPLORER_DP = 120f
private const val DEFAULT_EXPLORER_DP = 240f

/** Landscape layout: the preview docks to the right of the editor and keeps at least this width. */
private const val MIN_PREVIEW_WIDTH_DP = 320f

/** Landscape layout: the editor (and terminal) column never gets narrower than this. */
private const val MIN_EDITOR_WIDTH_DP = 240f

/** Documents longer than this are not mirrored into the extension host (it would stall the UI). */
private const val MAX_EXTENSION_DOC_CHARS = 2_000_000

@Composable
fun MainScreen(initialUri: Uri?) {
    val context = LocalContext.current
    val env = remember { TermuxEnv(context) }
    var installed by remember { mutableStateOf(env.isInstalled) }

    if (!installed) {
        SetupScreen(env = env, onInstalled = { installed = true })
    } else {
        IdeScreen(env = env, initialUri = initialUri)
    }
}

@Composable
private fun IdeScreen(env: TermuxEnv, initialUri: Uri?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workspace = remember { Workspace(env) }
    val editor = remember { EditorState(context, workspace) }
    // Open files shown as tabs (VS Code style). The editor itself holds one file at a time;
    // switching a tab saves unsaved changes first, so nothing is lost.
    val openTabs = remember { mutableStateListOf<java.io.File>() }
    val terminals = remember { mutableStateListOf(TermuxTerminalSession(env)) }
    var activeTerminal by remember { mutableIntStateOf(0) }
    val terminal: TermuxTerminalSession = terminals.getOrElse(activeTerminal) { terminals[0] }
    val shell = remember { Shell(env) }
    // Serves the workspace on 127.0.0.1 so the Run button can open HTML files in a browser.
    val staticServer = remember { StaticServer() }
    val extensions = remember { ExtensionManager(env) }
    val lsp = remember { LspManager(env) }
    val languageExtensions = remember { LanguageExtensions(env, lsp, extensions) }
    val installer = remember { BootstrapInstaller(context, env) }

    // AI: provider settings, inline autocomplete engine, and the chat / coding agent.
    val aiSettings = remember { AiSettings(context) }
    val aiCompletion = remember { AiCompletion(aiSettings) }
    val aiChat = remember {
        AiChatState(
            settings = aiSettings,
            workspace = workspace,
            shell = shell,
            currentFile = { editor.file?.let { it.absolutePath to editor.text } },
            currentUserLocation = {
                // Return active terminal's cwd if terminals exist, else file explorer's current directory
                if (terminals.isNotEmpty()) {
                    java.io.File(terminals[activeTerminal].currentDirectory())
                } else workspace.root
            },
            beforeRun = { if (editor.dirty) editor.save() },
            afterFilesChanged = { editor.reloadIfChangedOnDisk() },
        )
    }

    // Layout preferences that should survive restarts: header visibility, explorer width.
    val uiPrefs = remember { context.getSharedPreferences("gratux_ui", Context.MODE_PRIVATE) }
    var showHeader by remember { mutableStateOf(uiPrefs.getBoolean("header_visible", true)) }
    var explorerWidth by remember { mutableFloatStateOf(uiPrefs.getFloat("explorer_width_dp", DEFAULT_EXPLORER_DP)) }
    fun setHeaderVisible(visible: Boolean) {
        showHeader = visible
        uiPrefs.edit().putBoolean("header_visible", visible).apply()
    }

    fun saveExplorerWidth() {
        uiPrefs.edit().putFloat("explorer_width_dp", explorerWidth).apply()
    }

    // On phones the explorer and terminal are overlays/panels that would
    // otherwise cover the editor from the first frame.
    val compactDevice = LocalConfiguration.current.screenWidthDp < 640
    var showExplorer by remember { mutableStateOf(uiPrefs.getBoolean("explorer_visible", !compactDevice)) }
    var showTerminal by remember { mutableStateOf(uiPrefs.getBoolean("terminal_visible", !compactDevice)) }

    // Allocate the PTY only when the terminal is actually opened. This keeps
    // the editor usable on phones and avoids starting a native shell in the background.
    LaunchedEffect(showTerminal, terminal) {
        if (showTerminal && !terminal.isRunning.value) terminal.start(workspace.root)
    }
    var showPackages by remember { mutableStateOf(false) }
    var showGit by remember { mutableStateOf(false) }
    var showCommandPalette by remember { mutableStateOf(false) }
    var showExtensions by remember { mutableStateOf(false) }
    var showLanguageServers by remember { mutableStateOf(false) }
    var showAi by remember { mutableStateOf(false) }
    var showAiSettings by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var previewUrl by remember { mutableStateOf<String?>(null) }
    // true: a root preview may redirect to a running dev server. false: the url was typed
    // explicitly (gratux preview open <url>) and is loaded exactly as given.
    var previewAuto by remember { mutableStateOf(true) }
    // Bumped to make the panel load its url again even when the url string is unchanged.
    var previewReload by remember { mutableIntStateOf(0) }
    // `gratux preview reload|devtools|device|rotate` commands for the panel (its state lives there).
    val previewControl = remember { PreviewControl() }
    var pendingLspSetup by remember { mutableStateOf<String?>(null) }
    // Bumped when the language-server screen closes so the editor's setup banner
    // re-checks install/permission state without waiting for an extension reload.
    var lspRevision by remember { mutableIntStateOf(0) }
    var root by remember { mutableStateOf(workspace.root) }
    var showRootPicker by remember { mutableStateOf(false) }
    val hasAllFiles = remember {
        mutableStateOf(Environment.isExternalStorageManager())
    }
    var pendingStorageRoot by remember { mutableStateOf<java.io.File?>(null) }
    var showStorageAccessPrompt by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var hoverText by remember { mutableStateOf<String?>(null) }
    var definitions by remember { mutableStateOf<List<Triple<String, Int, Int>>>(emptyList()) }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        hasAllFiles.value = Environment.isExternalStorageManager()
        if (hasAllFiles.value) {
            pendingStorageRoot?.takeIf { it.isDirectory }?.let {
                workspace.setRoot(it)
                root = it
            }
        }
        pendingStorageRoot = null
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val resolved = withContext(Dispatchers.IO) { resolveTreePath(context, uri) }
            if (resolved != null) {
                val dir = java.io.File(resolved)
                if (dir.isDirectory) {
                    if (!requiresAllFilesAccess(dir, context) || hasAllFiles.value) {
                        workspace.setRoot(dir)
                        root = dir
                    } else {
                        message = "Shared storage access is needed to restore this workspace. Choose the folder again when ready."
                    }
                }
            }
        }
    }
    var terminalHeight by remember { mutableFloatStateOf(uiPrefs.getFloat("terminal_height_dp", 300f)) }
    var terminalMaximized by remember { mutableStateOf(false) }
    var previewHeight by remember { mutableFloatStateOf(uiPrefs.getFloat("preview_height_dp", 400f)) }
    // Width of the preview when it is docked to the right of the editor (landscape).
    // 0 means "not chosen yet": the layout then uses 45% of the screen width.
    var previewWidth by remember { mutableFloatStateOf(uiPrefs.getFloat("preview_width_dp", 0f)) }
    var previewMaximized by remember { mutableStateOf(false) }

    fun savePreviewWidth() {
        uiPrefs.edit().putFloat("preview_width_dp", previewWidth).apply()
    }

    // Restore the previous session (folder, open file, panels, terminal height) so that a
    // killed process comes back exactly where the user left off instead of a blank editor.
    // A file handed over by an Intent wins over the remembered one.
    // (EditorState refuses binary and oversized files, so a remembered video or archive
    // can no longer freeze the app on every start.)
    LaunchedEffect(Unit) {
        uiPrefs.getString("root_path", null)?.let { path ->
            val dir = java.io.File(path)
            if (dir.isDirectory) {
                workspace.setRoot(dir)
                root = dir
            }
        }
        if (initialUri == null) {
            // Reopen the tabs of the last session, then the file that was active.
            uiPrefs.getString("open_tabs", null)?.split('\n')?.forEach { path ->
                val f = java.io.File(path)
                if (path.isNotBlank() && f.isFile && openTabs.none { it.path == f.path }) openTabs.add(f)
            }
            uiPrefs.getString("last_file", null)?.let { path ->
                val last = java.io.File(path)
                if (last.isFile) editor.open(last)
            }
        }
        // The previous process had a shell running. It was killed with the process, so the
        // terminal (and anything started in it, e.g. "npm run dev") starts empty again.
        if (uiPrefs.getBoolean("shell_was_running", false)) {
            uiPrefs.edit().remove("shell_was_running").apply()
            message = "Session restored, shell restarted. Run your dev server again (e.g. npm run dev)."
        }
    }

    // Remember what is open on every change; cheap (AsyncSharedPrefs apply).
    LaunchedEffect(editor.file?.absolutePath, root.absolutePath, showExplorer, showTerminal, terminalHeight) {
        uiPrefs.edit()
            .putString("last_file", editor.file?.absolutePath)
            .putString("root_path", root.absolutePath)
            .putBoolean("explorer_visible", showExplorer)
            .putBoolean("terminal_visible", showTerminal)
            .putFloat("terminal_height_dp", terminalHeight)
            .putBoolean("preview_visible", showPreview)
            .putFloat("preview_height_dp", previewHeight)
            .putString("open_tabs", openTabs.joinToString("\n") { it.absolutePath })
            .apply()
    }

    // Whatever file the editor shows (opened by any route) gets a tab.
    LaunchedEffect(editor.file?.absolutePath) {
        editor.file?.let { f -> if (openTabs.none { it.path == f.path }) openTabs.add(f) }
    }

    // Full screen only makes sense while the terminal or preview is visible.
    val maximized = (terminalMaximized && showTerminal) || (previewMaximized && showPreview)

    // Back leaves terminal/preview full-screen first instead of closing the app.
    BackHandler(enabled = terminalMaximized && showTerminal) { terminalMaximized = false }
    BackHandler(enabled = previewMaximized && showPreview) { previewMaximized = false }

    fun setRoot(dir: java.io.File) {
        if (!dir.isDirectory) {
            message = "Not a folder: ${dir.absolutePath}"
            return
        }
        workspace.setRoot(dir)
        root = dir
    }

    fun openRoot(dir: java.io.File) {
        if (requiresAllFilesAccess(dir, context) && !hasAllFiles.value) {
            pendingStorageRoot = dir
            showStorageAccessPrompt = true
            showRootPicker = false
            return
        }
        setRoot(dir)
        showRootPicker = false
    }

    fun addTerminal() {
        val session = TermuxTerminalSession(env)
        session.start(workspace.root)
        terminals.add(session)
        activeTerminal = terminals.lastIndex
        showTerminal = true
    }

    fun closeTerminal(index: Int) {
        if (terminals.size == 1) {
            terminals[0].restart(workspace.root)
            return
        }
        val target = index.coerceIn(0, terminals.lastIndex)
        terminals.removeAt(target).stop()
        if (activeTerminal > target) activeTerminal--
        if (activeTerminal >= terminals.size) activeTerminal = terminals.lastIndex
    }

    fun saveFile() {
        if (!editor.save()) {
            message = editor.message ?: "Nothing to save"
        }
    }

    /**
     * HTML has no command to run: the page is served from the workspace on 127.0.0.1 and
     * opened in the default browser. Serving the workspace (not only the file's folder)
     * keeps links such as ../css/style.css working.
     */
    fun openHtmlInBrowser(file: java.io.File) {
        val workspaceRoot = workspace.root
        val base = if (file.absolutePath.startsWith(workspaceRoot.absolutePath + "/")) {
            workspaceRoot
        } else {
            file.parentFile ?: workspaceRoot
        }
        val port = try {
            staticServer.serve(base)
        } catch (e: Exception) {
            message = "Could not start the preview server: ${e.message}"
            return
        }
        val relative = file.relativeTo(base).invariantSeparatorsPath
            .split('/')
            .joinToString("/") { Uri.encode(it) }
        val url = "http://127.0.0.1:$port/$relative"
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            message = "Opened $url"
        } catch (e: Exception) {
            message = "No browser found. Open $url yourself"
        }
    }

    /**
     * Opens the preview panel in-app with device emulation.
     */
    fun openPreview(file: java.io.File? = null) {
        val workspaceRoot = workspace.root
        val base = file?.let {
            if (it.absolutePath.startsWith(workspaceRoot.absolutePath + "/")) {
                workspaceRoot
            } else {
                it.parentFile ?: workspaceRoot
            }
        } ?: workspaceRoot

        val port = try {
            staticServer.serve(base)
        } catch (e: Exception) {
            message = "Could not start the preview server: ${e.message}"
            return
        }

        val relative = file?.let {
            it.relativeTo(base).invariantSeparatorsPath
                .split('/')
                .joinToString("/") { Uri.encode(it) }
        } ?: ""

        val url = "http://127.0.0.1:$port/$relative"
        previewUrl = url
        previewAuto = true
        previewReload++
        showPreview = true
    }

    /** Closes the preview panel (also leaves its full-screen mode). */
    fun closePreview() {
        showPreview = false
        previewUrl = null
        previewMaximized = false
    }

    /** The eye button: first tap opens the preview, the next tap closes it again. */
    fun togglePreview() {
        if (showPreview) closePreview() else openPreview()
    }

    /** Opens the preview on an exact address ("3000", "localhost:5173", "https://...") . */
    fun openPreviewUrl(raw: String) {
        previewUrl = normalizePreviewUrl(raw)
        previewAuto = false
        previewReload++
        showPreview = true
    }

    /**
     * One-line preview commands from `gratux preview ...` (see assets/gratux.sh) and from
     * the built-in extension commands:
     * toggle | open [url] | url <url> | file <path> | close | fullscreen | reload |
     * devtools [on|off] | device <mobile|tablet|desktop> | rotate [portrait|landscape]
     */
    fun handlePreviewCommand(line: String) {
        val (cmd, arg) = splitCommand(line)
        when (cmd) {
            "toggle" -> togglePreview()
            "open", "url" -> when {
                arg.isNotBlank() -> openPreviewUrl(arg)
                !showPreview -> openPreview()
            }
            "file" -> {
                val file = java.io.File(arg)
                if (file.isFile) openPreview(file) else message = "Not a file: $arg"
            }
            "close" -> closePreview()
            "fullscreen" -> if (showPreview) previewMaximized = !previewMaximized
            "reload" -> {
                if (showPreview) previewControl.send("reload") else message = "The preview is not open"
            }
            "devtools", "device", "rotate" -> {
                // The panel applies the command as soon as it exists, so open it first.
                if (!showPreview) openPreview()
                previewControl.send(cmd, arg)
            }
            else -> message = "Unknown preview command: $cmd"
        }
    }

    fun runCurrent() {
        val file = editor.file
        if (file == null) {
            message = "Save the file inside the workspace before running it"
            return
        }
        if (!editor.save()) {
            message = editor.message ?: "Could not save the file"
            return
        }
        if (file.extension.lowercase() in listOf("html", "htm")) {
            openPreview(file)
            return
        }
        val command = RunConfig.commandFor(file)
        if (command == null) {
            message = "No run configuration for .${file.extension}"
            return
        }
        if (!showTerminal) showTerminal = true
        terminal.execute(command)
    }

    fun setupLanguageServer(serverId: String) {
        pendingLspSetup = serverId
        showLanguageServers = true
    }

    /** Opens the AI panel and immediately sends a prompt. */
    fun aiQuick(prompt: String, agent: Boolean) {
        showAi = true
        aiChat.agentMode = agent
        aiChat.send(scope, prompt)
    }

    /** Handles "builtin:ai:<id>" actions contributed by the AI Assistant extension. */
    fun runAiAction(id: String) {
        when (id) {
            "chat" -> { showAi = true; aiChat.agentMode = false }
            "agent" -> { showAi = true; aiChat.agentMode = true }
            "settings" -> showAiSettings = true
            else -> {
                val quick = AiPrompts.quick.firstOrNull { it.id == id }
                if (quick != null) aiQuick(quick.prompt, quick.agent) else message = "Unknown AI action: $id"
            }
        }
    }

    /** Handles `gratux chat <open|close|clear|prompt> [message]` commands. */
    fun handleChatCommand(line: String) {
        val (cmd, arg) = splitCommand(line)
        if (cmd.isEmpty()) return
        when (cmd) {
            "open" -> { showAi = true; aiChat.agentMode = false }
            "close" -> { showAi = false }
            "clear" -> { aiChat.clear() }
            "prompt" -> if (arg.isNotBlank()) aiQuick(arg, agent = false)
            else -> message = "Unknown chat command: $cmd"
        }
    }

    /** Handles `gratux permission <type>` commands (e.g., storage). */
    fun handlePermissionRequest(type: String) {
        when (type.lowercase()) {
            "storage" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (!Environment.isExternalStorageManager()) {
                        message = "Storage access requested. Grant permission in the system dialog."
                        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                        settingsLauncher.launch(intent)
                    } else {
                        message = "Storage permission already granted"
                    }
                } else {
                    message = "Storage permission not required on this Android version"
                }
            }
            else -> message = "Unknown permission type: $type"
        }
    }

    /** Handles `gratux file <ls|delete> [args]` commands. */
    fun handleFileRequest(line: String) {
        val (cmd, arg) = splitCommand(line)
        if (cmd.isEmpty()) return
        when (cmd) {
            "ls" -> {
                val dir = if (arg.isBlank()) workspace.root else java.io.File(arg)
                if (!dir.isDirectory) {
                    message = "Not a directory: $arg"
                } else {
                    val children = workspace.children(dir)
                    val list = children.joinToString("\n") {
                        "${if (it.isDirectory) "d" else "-"} ${it.name}"
                    }
                    message = "Files in ${dir.absolutePath}:\n$list"
                }
            }
            "delete", "rm" -> {
                if (arg.isBlank()) {
                    message = "Path required: gratux file delete <path>"
                } else {
                    val file = java.io.File(arg)
                    if (!file.exists()) {
                        message = "Not found: $arg"
                    } else {
                        try {
                            workspace.delete(file)
                            openTabs.removeAll { it.path == file.path || it.path.startsWith(file.path + "/") }
                            message = "Deleted: $arg"
                        } catch (e: Exception) {
                            message = "Failed to delete: ${e.message}"
                        }
                    }
                }
            }
            else -> message = "Unknown file command: $cmd"
        }
    }

    // ------------------------------------------------------- extension platform
    val extensionPaths = remember { ExtensionPaths(context) }
    val extensionStore = remember { ExtensionStore(extensionPaths) }
    val extensionStorage = remember { ExtensionStorage(extensionPaths, env) }
    val extensionInstaller = remember { ExtensionInstaller(context, extensionPaths, extensionStore) }
    val languageRegistry = remember {
        LocalAssetRegistryProvider(context, "language-extensions/registry.json")
    }
    // Bundled registry + the online marketplace (gratux.studic.in). The marketplace
    // entries win on id clashes; offline, the bundled list and the last cached
    // marketplace response are still shown.
    val extensionRegistry = remember {
        CompositeRegistryProvider(
            local = CompositeRegistryProvider(
                local = LocalAssetRegistryProvider(context),
                remote = languageRegistry,
            ),
            remote = RemoteRegistryProvider(cacheDir = java.io.File(context.cacheDir, "marketplace")),
        )
    }
    val extensionUi = remember { ExtensionUiState() }
    var activeAndroidPermissionRequestId by remember { mutableStateOf<Long?>(null) }
    val androidPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        activeAndroidPermissionRequestId?.let { extensionUi.answerAndroidPermission(it, granted) }
        activeAndroidPermissionRequestId = null
    }
    LaunchedEffect(extensionUi.androidPermissionRequests.firstOrNull()?.id) {
        extensionUi.androidPermissionRequests.firstOrNull()?.let {
            activeAndroidPermissionRequestId = it.id
            androidPermissionLauncher.launch(it.permission)
        }
    }
    // `contributes.fileOpeners`: which extension opens which file type when it is tapped in the
    // explorer, and the streaming routes for large workspace and picked files.
    val fileOpeners = remember { FileOpeners(extensionPaths, extensionStore) }
    val workspaceFiles = remember { WorkspaceFileServer(workspace, extensionStore, context.contentResolver) }

    val documentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        val request = extensionUi.pendingDocumentPick
        if (request != null) {
            scope.launch {
                val selected = uris.take(if (request.multiple) 20 else 1)
                val documents = withContext(Dispatchers.IO) {
                    selected.mapNotNull { uri ->
                        runCatching {
                            var name = uri.lastPathSegment ?: "document"
                            var size = 0L
                            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                    if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                                    val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                                        size = cursor.getLong(sizeIndex).coerceAtLeast(0L)
                                    }
                                }
                            }
                            PickedDocumentInfo(
                                uri = uri.toString(),
                                name = name,
                                size = size,
                                mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream",
                            )
                        }.getOrNull()
                    }
                }
                extensionUi.completeDocumentPick(documents)
            }
        }
    }


    fun editorLanguage(file: java.io.File?): String {
        if (file == null) return ""
        val ext = file.extension.lowercase()
        if (ext.isNotEmpty()) return ext
        return when (file.name.lowercase()) {
            "dockerfile" -> "dockerfile"
            "makefile" -> "makefile"
            else -> ""
        }
    }

    fun runBuiltinExtensionCommand(id: String, args: List<Any?>): Any? {
        when (id) {
            "gratux.save" -> { saveFile(); return true }
            "gratux.run" -> { runCurrent(); return true }
            "gratux.openFile" -> {
                val path = args.firstOrNull()?.toString().orEmpty()
                if (path.isNotBlank()) {
                    if (editor.dirty) editor.save()
                    editor.open(java.io.File(path))
                    return true
                }
                return false
            }
            "gratux.newTerminal" -> { addTerminal(); return true }
            "gratux.toggleTerminal" -> { showTerminal = !showTerminal; return true }
            "gratux.togglePreview" -> { togglePreview(); return true }
            "gratux.openPreview" -> {
                val target = args.firstOrNull()?.toString().orEmpty()
                if (target.isNotBlank()) openPreviewUrl(target) else if (!showPreview) openPreview()
                return true
            }
            "gratux.setPreviewUrl" -> {
                val target = args.firstOrNull()?.toString().orEmpty()
                if (target.isBlank()) return false
                openPreviewUrl(target)
                return true
            }
            "gratux.closePreview" -> { closePreview(); return true }
            "gratux.showExtensions" -> { showExtensions = true; return true }
            "gratux.showPackages" -> { showPackages = true; return true }
            "gratux.commandPalette" -> { showCommandPalette = true; return true }
            "gratux.ai.chat" -> { runAiAction("chat"); return true }
            "gratux.ai.agent" -> { runAiAction("agent"); return true }
            else -> throw IllegalArgumentException("Unknown built-in command $id")
        }
    }

    val extensionRuntime = remember {
        ExtensionRuntime(
            context = context,
            env = env,
            workspace = workspace,
            editor = editor,
            lsp = lsp,
            aiSettings = aiSettings,
            ui = extensionUi,
            paths = extensionPaths,
            store = extensionStore,
            storage = extensionStorage,
            installer = extensionInstaller,
            registry = extensionRegistry,
            callbacks = object : IdeCallbacks {
                override fun openFile(path: String, line: Int, column: Int) {
                    val target = java.io.File(path)
                    if (target.isFile) {
                        if (editor.dirty && editor.file?.absolutePath != target.absolutePath) editor.save()
                        editor.open(target)
                        if (line > 0) {
                            scope.launch {
                                kotlinx.coroutines.delay(220)
                                EditorBridge.eval(
                                    "GxEditor.revealLine(${line.coerceAtLeast(1)}, ${column.coerceAtLeast(1)})",
                                )
                            }
                        }
                    }
                }

                override fun saveActive(): Boolean = editor.save()

                override fun createTerminal(cwd: String, name: String, show: Boolean): TermuxTerminalSession {
                    val session = TermuxTerminalSession(env)
                    session.start(java.io.File(cwd).takeIf { it.isDirectory } ?: workspace.root)
                    terminals.add(session)
                    activeTerminal = terminals.lastIndex
                    if (show) showTerminal = true
                    return session
                }

                override fun showTerminal(session: TermuxTerminalSession) {
                    val index = terminals.indexOf(session)
                    if (index >= 0) {
                        activeTerminal = index
                        showTerminal = true
                    }
                }

                override fun closeTerminal(session: TermuxTerminalSession) {
                    val index = terminals.indexOf(session)
                    if (index >= 0) closeTerminal(index)
                }

                override fun terminalSessions(): List<TermuxTerminalSession> = terminals.toList()

                override fun activeTerminalOrNull(): TermuxTerminalSession? = terminal

                override fun runBuiltinCommand(id: String, args: List<Any?>): Any? =
                    runBuiltinExtensionCommand(id, args)
            },
        )
    }

    /** Shows the language-server hover text at the caret. */
    fun showHover() {
        scope.launch {
            val text = extensionRuntime.hoverAtCaret()
            if (text.isNullOrBlank()) message = "No hover information" else hoverText = text
        }
    }

    /** Jumps to the language-server definition at the caret. */
    fun goToDefinition() {
        scope.launch {
            val list = extensionRuntime.definitionAtCaret()
            when {
                list.isEmpty() -> message = "No definition found"
                list.size == 1 -> {
                    val (path, line, column) = list.first()
                    val target: java.io.File = java.io.File(path)
                    if (target.isFile) {
                        if (editor.dirty && editor.file?.absolutePath != target.absolutePath) editor.save()
                        editor.open(target)
                        kotlinx.coroutines.delay(220)
                        EditorBridge.eval(
                            "GxEditor.revealLine(${line.coerceAtLeast(1)}, ${column.coerceAtLeast(1)})",
                        )
                    } else {
                        message = "Definition file not found: $path"
                    }
                }
                else -> definitions = list
            }
        }
    }

    /**
     * Loads a file into the text editor, without the extension file-opener dispatch.
     * Unsaved changes of the current file are saved first (the editor shows one file at a time)
     * and the file gets a tab.
     */
    fun openInEditor(file: java.io.File) {
        if (editor.dirty && editor.file?.absolutePath != file.absolutePath) editor.save()
        editor.open(file)
        editor.message?.let {
            message = it
            editor.clearMessage()
        }
        if (editor.file?.absolutePath == file.absolutePath && openTabs.none { it.path == file.path }) {
            openTabs.add(file)
        }
    }

    /** Closes a tab; when it was the active one the neighbouring tab opens. The last tab stays. */
    fun closeTab(file: java.io.File) {
        val index = openTabs.indexOfFirst { it.path == file.path }
        if (index < 0) return
        val isActive = editor.file?.absolutePath == file.absolutePath
        if (isActive && editor.dirty) editor.save()
        if (openTabs.size == 1) {
            message = "This is the last open file"
            return
        }
        openTabs.removeAt(index)
        if (isActive) {
            val next = openTabs.getOrNull(index.coerceAtMost(openTabs.lastIndex))
            if (next != null) openInEditor(next)
        }
    }

    /**
     * Opens a file the user tapped. A file opener only replaces the text editor for files the
     * editor cannot show anyway (video, PDF, ...). Text files such as HTML keep opening in the
     * editor on tap; their preview is available from the long-press menu and the command palette.
     */
    fun openFile(file: java.io.File) {
        val opener = if (file.isFile && BinaryFiles.isKnownBinary(file)) fileOpeners.find(file) else null
        if (opener != null) {
            extensionRuntime.runCommand(opener.command, file.absolutePath)
            return
        }
        openInEditor(file)
    }

    /** Explicit preview action from the explorer menu; ignores whether the file is text. */
    fun previewWithOpener(file: java.io.File) {
        val opener = if (file.isFile) fileOpeners.find(file) else null
        if (opener != null) extensionRuntime.runCommand(opener.command, file.absolutePath)
        else openInEditor(file)
    }

    // Push editor state and selections into the extension host.
    LaunchedEffect(extensionRuntime, editor.text, editor.dirty, editor.file?.absolutePath) {
        extensionRuntime.onDocumentChanged(
            if (editor.text.length > MAX_EXTENSION_DOC_CHARS) "" else editor.text,
            editor.file?.absolutePath ?: "",
            editorLanguage(editor.file),
            editor.dirty,
        )
    }
    LaunchedEffect(extensionRuntime, editor.file?.absolutePath) {
        extensionRuntime.onActiveDocumentChanged(editor.file?.absolutePath ?: "", editorLanguage(editor.file))
    }
    LaunchedEffect(extensionRuntime, extensionUi.pendingDocumentPick) {
        val request = extensionUi.pendingDocumentPick ?: return@LaunchedEffect
        documentPicker.launch(arrayOf(request.mimeType.ifBlank { "*/*" }))
    }

    LaunchedEffect(extensionRuntime, languageRegistry, extensionStore, extensionInstaller) {
        val setupResult = runCatching {
            withContext(Dispatchers.IO) {
                installer.ensureRuntimeScripts()
                val preferences = context.getSharedPreferences("gratux_extensions", Context.MODE_PRIVATE)
                val initialInstall = !preferences.getBoolean("language_extensions_installed", false)
                val suppressNotifications = preferences.getBoolean("suppress_notifications", false)
                val legacyEnabled = if (initialInstall) languageExtensions.legacyEnabledStates() else emptyMap()
                for (entry in languageRegistry.list()) {
                    val previous = extensionStore.get(entry.id)
                    // Bundled language extensions are no longer pre-installed: the user installs them
                    // from Extensions and the language server is set up in the same step.
                    if (previous != null && Versions.compare(entry.version, previous.version) > 0) {
                        extensionInstaller.installFromRegistry(languageRegistry, entry)
                    }
                    val installedExtension = extensionStore.get(entry.id) ?: continue
                    if (initialInstall) {
                        extensionStore.setEnabled(entry.id, legacyEnabled[entry.id] ?: installedExtension.enabled)
                        if (previous == null && entry.verified && entry.publisher == "gratux") {
                            extensionStore.grant(entry.id, listOf(Permissions.LSP_REGISTER))
                        }
                    }
                }
                if (initialInstall) {
                    languageExtensions.removeLegacyManifests()
                    preferences.edit().putBoolean("language_extensions_installed", true).apply()
                    preferences.edit().putBoolean("suppress_notifications", suppressNotifications).apply()
                }
            }
        }
        extensionRuntime.start()
        setupResult.exceptionOrNull()?.let {
            message = "Could not set up bundled extensions: ${it.message}"
        }
    }
    DisposableEffect(extensionRuntime) {
        onDispose { extensionRuntime.stop() }
    }
    DisposableEffect(Unit) {
        onDispose {
            aiChat.cancel()
            extensionRuntime.stop()
            terminals.toList().forEach { it.stop() }
            lsp.stopAll()
            staticServer.stop()
        }
    }
    // MainActivity forwards Ctrl+S / Ctrl+Shift+P / Ctrl+` here, and calls "autosave" in
    // onStop. Without this registration those shortcuts and the autosave were no-ops, so
    // unsaved edits were lost whenever the app was backgrounded or killed.
    DisposableEffect(Unit) {
        IdeShortcuts.handler = { command ->
            when (command) {
                "save" -> { saveFile(); true }
                "autosave" -> { if (editor.dirty) editor.save(); true }
                "palette" -> { showCommandPalette = true; true }
                "explorer" -> { showExplorer = !showExplorer; true }
                "terminal" -> { showTerminal = !showTerminal; true }
                "hover" -> { showHover(); true }
                "definition" -> { goToDefinition(); true }
                else -> false
            }
        }
        onDispose { IdeShortcuts.handler = null }
    }
    LaunchedEffect(initialUri) {
        initialUri?.let { editor.openUri(it) }
    }
    // A preview/player is a full-window surface; leave no soft keyboard on top of it when
    // it is opened straight from the explorer search field.
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(extensionUi.activeViewId) {
        if (extensionUi.activeViewId != null) keyboardController?.hide()
    }

    // ------------------------------------------------------- `code` / `gratux` commands
    // The shell scripts (assets/gratux.sh) hand over requests as small files; the loop at the
    // end of this block picks them up. Everything below must only use state that is read at
    // call time: the loop runs inside a LaunchedEffect(Unit), so the handlers are reached
    // through rememberUpdatedState (otherwise it would keep calling the first composition's
    // copies, e.g. with a stale active terminal).

    /** Scrolls the editor to a line once the file has been loaded into it. */
    fun revealInEditor(line: Int, column: Int) {
        scope.launch {
            kotlinx.coroutines.delay(220)
            EditorBridge.eval(
                "GxEditor.revealLine(${line.coerceAtLeast(1)}, ${column.coerceAtLeast(1)})",
            )
        }
    }

    /**
     * `code <paths...>`: .open_request holds one target per line (see CliBridge.kt).
     * A folder becomes the workspace and shows the explorer; every file gets a tab and the
     * last one is active, at its line and column when given.
     */
    fun handleOpenRequest(text: String) {
        val targets = parseOpenRequest(text)
        if (targets.isEmpty()) {
            message = "Nothing to open"
            return
        }
        targets.lastOrNull { it.isDir }?.let { target ->
            val dir = java.io.File(target.path)
            if (dir.isDirectory) {
                openRoot(dir)
                showExplorer = true
            } else {
                message = "Not a folder: ${target.path}"
            }
        }
        val files = targets.filter { !it.isDir }
        for (target in files) {
            val file = java.io.File(target.path)
            if (file.isFile) openFile(file) else message = "Not a file: ${target.path}"
        }
        files.lastOrNull()?.let { last ->
            if (last.line > 0 && java.io.File(last.path).isFile) {
                revealInEditor(last.line, last.column.coerceAtLeast(1))
            }
        }
    }

    /** Answers `gratux status`: writes what the IDE currently shows to .gratux_status. */
    fun writeStatus() {
        val text = buildString {
            appendLine("workspace : ${root.absolutePath}")
            appendLine("file      : ${editor.file?.absolutePath ?: "(none)"}${if (editor.dirty) " (unsaved)" else ""}")
            appendLine("tabs      : ${openTabs.size} open")
            appendLine("explorer  : ${if (showExplorer) "open" else "closed"}")
            appendLine("terminal  : ${if (showTerminal) "open" else "closed"}, ${terminals.size} session(s)")
            if (showPreview) {
                appendLine("preview   : open ${previewUrl ?: ""}".trimEnd())
                appendLine("  device  : ${previewControl.device} (${previewControl.orientation})")
                appendLine("  devtools: ${if (previewControl.devToolsOpen) "open" else "closed"}")
                appendLine("  fullscr : ${if (previewMaximized) "yes" else "no"}")
            } else {
                appendLine("preview   : closed")
            }
            appendLine("header    : ${if (showHeader) "shown" else "hidden"}")
            appendLine("ai chat   : ${if (showAi) "open" else "closed"}")
            appendLine("version   : ${com.gratux.BuildConfig.VERSION_NAME}")
        }
        val out = java.io.File(context.filesDir, ".gratux_status")
        val tmp = java.io.File(context.filesDir, ".gratux_status.tmp")
        runCatching {
            tmp.writeText(text)
            if (!tmp.renameTo(out)) {
                out.writeText(text)
                tmp.delete()
            }
        }
    }

    /**
     * `gratux <command> [argument]` for everything that is not a preview, chat, permission or
     * file request: explorer, terminal, extensions, packages, git, palette, lsp, header, save,
     * run, undo, redo, hover, definition, goto, notify, status.
     */
    fun handleIdeCommand(line: String) {
        val (cmd, arg) = splitCommand(line)
        // "open"/"show"/"on" -> true, "close"/"hide"/"off" -> false, anything else toggles.
        fun wanted(current: Boolean): Boolean = when (arg.lowercase()) {
            "open", "show", "on" -> true
            "close", "hide", "off" -> false
            else -> !current
        }
        when (cmd) {
            "explorer" -> showExplorer = wanted(showExplorer)
            "terminal" -> {
                val sub = arg.substringBefore(' ').lowercase()
                val rest = arg.substringAfter(' ', "").trim()
                when (sub) {
                    "", "open", "show" -> showTerminal = true
                    "close", "hide" -> showTerminal = false
                    "toggle" -> showTerminal = !showTerminal
                    "new" -> addTerminal()
                    "run", "exec" -> {
                        if (rest.isBlank()) {
                            message = "Command required: gratux terminal run <command>"
                        } else {
                            showTerminal = true
                            val session = terminals[activeTerminal.coerceIn(0, terminals.lastIndex)]
                            if (!session.isRunning.value) session.start(workspace.root)
                            session.execute(rest)
                        }
                    }
                    else -> message = "Unknown terminal command: $sub"
                }
            }
            "extensions" -> showExtensions = true
            "packages" -> showPackages = true
            "git" -> showGit = true
            "palette" -> showCommandPalette = true
            "lsp" -> showExtensions = true
            "header" -> setHeaderVisible(wanted(showHeader))
            "save" -> saveFile()
            "run" -> runCurrent()
            "undo" -> EditorBridge.undo()
            "redo" -> EditorBridge.redo()
            "hover" -> showHover()
            "definition" -> goToDefinition()
            "goto" -> {
                val position = parseLineColumn(arg)
                if (position == null) {
                    message = "Usage: gratux goto <line[:col]>"
                } else {
                    EditorBridge.eval("GxEditor.revealLine(${position.first}, ${position.second})")
                }
            }
            "notify" -> message = arg.ifBlank { "(empty message)" }
            "status" -> writeStatus()
            else -> message = "Unknown command: $cmd"
        }
    }

    val onOpenRequest by rememberUpdatedState<(String) -> Unit> { handleOpenRequest(it) }
    val onIdeCommand by rememberUpdatedState<(String) -> Unit> { handleIdeCommand(it) }
    val onPreviewCommand by rememberUpdatedState<(String) -> Unit> { handlePreviewCommand(it) }
    val onChatCommand by rememberUpdatedState<(String) -> Unit> { handleChatCommand(it) }
    val onPermissionRequest by rememberUpdatedState<(String) -> Unit> { handlePermissionRequest(it) }
    val onFileRequest by rememberUpdatedState<(String) -> Unit> { handleFileRequest(it) }

    LaunchedEffect(Unit) {
        val filesDir = context.filesDir
        /**
         * Reads and removes one request file, then hands its text to [handle]. A failing
         * handler must never end this loop: every later command would be silently ignored.
         */
        fun consume(name: String, trim: Boolean, handle: (String) -> Unit) {
            val file = java.io.File(filesDir, name)
            if (!file.exists()) return
            val text = runCatching { file.readText() }.getOrNull()
            file.delete()
            if (text.isNullOrBlank()) return
            runCatching { handle(if (trim) text.trim() else text) }
                .onFailure { message = "gratux: ${it.message ?: it.javaClass.simpleName}" }
        }

        while (isActive) {
            // `gratux preview ...`, `gratux chat ...`, `gratux permission ...`, `gratux file ...`
            consume(".preview_request", trim = true) { onPreviewCommand(it) }
            consume(".chat_request", trim = true) { onChatCommand(it) }
            consume(".permission_request", trim = true) { onPermissionRequest(it) }
            consume(".file_request", trim = true) { onFileRequest(it) }
            // `gratux explorer|terminal|extensions|git|save|run|status ...`
            consume(".gratux_request", trim = true) { onIdeCommand(it) }
            // `code <paths...>`; tab separated lines, so the text is passed on as it is.
            consume(".open_request", trim = false) { onOpenRequest(it) }

            kotlinx.coroutines.delay(500)
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF1E1E1E))) {
        // Keeps the extension host WebView attached (1x1, invisible) so the JS
        // engine is never throttled while the IDE is in the foreground.
        AndroidView(
            factory = { ctx -> android.widget.FrameLayout(ctx).apply { alpha = 0f } },
            update = { container -> extensionRuntime.attachHostView(container) },
            modifier = Modifier.size(1.dp),
        )
        val narrow = maxWidth < 640.dp
        // The window is not edge-to-edge and uses adjustResize, so the soft keyboard
        // never shows up in WindowInsets: the whole window just gets shorter. Remember
        // the tallest height seen for this screen size and treat a big shortfall
        // (>=120dp, no keyboard is smaller) as "keyboard is open".
        val screenHeightDp = LocalConfiguration.current.screenHeightDp
        val tallestHeight = remember(screenHeightDp) { floatArrayOf(0f) }
        if (maxHeight.value > tallestHeight[0]) tallestHeight[0] = maxHeight.value
        val imeVisible = tallestHeight[0] - maxHeight.value >= 120f
        // Normal drag limit for the docked terminal. Full screen ignores this entirely.
        val maxTerminalHeight = (maxHeight - 100.dp).value.coerceAtLeast(200f)
        val effectiveTerminalHeight = terminalHeight.coerceIn(100f, maxTerminalHeight)
        // Preview panel height limits.
        val maxPreviewHeight = (maxHeight - 100.dp).value.coerceAtLeast(200f)
        val effectivePreviewHeight = previewHeight.coerceIn(100f, maxPreviewHeight)
        // Explorer width limits: keep some room for the editor.
        val maxExplorerWidth = (maxWidth.value - (if (narrow) 56f else 200f)).coerceAtLeast(MIN_EXPLORER_DP)
        val explorerDp = explorerWidth.coerceIn(MIN_EXPLORER_DP, maxExplorerWidth)

        // Landscape: the preview sits to the right of the editor so the page and the code can
        // be seen (and edited) at the same time. Portrait keeps the stacked layout. Full
        // screen (terminal or preview) always uses the stacked layout.
        val landscape = maxWidth > maxHeight && maxWidth >= 560.dp
        val sideBySide = landscape && showPreview && !maximized
        val explorerTaken = if (showExplorer && !narrow && !maximized) explorerDp + 10f else 0f
        val maxPreviewWidth = (maxWidth.value - explorerTaken - 10f - MIN_EDITOR_WIDTH_DP)
            .coerceAtLeast(MIN_PREVIEW_WIDTH_DP)
        val effectivePreviewWidth = (if (previewWidth > 0f) previewWidth else maxWidth.value * 0.45f)
            .coerceIn(MIN_PREVIEW_WIDTH_DP, maxPreviewWidth)

        // [0] = height when the drag began, [1] = accumulated delta in dp.
        val terminalDrag = remember { floatArrayOf(0f, 0f) }
        val previewDrag = remember { floatArrayOf(0f, 0f) }
        fun startTerminalDrag() {
            terminalDrag[0] = effectiveTerminalHeight
            terminalDrag[1] = 0f
            terminalMaximized = false
        }
        fun resizeTerminal(deltaDp: Float) {
            terminalDrag[1] += deltaDp
            terminalHeight = (terminalDrag[0] + terminalDrag[1]).coerceIn(100f, maxTerminalHeight)
        }
        fun startPreviewDrag() {
            previewDrag[0] = effectivePreviewHeight
            previewDrag[1] = 0f
            previewMaximized = false
        }
        fun resizePreview(deltaDp: Float) {
            previewDrag[1] += deltaDp
            previewHeight = (previewDrag[0] + previewDrag[1]).coerceIn(100f, maxPreviewHeight)
        }
        fun resizeExplorer(deltaDp: Float) {
            explorerWidth = (explorerDp + deltaDp).coerceIn(MIN_EXPLORER_DP, maxExplorerWidth)
        }
        // The divider sits on the left edge of the docked preview: dragging it right makes the
        // preview narrower, dragging it left makes it wider.
        fun resizePreviewWidth(deltaDp: Float) {
            previewWidth = (effectivePreviewWidth - deltaDp).coerceIn(MIN_PREVIEW_WIDTH_DP, maxPreviewWidth)
        }

        Column(Modifier.fillMaxSize()) {
            // In terminal full-screen the whole IDE chrome goes away so the terminal can use
            // the entire screen, above the editor's header too.
            if (!maximized) {
                if (showHeader) {
                    TopToolbar(
                        title = if (editor.dirty) "${editor.title} *" else editor.title,
                        onToggleExplorer = { showExplorer = !showExplorer },
                        onSave = { saveFile() },
                        onUndo = { EditorBridge.undo() },
                        onRedo = { EditorBridge.redo() },
                        onRun = { runCurrent() },
                        onExtensions = { showExtensions = true },
                        onPackages = { showPackages = true },
                        onGit = { showGit = true },
                        onAi = { showAi = true },
                        onCommandPalette = { showCommandPalette = true },
                        onToggleTerminal = { showTerminal = !showTerminal },
                        onTogglePreview = { togglePreview() },
                        previewActive = showPreview,
                        onHideHeader = { setHeaderVisible(false) },
                        compact = narrow,
                    )
                } else {
                    // Thin strip that brings the header back.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(16.dp)
                            .background(Color(0xFF3C3C3C))
                            .clickable { setHeaderVisible(true) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = "Show header",
                            tint = Color(0xFFBBBBBB),
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (showExplorer && !narrow && !maximized) {
                    FileExplorerPanel(
                        workspace = workspace,
                        root = root,
                        onNavigateUp = { root.parentFile?.let { setRoot(it) } },
                        selected = editor.file,
                        onOpen = { file -> openFile(file) },
                        onOpenInEditor = { file -> openInEditor(file) },
                        onPreview = { file -> previewWithOpener(file) },
                        openerTitle = { file -> fileOpeners.find(file)?.title },
                        onChanged = {},
                        onChangeRoot = { showRootPicker = true },
                        onSetRoot = { setRoot(it) },
                        onOpenInTerminal = { dir ->
                            if (!showTerminal) showTerminal = true
                            terminal.execute("cd ${Shell.quote(dir.absolutePath)}")
                        },
                        modifier = Modifier.width(explorerDp.dp).fillMaxHeight(),
                    )
                    PaneDivider(
                        onDrag = { resizeExplorer(it) },
                        onDragEnd = { saveExplorerWidth() },
                    )
                }

                Column(Modifier.weight(1f).fillMaxHeight()) {
                    // Tabs of the open files; hidden in full screen with the rest of the chrome.
                    if (!maximized && openTabs.isNotEmpty()) {
                        EditorTabBar(
                            tabs = openTabs,
                            active = editor.file,
                            activeDirty = editor.dirty,
                            onSelect = { file ->
                                if (file.isFile) openInEditor(file) else {
                                    openTabs.removeAll { it.path == file.path }
                                    message = "File no longer exists: ${file.name}"
                                }
                            },
                            onClose = { closeTab(it) },
                        )
                    }
                    EditorPanel(
                        editor = editor,
                        // Keep the editor mounted but collapse it in full-screen mode.
                        modifier = if (maximized) {
                            Modifier.fillMaxWidth().height(0.dp)
                        } else {
                            Modifier.weight(1f).fillMaxWidth()
                        },
                        onSave = { saveFile() },
                        extensions = extensions,
                        extensionRuntime = extensionRuntime,
                        lsp = lsp,
                        ai = aiCompletion,
                        serversRevision = extensionUi.extensionsRevision + lspRevision,
                        onSetupServer = { serverId -> setupLanguageServer(serverId) },
                        onSelectionChanged = { json -> extensionRuntime.onSelectionChanged(json) },
                        onExplainDiagnostic = { prompt -> aiQuick(prompt, agent = false) },
                    )
                    if (showTerminal) {
                        // The panel's own thin header row is the drag handle, tab bar and
                        // toolbar all in one, so there is no separate handle row any more.
                        TermuxTerminalPanel(
                            sessions = terminals,
                            activeIndex = activeTerminal.coerceIn(0, terminals.lastIndex),
                            onSelect = { activeTerminal = it },
                            onAdd = { addTerminal() },
                            onClose = { closeTerminal(it) },
                            onDragStart = { startTerminalDrag() },
                            onResize = { resizeTerminal(it) },
                            maximized = maximized,
                            onToggleMaximize = { terminalMaximized = !terminalMaximized },
                            modifier = if (maximized) {
                                Modifier.weight(1f).fillMaxWidth()
                            } else {
                                Modifier.height(effectiveTerminalHeight.dp).fillMaxWidth()
                            },
                        )
                    }
                    // Portrait (or full screen): the preview is stacked below the editor.
                    if (showPreview && !sideBySide) {
                        PreviewPanel(
                            url = previewUrl ?: "http://localhost:3000",
                            staticServer = staticServer,
                            workspace = workspace,
                            onClose = { closePreview() },
                            scope = scope,
                            onDragStart = { startPreviewDrag() },
                            onResize = { resizePreview(it) },
                            onFullScreen = { previewMaximized = it },
                            isFullScreen = previewMaximized,
                            autoDetect = previewAuto,
                            reloadKey = previewReload,
                            control = previewControl,
                            modifier = if (previewMaximized) {
                                Modifier.weight(1f).fillMaxWidth()
                            } else {
                                Modifier.height(effectivePreviewHeight.dp).fillMaxWidth()
                            },
                        )
                    }
                }

                // Landscape: the preview is docked to the right of the editor column.
                if (showPreview && sideBySide) {
                    PaneDivider(
                        onDrag = { resizePreviewWidth(it) },
                        onDragEnd = { savePreviewWidth() },
                    )
                    PreviewPanel(
                        url = previewUrl ?: "http://localhost:3000",
                        staticServer = staticServer,
                        workspace = workspace,
                        onClose = { closePreview() },
                        scope = scope,
                        onFullScreen = { previewMaximized = it },
                        isFullScreen = false,
                        autoDetect = previewAuto,
                        reloadKey = previewReload,
                        sideDocked = true,
                        control = previewControl,
                        modifier = Modifier.width(effectivePreviewWidth.dp).fillMaxHeight(),
                    )
                }
            }

            // Hide the status bar while the keyboard is up: on a phone it only eats space.
            if (!maximized && !imeVisible) {
                ExtensionStatusBarRow(extensionUi) { command -> extensionRuntime.runCommand(command) }
                StatusBar(editor = editor, arch = env.arch, terminalVisible = showTerminal)
            }
        }

        if (showExplorer && narrow && !maximized) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
                    .clickable { showExplorer = false },
            )
            Row(Modifier.fillMaxHeight()) {
                FileExplorerPanel(
                    workspace = workspace,
                    root = root,
                    onNavigateUp = { root.parentFile?.let { setRoot(it) } },
                    selected = editor.file,
                    onOpen = { file ->
                        openFile(file)
                        showExplorer = false
                    },
                    onOpenInEditor = { file ->
                        openInEditor(file)
                        showExplorer = false
                    },
                    onPreview = { file ->
                        previewWithOpener(file)
                        showExplorer = false
                    },
                    openerTitle = { file -> fileOpeners.find(file)?.title },
                    onChanged = {},
                    onChangeRoot = { showRootPicker = true },
                    onSetRoot = { setRoot(it); showExplorer = false },
                    onOpenInTerminal = { dir ->
                        showTerminal = true
                        terminal.execute("cd ${Shell.quote(dir.absolutePath)}")
                    },
                    modifier = Modifier.width(explorerDp.dp).fillMaxHeight(),
                )
                PaneDivider(
                    onDrag = { resizeExplorer(it) },
                    onDragEnd = { saveExplorerWidth() },
                )
            }
        }

        if (showPackages) {
            PackageManagerScreen(env = env, onClose = { showPackages = false })
        }
        if (showGit) {
            GitPanel(env = env, workingDir = editor.file?.parentFile ?: workspace.root, onClose = { showGit = false })
        }
        if (showExtensions) {
            ExtensionsScreen(
                registry = extensionRegistry,
                installer = extensionInstaller,
                store = extensionStore,
                paths = extensionPaths,
                runtime = extensionRuntime,
                languageExtensions = languageExtensions,
                lsp = lsp,
                onClose = { showExtensions = false },
            )
        }
        if (showLanguageServers) {
            LanguageServersScreen(
                env = env,
                manager = lsp,
                languageExtensions = languageExtensions,
                runtime = extensionRuntime,
                initialInstall = pendingLspSetup,
                onClose = {
                    pendingLspSetup = null
                    showLanguageServers = false
                    lspRevision++
                },
            )
        }
        if (showAi) {
            // The chat stays in memory while hidden, so a running agent keeps going.
            AiPanel(
                chat = aiChat,
                settings = aiSettings,
                onOpenSettings = { showAiSettings = true },
                onClose = { showAi = false },
            )
        }
        if (showAiSettings) {
            AiSettingsScreen(settings = aiSettings, onClose = { showAiSettings = false })
        }
        if (showCommandPalette) {
            @Suppress("UNUSED_VARIABLE") val platformRevision = extensionUi.extensionsRevision
            // Extension commands are collected defensively: a broken extension or manifest must
            // never stop the palette itself from opening.
            val platformCommands: List<Pair<String, () -> Unit>> = runCatching {
                extensionRuntime.paletteCommands().map { cmd ->
                    val label = (cmd.category.takeIf { it.isNotBlank() }?.let { "$it: " } ?: "") + cmd.title
                    val action: () -> Unit = { extensionRuntime.runCommand(cmd.id) }
                    label to action
                }
            }.getOrDefault(emptyList())
            val platformViews: List<Pair<String, () -> Unit>> = runCatching {
                extensionUi.views.toList().map { view ->
                    val action: () -> Unit = { extensionRuntime.openView(view.viewId) }
                    "View: ${view.title}" to action
                }
            }.getOrDefault(emptyList())
            CommandPalette(
                onDismiss = { showCommandPalette = false },
                commands = listOf<Pair<String, () -> Unit>>(
                    "Save file" to { saveFile() },
                    "Close tab" to { editor.file?.let { closeTab(it) } },
                    "Run current file" to { runCurrent() },
                    "Open preview" to { openPreview() },
                    "Close preview" to { closePreview() },
                    "Toggle explorer" to { showExplorer = !showExplorer },
                    "Toggle terminal" to { showTerminal = !showTerminal },
                    "Toggle preview" to { togglePreview() },
                    "New terminal" to { addTerminal() },
                    "Open folder as workspace" to { showRootPicker = true },
                    "Open package manager" to { showPackages = true },
                    "Open source control" to { showGit = true },
                    "Open extensions" to { showExtensions = true },
                    "Editor: Show hover" to { showHover() },
                    "Editor: Go to definition" to { goToDefinition() },
                ),
                searchableCommands = platformCommands + platformViews,
            )
        }

        if (showRootPicker) {
            var customPath by remember { mutableStateOf(root.absolutePath) }
            AlertDialog(
                onDismissRequest = { showRootPicker = false },
                title = { Text("Open folder") },
                text = {
                    Column {
                        Text("Quick roots", fontSize = 12.sp, color = Color(0xFF858585))
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                "Workspace" to env.workspace,
                                "Home" to env.home,
                                "Storage" to java.io.File("/storage/emulated/0"),
                            ).forEach { (label, dir) ->
                                OutlinedButton(onClick = { openRoot(dir) }) {
                                    Text(label, fontSize = 11.sp)
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        TextButton(onClick = {
                            showRootPicker = false
                            folderPicker.launch(null)
                        }) { Text("Browse folders…") }
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = customPath,
                            onValueChange = { customPath = it },
                            label = { Text("Custom path") },
                            singleLine = true,
                            textStyle = TextStyle(color = Color(0xFFD4D4D4), fontSize = 12.sp),
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { openRoot(java.io.File(customPath.trim())) }) { Text("Open") }
                },
                dismissButton = { TextButton(onClick = { showRootPicker = false }) { Text("Cancel") } },
            )
        }

        if (showStorageAccessPrompt) {
            AlertDialog(
                onDismissRequest = { showStorageAccessPrompt = false; pendingStorageRoot = null },
                title = { Text("Allow shared storage access?") },
                text = {
                    Text(
                        "Gratux needs Android's 'All files access' only to open this shared-storage workspace. " +
                            "You can cancel and choose a single folder instead.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showStorageAccessPrompt = false
                        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = Uri.parse("package:${context.packageName}")
                        }
                        settingsLauncher.launch(intent)
                    }) { Text("Continue") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showStorageAccessPrompt = false
                        pendingStorageRoot = null
                        folderPicker.launch(null)
                    }) { Text("Choose folder") }
                },
            )
        }

        Column(
            Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            extensionUi.toasts.toList().takeLast(2).forEach { toast ->
                LaunchedEffect(toast) {
                    kotlinx.coroutines.delay(4000)
                    extensionUi.toasts.remove(toast)
                }
                Surface(
                    color = Color(0xFF3C3C3C),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                ) {
                    Text(
                        toast,
                        color = Color(0xFFD4D4D4),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        }

        ExtensionDialogHost(extensionUi, extensionRuntime)

        extensionUi.activeOutputId?.let { outputId ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
                    .clickable { extensionUi.activeOutputId = null },
            )
            ExtensionOutputPanel(
                extensionUi,
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.45f),
            )
        }

        val activeViewId = extensionUi.activeViewId
        if (activeViewId != null) {
            // Extension views (HTML/PDF/video) are full-window and live in their own
            // Dialog window. An inline Compose overlay shared the window with the editor,
            // the soft keyboard and the 1x1 extension-host WebView; on Android the
            // WebView's video surface and touch input could end up behind those layers.
            // A dedicated window gives the embedded Chromium view a real size and a
            // single close/back path, so previews and native video controls behave like
            // a normal embedded browser.
            Dialog(
                onDismissRequest = { extensionRuntime.closeView(activeViewId) },
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    dismissOnClickOutside = false,
                    dismissOnBackPress = true,
                    decorFitsSystemWindows = true,
                ),
            ) {
                // A different view id must get a fresh WebView: keying the panel makes
                // Compose dispose the old AndroidView (onRelease -> destroy) instead of
                // reusing it. Dialog content is already laid out in its own window.
                key(activeViewId) {
                    ExtensionViewPanel(
                        extensionUi,
                        extensionRuntime,
                        modifier = Modifier.fillMaxSize(),
                        fileServer = workspaceFiles,
                    )
                }
            }
        }

        hoverText?.let { text ->
            AlertDialog(
                onDismissRequest = { hoverText = null },
                title = { Text("Hover") },
                text = {
                    Box(
                        Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { hoverText = null }) { Text("Close") }
                },
            )
        }

        if (definitions.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { definitions = emptyList() },
                title = { Text("Definitions") },
                text = {
                    Column(
                        Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        definitions.forEach { (path, line, column) ->
                            TextButton(onClick = {
                                definitions = emptyList()
                                val target = java.io.File(path)
                                if (target.isFile) {
                                    openInEditor(target)
                                    scope.launch {
                                        kotlinx.coroutines.delay(220)
                                        EditorBridge.eval(
                                            "GxEditor.revealLine(${line.coerceAtLeast(1)}, ${column.coerceAtLeast(1)})",
                                        )
                                    }
                                } else {
                                    message = "Definition file not found: $path"
                                }
                            }) {
                                Text(
                                    "${java.io.File(path).name}:$line:$column",
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { definitions = emptyList() }) { Text("Cancel") }
                },
            )
        }

        message?.let {
            LaunchedEffect(it) {
                kotlinx.coroutines.delay(2600)
                message = null
            }
            Surface(
                color = Color(0xFF333333),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 36.dp),
            ) {
                Text(it, color = Color(0xFFD4D4D4), fontSize = 12.sp, modifier = Modifier.padding(10.dp))
            }
        }
    }
}

/** Best-effort conversion of a SAF tree URI into a filesystem path. */
private fun resolveTreePath(context: android.content.Context, uri: Uri): String? {
    val docId = android.provider.DocumentsContract.getTreeDocumentId(uri)
        ?: return null
    val parts = docId.split(":")
    if (parts.size < 2) return null
    val root = parts[0]
    val path = parts[1].trimStart('/')
    return when (root) {
        "primary" -> "/storage/emulated/0/$path"
        "home" -> "/storage/emulated/0/$path"
        else -> {
            val storageRoot = "/storage/$root"
            if (java.io.File(storageRoot).exists()) "$storageRoot/$path" else null
        }
    }
}

private fun requiresAllFilesAccess(dir: java.io.File, context: android.content.Context): Boolean {
    val path = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
    val appExternalPath = context.getExternalFilesDir(null)?.let {
        runCatching { it.canonicalPath }.getOrNull()
    }
    if (appExternalPath != null &&
        (path == appExternalPath || path.startsWith(appExternalPath + java.io.File.separator))
    ) return false
    return path == "/storage" || path.startsWith("/storage/")
}

/** Thin vertical handle between two panes. Drag left/right to resize the pane before it. */
@Composable
private fun PaneDivider(onDrag: (Float) -> Unit, onDragEnd: () -> Unit) {
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnEnd by rememberUpdatedState(onDragEnd)
    Box(
        Modifier
            .width(10.dp)
            .fillMaxHeight()
            .background(Color(0xFF2B2B2B))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = { currentOnEnd() },
                    onDragCancel = { currentOnEnd() },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        currentOnDrag(dragAmount.toDp().value)
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 3.dp, height = 32.dp)
                .background(Color(0xFF6B6B6B), RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun TopToolbar(
    title: String,
    onToggleExplorer: () -> Unit,
    onSave: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onRun: () -> Unit,
    onExtensions: () -> Unit,
    onPackages: () -> Unit,
    onGit: () -> Unit,
    onAi: () -> Unit,
    onCommandPalette: () -> Unit,
    onToggleTerminal: () -> Unit,
    onTogglePreview: () -> Unit,
    onHideHeader: () -> Unit,
    previewActive: Boolean = false,
    compact: Boolean = false,
) {
    val iconSize = if (compact) 34.dp else 38.dp
    Surface(color = Color(0xFF3C3C3C)) {
        Row(
            Modifier.fillMaxWidth().height(42.dp).padding(horizontal = if (compact) 2.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onToggleExplorer, modifier = Modifier.size(iconSize)) {
                Icon(Icons.Filled.Menu, contentDescription = "Explorer", tint = Color.White)
            }
            Text(
                title,
                color = Color(0xFFD4D4D4),
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
            IconButton(onClick = onExtensions, modifier = Modifier.size(iconSize)) {
                Icon(Icons.Filled.Extension, contentDescription = "Extensions", tint = Color(0xFF9CDCFE))
            }
            // A phone cannot fit every action once Undo/Redo are included; scroll the
            // actions instead of clipping them (the title keeps one third of the width).
            Row(
                Modifier
                    .weight(if (compact) 2f else 3f)
                    .fillMaxHeight()
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onSave, modifier = Modifier.size(iconSize)) {
                    Icon(Icons.Filled.Save, contentDescription = "Save", tint = Color.White)
                }
                IconButton(onClick = onUndo, modifier = Modifier.size(iconSize)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "Undo",
                        tint = Color(0xFFBBBBBB),
                    )
                }
                IconButton(onClick = onRedo, modifier = Modifier.size(iconSize)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "Redo",
                        tint = Color(0xFFBBBBBB),
                    )
                }
                IconButton(onClick = onRun, modifier = Modifier.size(iconSize)) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Run", tint = Color(0xFF4CAF50))
                }
                if (!compact) {
                    IconButton(onClick = onPackages, modifier = Modifier.size(iconSize)) {
                        Icon(Icons.Filled.Inventory2, contentDescription = "Packages", tint = Color(0xFF9CDCFE))
                    }
                    IconButton(onClick = onGit, modifier = Modifier.size(iconSize)) {
                        Icon(Icons.Filled.Source, contentDescription = "Git", tint = Color(0xFF9CDCFE))
                    }
                }
                IconButton(onClick = onAi, modifier = Modifier.size(iconSize)) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = "AI assistant", tint = Color(0xFFC586C0))
                }
                IconButton(onClick = onCommandPalette, modifier = Modifier.size(iconSize)) {
                    Icon(Icons.Filled.Search, contentDescription = "Command palette", tint = Color.White)
                }
                IconButton(onClick = onToggleTerminal, modifier = Modifier.size(iconSize)) {
                    Icon(Icons.Filled.Terminal, contentDescription = "Terminal", tint = Color.White)
                }
                // Toggle: tap once to open the preview, tap again to close it.
                IconButton(
                    onClick = onTogglePreview,
                    modifier = Modifier
                        .size(iconSize)
                        .background(
                            if (previewActive) Color(0xFF094771) else Color.Transparent,
                            RoundedCornerShape(6.dp),
                        ),
                ) {
                    Icon(
                        Icons.Filled.RemoveRedEye,
                        contentDescription = if (previewActive) "Close preview" else "Preview",
                        tint = Color(0xFF4FC1FF),
                    )
                }
                IconButton(onClick = onHideHeader, modifier = Modifier.size(iconSize)) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Hide header", tint = Color(0xFFBBBBBB))
                }
            }
        }
    }
}

/**
 * Compact text style for the status bar. An explicit [lineHeight] matters: without it
 * the text inherits Material3's bodyLarge line height (24sp), which is taller than this
 * 16dp bar and pushes the digits visibly down. [includeFontPadding] off drops the extra
 * font padding above the glyphs, so 9sp text sits in the middle of the bar.
 */
private val statusTextStyle = TextStyle(
    fontSize = 9.sp,
    lineHeight = 10.sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

@Composable
private fun StatusBar(editor: EditorState, arch: String, terminalVisible: Boolean) {
    Surface(color = Color(0xFF007ACC)) {
        Row(
            Modifier.fillMaxWidth().height(16.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                editor.path, color = Color.White, style = statusTextStyle, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Text("Ln ${editor.lineCount}", color = Color.White, style = statusTextStyle)
            Spacer(Modifier.width(8.dp))
            Text(arch, color = Color.White, style = statusTextStyle)
            Spacer(Modifier.width(8.dp))
            Text(if (terminalVisible) "TERM" else "IDE", color = Color.White, style = statusTextStyle)
            Spacer(Modifier.width(8.dp))
            // Visible so a bug report can state the exact build without hunting through Settings.
            Text("v${com.gratux.BuildConfig.VERSION_NAME}", color = Color.White, style = statusTextStyle)
        }
    }
}
