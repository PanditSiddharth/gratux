package com.gratux.ui

import android.view.KeyEvent

/**
 * Hardware-keyboard shortcuts that must work even while the WebView editor or
 * the terminal holds focus. MainActivity forwards key events here before any
 * view sees them; MainScreen registers [handler].
 *
 * Only combinations that do not collide with terminal/readline use are taken:
 * Ctrl+S, Ctrl+Shift+P, Ctrl+Shift+E and Ctrl+` (same as VS Code). Undo/redo is handled
 * separately and only while the editor has focus: in a shell Ctrl+Z must stay SIGTSTP.
 */
object IdeShortcuts {

    @Volatile
    var handler: ((String) -> Boolean)? = null

    /** True while the CodeMirror editor holds focus (set by the WebView itself). */
    @Volatile
    var editorFocused: Boolean = false

    fun dispatch(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        // F12 is the conventional "go to definition" key and has no modifier.
        if (event.keyCode == KeyEvent.KEYCODE_F12) {
            return handler?.invoke("definition") ?: false
        }
        if (!event.isCtrlPressed) return false
        val command = when (event.keyCode) {
            KeyEvent.KEYCODE_S -> "save"
            KeyEvent.KEYCODE_P -> if (event.isShiftPressed) "palette" else return false
            KeyEvent.KEYCODE_E -> if (event.isShiftPressed) "explorer" else return false
            KeyEvent.KEYCODE_I -> if (event.isShiftPressed) "hover" else return false
            KeyEvent.KEYCODE_GRAVE -> "terminal"
            else -> return false
        }
        return handler?.invoke(command) ?: false
    }

    /**
     * Edit shortcuts belong to the editor only while it has focus; otherwise Ctrl+C and
     * Ctrl+Z retain their shell meanings (interrupt and suspend).
     */
    fun dispatchEditorEdit(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || !event.isCtrlPressed) return false
        if (!editorFocused) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_Z ->
                if (event.isShiftPressed) redo() else undo()
            KeyEvent.KEYCODE_Y -> redo()
            KeyEvent.KEYCODE_C -> { EditorBridge.copySelection(); true }
            KeyEvent.KEYCODE_X -> { EditorBridge.cutSelection(); true }
            KeyEvent.KEYCODE_V -> { EditorBridge.pasteClipboard(); true }
            KeyEvent.KEYCODE_A -> { EditorBridge.selectAll(); true }
            else -> false
        }
    }

    fun dispatchEditorExtraKey(sequence: String, ctrl: Boolean, alt: Boolean, shift: Boolean): Boolean {
        if (!editorFocused) return false
        when (sequence) {
            "\u0003" -> EditorBridge.copySelection()
            "\u0004" -> EditorBridge.dispatchKey("d", ctrl = true, alt = alt, shift = shift)
            "\u001b[A" -> EditorBridge.dispatchKey("ArrowUp", ctrl, alt, shift)
            "\u001b[B" -> EditorBridge.dispatchKey("ArrowDown", ctrl, alt, shift)
            "\u001b[C" -> EditorBridge.dispatchKey("ArrowRight", ctrl, alt, shift)
            "\u001b[D" -> EditorBridge.dispatchKey("ArrowLeft", ctrl, alt, shift)
            "\u001b[H" -> EditorBridge.dispatchKey("Home", ctrl, alt, shift)
            "\u001b[F" -> EditorBridge.dispatchKey("End", ctrl, alt, shift)
            "\u001b[5~" -> EditorBridge.dispatchKey("PageUp", ctrl, alt, shift)
            "\u001b[6~" -> EditorBridge.dispatchKey("PageDown", ctrl, alt, shift)
            "\u001b" -> EditorBridge.dispatchKey("Escape", ctrl, alt, shift)
            "\t" -> EditorBridge.dispatchKey("Tab", ctrl, alt, shift)
            else -> if (ctrl || alt) {
                EditorBridge.dispatchKey(sequence, ctrl, alt, shift)
            } else {
                EditorBridge.insertText(sequence)
            }
        }
        return true
    }

    fun undo(): Boolean {
        EditorBridge.undo()
        return true
    }

    fun redo(): Boolean {
        EditorBridge.redo()
        return true
    }

    /** Silent save used when the app goes to the background. */
    fun autosave() {
        handler?.invoke("autosave")
    }
}
