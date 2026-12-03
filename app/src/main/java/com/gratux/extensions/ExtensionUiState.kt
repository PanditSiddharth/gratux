package com.gratux.extensions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred

/** A message box / notification requested by an extension. */
data class ExtensionMessage(
    val id: Long,
    val extensionId: String,
    val severity: String,
    val message: String,
    val detail: String,
    val items: List<String>,
    val modal: Boolean,
) {
    val answer = CompletableDeferred<Int>()
}

data class ExtensionQuickPickItem(val label: String, val description: String, val detail: String, val picked: Boolean)

data class ExtensionQuickPick(
    val id: Long,
    val extensionId: String,
    val title: String,
    val placeholder: String,
    val canPickMany: Boolean,
    val items: List<ExtensionQuickPickItem>,
) {
    val answer = CompletableDeferred<List<Int>>()
}

data class ExtensionInputBox(
    val id: Long,
    val extensionId: String,
    val title: String,
    val prompt: String,
    val placeholder: String,
    val value: String,
    val password: Boolean,
) {
    val answer = CompletableDeferred<String?>()
}

data class ExtensionProgress(
    val id: String,
    val extensionId: String,
    val title: String,
    val cancellable: Boolean,
    var message: String = "",
    var increment: Int = 0,
)

data class ExtensionStatusItem(
    val key: String,
    val extensionId: String,
    val id: String,
    val text: String,
    val tooltip: String,
    val command: String,
    val alignment: Int,
    val priority: Int,
    val visible: Boolean,
)

data class ExtensionOutputChannel(
    val id: String,
    val extensionId: String,
    val name: String,
    val lines: StringBuilder = StringBuilder(),
)

data class ExtensionViewInstance(
    val viewId: String,
    val extensionId: String,
    val title: String,
    val location: String,
    val icon: String,
)

data class ExtensionLogEntry(
    val time: Long,
    val extensionId: String,
    val level: String,
    val message: String,
)

data class PickedDocumentInfo(val uri: String, val name: String, val size: Long, val mimeType: String)

data class DocumentPickRequest(
    val id: Long,
    val extensionId: String,
    val mimeType: String,
    val multiple: Boolean,
) {
    val answer = CompletableDeferred<List<PickedDocumentInfo>>()
}

data class ExtensionPermissionRequest(
    val id: Long,
    val extensionId: String,
    val extensionName: String,
    val permission: String,
    val label: String,
    val description: String,
) {
    val answer = CompletableDeferred<Boolean>()
}

data class AndroidPermissionRequest(
    val id: Long,
    val permission: String,
) {
    val answer = CompletableDeferred<Boolean>()
}

data class ExtensionProblem(
    val uri: String,
    val severity: Int,
    val message: String,
    val line: Int,
    val column: Int,
    val source: String,
)

/**
 * Compose-observable state for everything the extension platform contributes to
 * the UI. The runtime writes into it from the main thread; the IDE renders it.
 */
class ExtensionUiState {

    val messages = mutableStateListOf<ExtensionMessage>()
    val quickPicks = mutableStateListOf<ExtensionQuickPick>()
    val inputBoxes = mutableStateListOf<ExtensionInputBox>()
    val progress = mutableStateMapOf<String, ExtensionProgress>()
    val statusItems = mutableStateMapOf<String, ExtensionStatusItem>()
    val outputChannels = mutableStateMapOf<String, ExtensionOutputChannel>()
    var activeOutputId by mutableStateOf<String?>(null)
    /** Bumped whenever an output channel's text changes (StringBuilder is not observable). */
    var outputRevision by mutableStateOf(0)
    val views = mutableStateListOf<ExtensionViewInstance>()
    var activeViewId by mutableStateOf<String?>(null)
    val logs = mutableStateListOf<ExtensionLogEntry>()
    val problems = mutableStateMapOf<String, List<ExtensionProblem>>()
    /** Webview HTML per contributed view id (set by the extension). */
    val viewHtml = mutableStateMapOf<String, String>()
    var viewRevision by mutableStateOf(0)
    @Volatile var viewMessageSink: ((String, Any?) -> Boolean)? = null
    var pendingDocumentPick by mutableStateOf<DocumentPickRequest?>(null)
    val permissionRequests = mutableStateListOf<ExtensionPermissionRequest>()
    val androidPermissionRequests = mutableStateListOf<AndroidPermissionRequest>()
    var toasts = mutableStateListOf<String>()
    var lastError by mutableStateOf<String?>(null)
    var extensionsRevision by mutableStateOf(0)

