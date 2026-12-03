package com.gratux.extensions

/**
 * The permission vocabulary of the Gratux Native extension platform.
 *
 * An extension *declares* permissions in `gratux.json`. Whether they are
 * *granted* is stored separately (see [InstalledExtension.grantedPermissions]):
 * low-risk permissions are granted at install, sensitive permissions are
 * requested by the runtime when the extension first uses the related API.
 */
object Permissions {
    // Editor
    const val EDITOR_READ = "editor.read"
    const val EDITOR_WRITE = "editor.write"
    const val EDITOR_DECORATIONS = "editor.decorations"

    // Terminal
    const val TERMINAL_EXECUTE = "terminal.execute"
    const val TERMINAL_READ = "terminal.read"

    // Files / workspace
    const val FILESYSTEM_READ = "filesystem.read"
    const val FILESYSTEM_WRITE = "filesystem.write"

    /** Needed to touch paths outside the workspace / app home / prefix. */
    const val FILESYSTEM_UNRESTRICTED = "filesystem.unrestricted"
    const val WORKSPACE_READ = "workspace.read"
    const val WORKSPACE_WRITE = "workspace.write"

    // Network
    const val NETWORK_REQUEST = "network.request"
    const val NETWORK_WEBSOCKET = "network.websocket"

    // UI
    const val UI_PANEL = "ui.panel"
    const val UI_SIDEBAR = "ui.sidebar"
    const val UI_STATUS_BAR = "ui.statusbar"
    const val UI_NOTIFICATIONS = "ui.notifications"

    // Android
    const val ANDROID_NOTIFICATIONS = "android.notifications"
    const val ANDROID_DOCUMENTS = "android.documents"
    const val ANDROID_CLIPBOARD = "android.clipboard"
    const val ANDROID_SHARE = "android.share"
    const val ANDROID_OPEN_URL = "android.openUrl"

    // Platform services
    const val AI_REQUEST = "ai.request"
    const val CONFIG_WRITE = "config.write"
    const val STORAGE_SECRET = "storage.secret"
    const val COMMANDS_REGISTER = "commands.register"
    const val LANGUAGES_REGISTER = "languages.register"
    const val LSP_REGISTER = "lsp.register"

    data class Spec(val id: String, val label: String, val description: String, val dangerous: Boolean)

    val all: List<Spec> = listOf(
        Spec(EDITOR_READ, "Read the editor", "Read the active document, selections and cursor.", false),
        Spec(EDITOR_WRITE, "Modify the editor", "Insert, replace and save text in the active document.", true),
        Spec(EDITOR_DECORATIONS, "Decorate the editor", "Paint line highlights and diagnostics.", false),
        Spec(TERMINAL_EXECUTE, "Run terminal commands", "Create terminals, send input and execute shell commands.", true),
        Spec(TERMINAL_READ, "Read terminal output", "Read the visible terminal transcript.", true),
        Spec(FILESYSTEM_READ, "Read files", "Read files inside the workspace and the Gratux home.", true),
        Spec(FILESYSTEM_WRITE, "Write files", "Create, modify, rename and delete files in the workspace.", true),
        Spec(FILESYSTEM_UNRESTRICTED, "Unrestricted filesystem", "Access paths outside the workspace and the Gratux home.", true),
        Spec(WORKSPACE_READ, "Read workspace information", "Workspace root, folders and file listings.", true),
        Spec(WORKSPACE_WRITE, "Change the workspace", "Switch workspace roots, save files and watch folders.", true),
        Spec(NETWORK_REQUEST, "Network requests", "Perform HTTP requests from the extension.", true),
        Spec(NETWORK_WEBSOCKET, "WebSocket connections", "Open WebSocket connections.", true),
        Spec(UI_PANEL, "Panel views", "Contribute views to the bottom panel.", false),
        Spec(UI_SIDEBAR, "Sidebar views", "Contribute views to the sidebar.", false),
        Spec(UI_STATUS_BAR, "Status bar items", "Add items to the status bar.", false),
        Spec(UI_NOTIFICATIONS, "Notifications", "Show messages, quick picks and input boxes.", false),
        Spec(ANDROID_NOTIFICATIONS, "Android notifications", "Post system notifications.", true),
        Spec(ANDROID_DOCUMENTS, "Document picker", "Open the Android document picker and read/write the result.", true),
        Spec(ANDROID_CLIPBOARD, "Clipboard", "Read and write the system clipboard.", true),
        Spec(ANDROID_SHARE, "Share sheet", "Share text or files through Android intents.", true),
        Spec(ANDROID_OPEN_URL, "Open links", "Open HTTP(S) links in the browser.", false),
        Spec(AI_REQUEST, "AI requests", "Send prompts to the configured AI providers.", true),
        Spec(CONFIG_WRITE, "Change settings", "Write extension and workspace settings.", true),
        Spec(STORAGE_SECRET, "Secure storage", "Store secrets in the Android Keystore.", true),
        Spec(COMMANDS_REGISTER, "Register commands", "Add commands to the command palette.", false),
        Spec(LANGUAGES_REGISTER, "Register languages", "Contribute languages and language features.", false),
        Spec(LSP_REGISTER, "Register language servers", "Register and start LSP servers in the Gratux prefix.", true),
    )

    val byId: Map<String, Spec> = all.associateBy { it.id }

    fun isKnown(id: String): Boolean = byId.containsKey(id)

    fun label(id: String): String = byId[id]?.label ?: id

    fun dangerOf(id: String): Boolean = byId[id]?.dangerous ?: true

    fun initialGrants(declared: Collection<String>): Set<String> =
        declared.filterNot(::dangerOf).toSet()
}
