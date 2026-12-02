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

    fun open(target: File) {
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
            val content = context.contentResolver.openInputStream(target)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            } ?: error("Could not read the selected file")
            text = content
            file = null
            uri = target
            uriName = name
            dirty = false
            message = null
            diskStamp = 0L
            pushRevision++
        }.onFailure { message = it.message }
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
}