    val runningCommands = mutableStateListOf<String>()

    fun log(extensionId: String, level: String, message: String) {
        logs.add(ExtensionLogEntry(System.currentTimeMillis(), extensionId, level, message))
        if (logs.size > 500) logs.removeRange(0, logs.size - 500)
    }

    fun toast(text: String) {
        toasts.add(text)
        if (toasts.size > 5) toasts.removeAt(0)
    }

    fun statusBarItems(): List<ExtensionStatusItem> = statusItems.values.sortedWith(
        compareBy({ it.alignment }, { -it.priority }, { it.text }),
    )

    fun answerMessage(id: Long, index: Int) {
        messages.firstOrNull { it.id == id }?.let {
            it.answer.complete(index)
            messages.remove(it)
        }
    }

    fun answerQuickPick(id: Long, indices: List<Int>) {
        quickPicks.firstOrNull { it.id == id }?.let {
            it.answer.complete(indices)
            quickPicks.remove(it)
        }
    }

    fun answerInput(id: Long, value: String?) {
        inputBoxes.firstOrNull { it.id == id }?.let {
            it.answer.complete(value)
            inputBoxes.remove(it)
        }
    }

    fun postToView(viewId: String, message: Any?): Boolean {
        val sink = viewMessageSink ?: return false
        return sink(viewId, message)
    }

    suspend fun requestDocumentPick(extensionId: String, mimeType: String, multiple: Boolean): org.json.JSONArray {
        val request = DocumentPickRequest(System.currentTimeMillis(), extensionId, mimeType, multiple)
        pendingDocumentPick = request
        val documents = kotlinx.coroutines.withTimeoutOrNull(180_000) { request.answer.await() } ?: emptyList()
        pendingDocumentPick = null
        val array = org.json.JSONArray()
        documents.forEach { document ->
            array.put(
                org.json.JSONObject()
                    .put("uri", document.uri)
                    .put("name", document.name)
                    .put("size", document.size)
                    .put("mimeType", document.mimeType),
            )
        }
        return array
    }

    fun completeDocumentPick(documents: List<PickedDocumentInfo>) {
        pendingDocumentPick?.let {
            it.answer.complete(documents)
            pendingDocumentPick = null
        }
    }

    suspend fun requestPermission(request: ExtensionPermissionRequest): Boolean {
        val existing = permissionRequests.firstOrNull {
            it.extensionId == request.extensionId && it.permission == request.permission
        }
        val pending = existing ?: request.also { permissionRequests.add(it) }
        return try {
            kotlinx.coroutines.withTimeoutOrNull(180_000) { pending.answer.await() } ?: false
        } finally {
            permissionRequests.remove(pending)
        }
    }

    fun answerPermission(id: Long, granted: Boolean) {
        permissionRequests.firstOrNull { it.id == id }?.let {
            it.answer.complete(granted)
            permissionRequests.remove(it)
        }
    }

    suspend fun requestAndroidPermission(permission: String): Boolean {
        val existing = androidPermissionRequests.firstOrNull { it.permission == permission }
        val pending = existing ?: AndroidPermissionRequest(System.currentTimeMillis(), permission).also {
            androidPermissionRequests.add(it)
        }
        return try {
            kotlinx.coroutines.withTimeoutOrNull(180_000) { pending.answer.await() } ?: false
        } finally {
            androidPermissionRequests.remove(pending)
        }
    }

    fun answerAndroidPermission(id: Long, granted: Boolean) {
        androidPermissionRequests.firstOrNull { it.id == id }?.let {
            it.answer.complete(granted)
            androidPermissionRequests.remove(it)
        }
    }

    fun clearProblems(owner: String? = null) {
        if (owner == null) {
            problems.clear()
            return
        }
        val keys = problems.keys.toList()
        keys.forEach { uri ->
            val list = problems[uri]?.filterNot { it.source == owner } ?: emptyList()
            if (list.isEmpty()) problems.remove(uri) else problems[uri] = list
        }
    }
}
