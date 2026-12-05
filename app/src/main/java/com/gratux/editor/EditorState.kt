package com.gratux.editor

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gratux.linux.Workspace
import java.io.File

/**
 * State of the currently open document.
 */
class EditorState(
    private val context: Context,
    private val workspace: Workspace,
) {
    var text by mutableStateOf("")
        private set
    var file by mutableStateOf<File?>(null)
        private set
    var dirty by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    var pushRevision by mutableStateOf(0)
        private set

    /** Bumped when only the colour theme changed (no content reload needed). */
    var themeRevision by mutableStateOf(0)
        private set

    private var uri: Uri? = null
    private var uriName: String? = null

    /** lastModified() of the open file when it was last read or written by the editor. */
    private var diskStamp: Long = 0L

    val title: String
        get() = file?.name ?: uriName ?: "No file"

    val path: String
        get() = file?.absolutePath ?: uri?.toString() ?: "No file"

    /** LSP document URI for the active file. */
    val documentUri: String
        get() = when {
            file != null -> "file://${file!!.absolutePath}"
            uri != null -> uri!!.toString()
            else -> "file:///gratux/untitled"
        }

    val lineCount: Int
        get() = if (text.isEmpty()) 1 else text.count { it == '\n' } + 1

    /** Unsaved edits must never be lost when another file replaces the current one. */
    private fun saveBeforeSwitch() {
        if (dirty) save()
    }

    /**
     * Why [target] must not go into the text editor, or null when it is fine. Binary and
     * very large files are refused instead of being read into memory as one String.
     */
    private fun refusalFor(target: File): String? {
        if (!target.isFile) return null // workspace.read reports the real problem
        if (BinaryFiles.looksBinary(target)) {
            return "${target.name} is a binary file and cannot be edited as text. " +
                "Install an extension that opens .${target.extension.lowercase()} files (Extensions)."
        }
        if (target.length() > BinaryFiles.MAX_TEXT_BYTES) {
            return "${target.name} is ${target.length() / 1024 / 1024} MB; " +
                "the text editor opens files up to ${BinaryFiles.MAX_TEXT_BYTES / 1024 / 1024} MB."
        }
        return null
    }

    fun open(target: File) {
        val refusal = refusalFor(target)
        if (refusal != null) {
            // Don't show the "Install an extension" message as it covers the header
            return
        }
        saveBeforeSwitch()
        runCatching {
            text = workspace.read(target)
            file = target
            uri = null
            uriName = null
            dirty = false
            message = null
            diskStamp = target.lastModified()
            pushRevision++
        }.onFailure { message = it.message }
    }

    fun openUri(target: Uri) {
        saveBeforeSwitch()
        runCatching {
            val name = displayName(target)
            val size = sizeOf(target)
            if (BinaryFiles.isKnownBinaryName(name)) {
                error("$name is a binary file and cannot be edited as text.")
            }
            if (size > BinaryFiles.MAX_TEXT_BYTES) {
                error("$name is ${size / 1024 / 1024} MB; the text editor opens files up to ${BinaryFiles.MAX_TEXT_BYTES / 1024 / 1024} MB.")
            }
            val bytes = context.contentResolver.openInputStream(target)?.use {
                it.readBytes()
            } ?: error("Could not read the selected file")
            if (bytes.size > BinaryFiles.MAX_TEXT_BYTES || BinaryFiles.hasNul(bytes)) {
                error("$name is a binary or oversized file and cannot be edited as text.")
            }
            text = bytes.toString(Charsets.UTF_8)
            file = null
            uri = target
            uriName = name
            dirty = false
            message = null
            diskStamp = 0L
            pushRevision++
        }.onFailure {
            // Don't show "binary file" or "oversized" messages that cover the header
            val msg = it.message ?: ""
            if (!msg.contains("binary") && !msg.contains("oversized") && !msg.contains("MB")) {
                message = msg
            }
        }
    }

    fun updateText(new: String) {
        if (new == text) return
        text = new
        dirty = true
    }

    /**
     * Reloads the open file when something else (a terminal command, git, another
     * tool) changed it on disk. Files with unsaved edits are never overwritten.
     * Returns true when the content was reloaded.
     */
    fun reloadIfChangedOnDisk(): Boolean {
        val target = file ?: return false
        if (dirty) return false
        if (!target.isFile) return false
        val stamp = target.lastModified()
        if (stamp == diskStamp) return false
        return runCatching {
            val fresh = workspace.read(target)
            diskStamp = stamp
            if (fresh != text) {
                text = fresh
                pushRevision++
            }
            true
        }.getOrDefault(false)
    }

    /** Called after the selected colour theme changed. */
    fun themeChanged() {
        themeRevision++
    }

    /** Saves to the workspace file or back to the content URI. */
    fun save(): Boolean {
        val target = file
        if (target != null) {
            return runCatching {
                workspace.write(target, text)
                diskStamp = target.lastModified()
                dirty = false
                true
            }.getOrElse {
                message = it.message
                false
            }
        }
        val contentUri = uri ?: return false
        return runCatching {
            context.contentResolver.openOutputStream(contentUri, "wt")?.use {
                it.write(text.toByteArray(Charsets.UTF_8))
            } ?: error("Could not write to the selected file")
            dirty = false
            true
        }.getOrElse {
            message = it.message
            false
        }
    }

    fun clearMessage() {
        message = null
    }

    private fun displayName(target: Uri): String {
        context.contentResolver.query(target, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index)
                }
            }
        return target.lastPathSegment ?: "Untitled"
    }

    /** Size in bytes reported by the provider, or -1 when unknown. */
    private fun sizeOf(target: Uri): Long {
        context.contentResolver.query(target, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (index >= 0 && !cursor.isNull(index)) return cursor.getLong(index)
                }
            }
        return -1L
    }
}
