package com.gratux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratux.ai.AiCompletion
import com.gratux.editor.EditorState
import com.gratux.editor.LspManager
import com.gratux.extensions.ExtensionRuntime
import com.gratux.linux.ExtensionManager
import org.json.JSONArray
import java.io.File

/** File extension, or a language id for well-known files that have no extension. */
private fun languageFor(file: File?): String {
    if (file == null) return ""
    val ext = file.extension.lowercase()
    if (ext.isNotEmpty()) return ext
    val name = file.name.lowercase()
    return when {
        name.startsWith("dockerfile") -> "dockerfile"
        name == "makefile" -> "makefile"
        else -> ""
    }
}

@Composable
fun EditorPanel(
    editor: EditorState,
    modifier: Modifier = Modifier,
    onSave: () -> Unit = {},
    extensions: ExtensionManager? = null,
    extensionRuntime: ExtensionRuntime? = null,
    lsp: LspManager? = null,
    ai: AiCompletion? = null,
    serversRevision: Int = 0,
    onSetupServer: (String) -> Unit = {},
    onSelectionChanged: (String) -> Unit = {},
    onExplainDiagnostic: (String) -> Unit = {},
) {
    val language = languageFor(editor.file)
    // Recompute when the extension platform loads its contributions, not on every keystroke.
    val serverSpec = remember(language, lsp, serversRevision) { lsp?.specFor(language) }
    val serverInstalled = remember(serverSpec, serversRevision) {
        serverSpec?.let { lsp?.isInstalled(it) } ?: true
    }
    val serverAuthorized = remember(serverSpec, serversRevision) {
        serverSpec?.let { lsp?.isServerAuthorized(it.id) } ?: true
    }

    Box(modifier = modifier.background(Color(0xFF1E1E1E))) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                CodeMirrorEditor(
                    text = editor.text,
                    language = language,
                    revision = editor.pushRevision,
                    onTextChanged = { editor.updateText(it) },
                    snippetsJson = {
                        val combined = JSONArray(extensions?.snippetsJson() ?: "[]")
                        val modern = JSONArray(extensionRuntime?.snippetsJson() ?: "[]")
                        for (index in 0 until modern.length()) combined.put(modern.get(index))
                        combined.toString()
                    },
                    themeJson = { extensions?.themeJson() ?: "{}" },
                    themeRevision = editor.themeRevision,
                    lsp = lsp,
                    ai = ai,
                    extensionRuntime = extensionRuntime,
                    fileUri = editor.documentUri,
                    onSelectionChanged = onSelectionChanged,
                    onExplainDiagnostic = onExplainDiagnostic,
                    modifier = Modifier.fillMaxSize(),
                )
                if (editor.file == null && editor.text.isEmpty()) {
                    Text(
                        "Open a file from the explorer,\nor type  code <file>  in the terminal.",
                        color = Color(0xFF6A6A6A),
                        fontSize = 13.sp,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
    }
}
