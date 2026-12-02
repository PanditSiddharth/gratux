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
        if (event.action != KeyEvent.ACTION_DOWN || !event.isCtrlPressed) return false
        val command = when (event.keyCode) {
            KeyEvent.KEYCODE_S -> "save"
            KeyEvent.KEYCODE_P -> if (event.isShiftPressed) "palette" else return false
            KeyEvent.KEYCODE_E -> if (event.isShiftPressed) "explorer" else return false
            KeyEvent.KEYCODE_GRAVE -> "terminal"
            else -> return false
        }
        return handler?.invoke(command) ?: false
    }

    /**
     * Undo/redo for the focused editor (Ctrl+Z, Ctrl+Y, Ctrl+Shift+Z). Handled here rather
     * than by the WebView because Android's Chromium sometimes runs its own contenteditable
     * undo before the page's keymap sees the key, which desyncs CodeMirror's document.
     * Returns false when the editor is not focused, so the terminal keeps the keys.
     */
    fun dispatchEditorEdit(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || !event.isCtrlPressed) return false
        if (!editorFocused) return false
        return when (event.keyCode) {
            KeyEvent.KEYCODE_Z ->
                if (event.isShiftPressed) redo() else undo()
            KeyEvent.KEYCODE_Y -> redo()
            else -> false
        }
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
