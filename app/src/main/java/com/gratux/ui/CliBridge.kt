package com.gratux.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Glue between the `code` / `gratux` shell commands (assets/gratux.sh) and the IDE.
 *
 * The shell cannot call into the app, so it drops small request files into the app's files
 * folder and MainScreen polls them:
 *
 *   .open_request     one line per target, tab separated:
 *                       dir<TAB>/abs/folder
 *                       file<TAB>/abs/file<TAB>line<TAB>column     (line / column may be empty)
 *                     (a bare absolute path is still accepted)
 *   .preview_request  open | url <u> | file <path> | toggle | close | fullscreen | reload |
 *                     devtools [on|off] | device <mobile|tablet|desktop> | rotate [portrait|landscape]
 *   .gratux_request   <command> [argument]  e.g. "explorer close", "terminal run npm test", "status"
 *   .gratux_status    written by the IDE as the answer to "status"
 *   .chat_request     open | close | clear | prompt <text>
 *   .file_request     ls <dir> | delete <path>
 */
data class OpenTarget(
    val isDir: Boolean,
    val path: String,
    val line: Int = 0,
    val column: Int = 0,
)

internal fun parseOpenRequest(text: String): List<OpenTarget> =
    text.lineSequence()
        .map { it.trimEnd('\r') }
        .filter { it.isNotBlank() }
        .mapNotNull { raw ->
            val parts = raw.split('\t')
            when (parts[0]) {
                "dir" -> parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { OpenTarget(true, it) }
                "file" -> parts.getOrNull(1)?.takeIf { it.isNotBlank() }?.let {
                    OpenTarget(
                        isDir = false,
                        path = it,
                        line = parts.getOrNull(2)?.toIntOrNull() ?: 0,
                        column = parts.getOrNull(3)?.toIntOrNull() ?: 0,
                    )
                }
                else -> raw.trim().takeIf { it.startsWith("/") }?.let { path ->
                    OpenTarget(java.io.File(path).isDirectory, path)
                }
            }
        }
        .toList()

/** Splits "command rest of the line" into the lower-case command and the untouched rest. */
internal fun splitCommand(line: String): Pair<String, String> {
    val trimmed = line.trim()
    val cmd = trimmed.substringBefore(' ').lowercase()
    val arg = trimmed.substringAfter(' ', "").trim()
    return cmd to arg
}

/** "12" or "12:5" -> line and column (column 1 when missing); null when it is not a position. */
internal fun parseLineColumn(text: String): Pair<Int, Int>? {
    val parts = text.trim().split(':')
    val line = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val column = parts.getOrNull(1)?.toIntOrNull() ?: 1
    return line.coerceAtLeast(1) to column.coerceAtLeast(1)
}

/**
 * One command for the preview panel that only the panel itself can carry out (its device,
 * rotation and developer-tools state live inside it). [send] bumps [seq]; the panel applies
 * every command once and reports its current state back in [device], [orientation] and
 * [devToolsOpen] so `gratux status` can print it.
 */
class PreviewControl {
    var seq by mutableIntStateOf(0)
        private set

    /** The last [seq] the panel acted on. */
    var handled: Int = 0

    var action: String = ""
        private set
    var arg: String = ""
        private set

    var device: String = "mobile"
    var orientation: String = "portrait"
    var devToolsOpen: Boolean = false

    fun send(action: String, arg: String = "") {
        this.action = action
        this.arg = arg
        seq++
    }
}
