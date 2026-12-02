package com.gratux

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import com.gratux.terminal.AppSessions
import com.gratux.terminal.KeepAliveService
import com.gratux.ui.GratuxTheme
import com.gratux.ui.IdeShortcuts
import com.gratux.ui.MainScreen

class MainActivity : ComponentActivity() {

    private val currentUri = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentUri.value = intent?.data
        setContent {
            GratuxTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MainScreen(initialUri = currentUri.value)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentUri.value = intent.data
    }

    /** Ctrl+S & co. must work no matter which view (editor WebView, terminal) has focus. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (IdeShortcuts.dispatch(event)) return true
        // Ctrl+Z / Ctrl+Y belong to the editor only; in the terminal they must reach the
        // shell (Ctrl+Z is SIGTSTP there).
        if (IdeShortcuts.dispatchEditorEdit(event)) return true
        return super.dispatchKeyEvent(event)
    }

    /** Never lose edits when the app is backgrounded or killed. */
    override fun onStop() {
        IdeShortcuts.autosave()
        // Keep the process (terminals, dev servers) alive while the user is elsewhere,
        // for example in the browser checking what the dev server serves. The flag tells
        // the IDE after a real process death that a shell was running before, so it can
        // say that the shell (and the dev server in it) had to be restarted.
        if (AppSessions.anyRunning()) {
            getSharedPreferences("gratux_ui", MODE_PRIVATE).edit()
                .putBoolean("shell_was_running", true)
                .apply()
            KeepAliveService.start(this)
        }
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        // Back in the foreground: the notification is no longer needed, and if the shells
        // are still there nothing was lost.
        if (AppSessions.anyRunning()) {
            getSharedPreferences("gratux_ui", MODE_PRIVATE).edit()
                .remove("shell_was_running")
                .apply()
        }
        KeepAliveService.stop(this)
    }

    override fun onDestroy() {
        KeepAliveService.stop(this)
        super.onDestroy()
    }
}
