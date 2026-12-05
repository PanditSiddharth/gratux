package com.gratux

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import com.gratux.linux.TermuxEnv
import com.gratux.terminal.AppSessions
import com.gratux.terminal.KeepAliveService
import com.gratux.ui.GratuxTheme
import com.gratux.ui.IdeShortcuts
import com.gratux.ui.MainScreen

class MainActivity : ComponentActivity() {

    private val currentUri = mutableStateOf<Uri?>(null)

    private val notifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge-to-edge is forced by Android 15+ for apps targeting SDK 35+, but older
        // versions (and some vendor ROMs) still reserve space for the status bar. That made
        // the toolbar sit under the status bar on some phones only. Opt in explicitly so
        // every device behaves the same, and pad the content by the real insets below.
        // The bars are transparent with light icons because the whole IDE is dark.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        maybeAskForNotifications()
        currentUri.value = intent?.data
        setContent {
            GratuxTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    // Status bar, navigation bar / gesture area, display cut-out (notch,
                    // punch hole) and the soft keyboard: the largest inset wins on each edge.
                    // Shrinking the content for the keyboard here is what MainScreen's
                    // "keyboard is open" detection relies on.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(
                                WindowInsets.systemBars
                                    .union(WindowInsets.displayCutout)
                                    .union(WindowInsets.ime),
                            ),
                    ) {
                        MainScreen(initialUri = currentUri.value)
                    }
                }
            }
        }
    }

    /**
     * The keep-alive foreground service (see [onStop]) is only useful if its notification is
     * visible. Android 13+ drops it silently until POST_NOTIFICATIONS is granted, so ask once
     * after the userland is installed - never on the setup screen, where nothing is running yet.
     */
    private fun maybeAskForNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val prefs = getSharedPreferences("gratux_ui", MODE_PRIVATE)
        if (prefs.getBoolean("notifications_asked", false)) return
        if (!TermuxEnv(this).isInstalled) return
        prefs.edit().putBoolean("notifications_asked", true).apply()
        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        currentUri.value = intent.data
    }

    /** Ctrl+S & co. must work no matter which view (editor WebView, terminal) has focus. */
    @SuppressLint("RestrictedApi")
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
