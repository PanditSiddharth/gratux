package com.gratux.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.linux.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private data class ExplorerRow(val file: File, val depth: Int)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileExplorerPanel(
    workspace: Workspace,
    root: File,
    onNavigateUp: () -> Unit,
    selected: File?,
    onOpen: (File) -> Unit,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
    onChangeRoot: () -> Unit = {},
    onSetRoot: (File) -> Unit = {},
    onOpenInTerminal: (File) -> Unit = {},
    /** Opens the file as text even when an extension claims its type for a preview. */
    onOpenInEditor: (File) -> Unit = onOpen,
    /** Runs the extension preview that claims the file, even if the file is text. */
    onPreview: (File) -> Unit = onOpen,
    /** Title of the extension preview an opener would use, or null when none claims the file. */
    openerTitle: (File) -> String? = { null },
) {
    var expanded by remember { mutableStateOf(setOf(root.absolutePath)) }
    var refresh by remember { mutableStateOf(0) }
    LaunchedEffect(root) {
        expanded = setOf(root.absolutePath)
        refresh++
    }

    // Files created, renamed or deleted from the terminal (mkdir, touch, git, npm ...)
    // show up without pressing refresh: watch the folders that are currently visible.
    val expandedNow = rememberUpdatedState(expanded)
    LaunchedEffect(root) {
        var last = Long.MIN_VALUE
        while (true) {
            delay(1500)
            val signature = withContext(Dispatchers.IO) {
                var h = 17L
                for (path in expandedNow.value + root.absolutePath) {
                    val dir = File(path)
                    h = h * 31 + dir.lastModified()
                    h = h * 31 + (dir.list()?.size ?: -1)
                }
                h
            }
            if (last != Long.MIN_VALUE && signature != last) refresh++
            last = signature
        }
    }

    var menuFor by remember { mutableStateOf<File?>(null) }
    var renameTarget by remember { mutableStateOf<File?>(null) }
    var deleteTarget by remember { mutableStateOf<File?>(null) }
    var createTarget by remember { mutableStateOf<File?>(null) }
    var createIsDir by remember { mutableStateOf(false) }
    var nameInput by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val rows = remember(expanded, refresh, selected, root) {
        val out = mutableListOf<ExplorerRow>()
        fun walk(dir: File, depth: Int) {
            for (child in workspace.children(dir)) {
                out += ExplorerRow(child, depth)
                if (child.isDirectory && child.absolutePath in expanded) walk(child, depth + 1)
            }
        }
        walk(root, 0)
        out
    }

    fun refreshTree() {
        refresh++
        onChanged()
    }

    Column(modifier = modifier.background(Color(0xFF252526))) {
        Row(
            Modifier.fillMaxWidth().height(30.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("EXPLORER", color = Color(0xFFBBBBBB), fontSize = 11.sp)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onChangeRoot, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Filled.FolderOpen, contentDescription = "Open folder as workspace", tint = Color(0xFF9CDCFE), modifier = Modifier.size(15.dp))
            }
            IconButton(
                onClick = onNavigateUp,
                enabled = root.parentFile != null,
                modifier = Modifier.size(24.dp),
            ) {
                Icon(Icons.Filled.ArrowUpward, contentDescription = "Parent folder", tint = Color(0xFFBBBBBB), modifier = Modifier.size(15.dp))
            }
            IconButton(onClick = { createIsDir = false; nameInput = "untitled.txt"; createTarget = root }, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Filled.NoteAdd, contentDescription = "New file", tint = Color(0xFFBBBBBB), modifier = Modifier.size(15.dp))
            }
            IconButton(onClick = { createIsDir = true; nameInput = "new-folder"; createTarget = root }, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Filled.CreateNewFolder, contentDescription = "New folder", tint = Color(0xFFBBBBBB), modifier = Modifier.size(15.dp))
            }
            IconButton(onClick = { refreshTree() }, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Color(0xFFBBBBBB), modifier = Modifier.size(15.dp))
            }
        }

        // Path breadcrumb: tap any segment to jump to that folder.
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val parts = root.absolutePath.split(File.separator).filter { it.isNotEmpty() }
            var cumulative = if (root.absolutePath.startsWith(File.separator)) File.separator else ""
            parts.forEachIndexed { index, part ->
                cumulative = if (cumulative == File.separator) File.separator + part else cumulative + File.separator + part
                val target = File(cumulative)
                Text(
                    part,
                    color = if (index == parts.lastIndex) Color(0xFFDCDCAA) else Color(0xFF9CDCFE),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .combinedClickable(
                            onClick = { if (target.isDirectory) onSetRoot(target) },
                            onLongClick = { onNavigateUp() },
                        )
                        .padding(end = 3.dp),
                )
                if (index != parts.lastIndex) {
                    Text("/", color = Color(0xFF6A6A6A), fontSize = 10.sp)
                }
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(rows, key = { it.file.absolutePath }) { row ->
                val isSelected = selected?.absolutePath == row.file.absolutePath
                Box {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) Color(0xFF37373D) else Color.Transparent)
                            .combinedClickable(
                                onClick = {
                                    if (row.file.isDirectory) {
                                        expanded = if (row.file.absolutePath in expanded) {
                                            expanded - row.file.absolutePath
                                        } else {
                                            expanded + row.file.absolutePath
                                        }
                                    } else {
                                        onOpen(row.file)
                                    }
                                },
                                onLongClick = { menuFor = row.file },
                            )
                            .padding(start = (6 + row.depth * 12).dp, top = 4.dp, bottom = 4.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (row.file.isDirectory) Icons.Filled.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                            contentDescription = null,
                            tint = if (row.file.isDirectory) Color(0xFFDCDCAA) else Color(0xFF9CDCFE),
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            row.file.name,
                            color = Color(0xFFD4D4D4),
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                        )
                    }
                    DropdownMenu(expanded = menuFor == row.file, onDismissRequest = { menuFor = null }) {
                        if (row.file.isDirectory) {
                            DropdownMenuItem(
                                text = { Text("Open as workspace") },
                                onClick = { onSetRoot(row.file); menuFor = null },
                            )
                            DropdownMenuItem(
                                text = { Text("Open in terminal") },
                                onClick = { onOpenInTerminal(row.file); menuFor = null },
                            )
                            DropdownMenuItem(
                                text = { Text("New file here") },
                                onClick = {
                                    createIsDir = false
                                    createTarget = row.file
                                    nameInput = "untitled.txt"
                                    menuFor = null
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("New folder here") },
                                onClick = {
                                    createIsDir = true
                                    createTarget = row.file
                                    nameInput = "new-folder"
                                    menuFor = null
                                },
                            )
                        } else {
                            val previewTitle = openerTitle(row.file)
                            if (previewTitle != null) {
                                DropdownMenuItem(
                                    text = { Text("Open with $previewTitle") },
                                    onClick = { onPreview(row.file); menuFor = null },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Open in editor") },
                                onClick = { onOpenInEditor(row.file); menuFor = null },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            onClick = {
                                renameTarget = row.file
                                nameInput = row.file.name
                                menuFor = null
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") },
                            onClick = {
                                deleteTarget = row.file
                                menuFor = null
                            },
                        )
                    }
                }
            }
            if (rows.isEmpty()) {
                item {
                    Text(
                        "This folder is empty.\nUse + to create a file, or open another folder.",
                        color = Color(0xFF6A6A6A),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        error?.let {
            Text(it, color = Color(0xFFF48771), fontSize = 11.sp, modifier = Modifier.padding(8.dp))
        }
    }

    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename") },
            text = {
                OutlinedTextField(value = nameInput, onValueChange = { nameInput = it }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = renameTarget
                    if (target != null && nameInput.isNotBlank()) {
                        runCatching { workspace.rename(target, nameInput.trim()) }
                            .onFailure { error = it.message }
                            .onSuccess {
                                if (selected?.absolutePath == target.absolutePath) onOpen(it)
                                refreshTree()
                            }
                    }
                    renameTarget = null
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
        )
    }

    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete ${deleteTarget?.name}?") },
            text = { Text("This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget?.let { target ->
                        runCatching { workspace.delete(target) }
                            .onFailure { error = it.message }
                            .onSuccess { refreshTree() }
                    }
                    deleteTarget = null
                }) { Text("Delete", color = Color(0xFFF48771)) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }

    if (createTarget != null) {
        AlertDialog(
            onDismissRequest = { createTarget = null },
            title = { Text(if (createIsDir) "New folder" else "New file") },
            text = {
                OutlinedTextField(value = nameInput, onValueChange = { nameInput = it }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    val dir = createTarget
                    if (dir != null && nameInput.isNotBlank()) {
                        runCatching { workspace.create(dir, nameInput.trim(), createIsDir) }
                            .onFailure { error = it.message }
                            .onSuccess { created ->
                                expanded = expanded + dir.absolutePath
                                refreshTree()
                                if (!createIsDir) onOpen(created)
                            }
                    }
                    createTarget = null
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { createTarget = null }) { Text("Cancel") } },
        )
    }
}
