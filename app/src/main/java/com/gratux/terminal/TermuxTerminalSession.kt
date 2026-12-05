package com.gratux.terminal

import android.util.Log
import com.gratux.linux.TermuxCommandBuilder
import com.gratux.linux.TermuxEnv
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * A shell session backed by Termux's VT100/xterm terminal emulator.
 * TerminalView can attach to [underlyingSession] to render and handle terminal input.
 */
class TermuxTerminalSession(private val env: TermuxEnv) {

    /** Bridge to the Android clipboard, provided by the UI (the session has no Context). */
    interface Host {
        fun copyToClipboard(text: String)
        fun pasteFromClipboard(): String?
    }

    private val outputBuffer = MutableStateFlow("")
    val output: StateFlow<String> = outputBuffer.asStateFlow()

    private val isRunningBuffer = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = isRunningBuffer.asStateFlow()

    /** Human readable reason why the shell could not start / exited. Null when healthy. */
    private val errorBuffer = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = errorBuffer.asStateFlow()

    /**
     * Bumped every time the underlying [TerminalSession] object changes (start, restart,
     * failure). The terminal view observes this so it re-attaches to the new session
     * instead of staying on a blank black surface.
     */
    private val generationBuffer = MutableStateFlow(0)
    val generation: StateFlow<Int> = generationBuffer.asStateFlow()

    /** Called on the main thread whenever the emulator screen changed. */
    @Volatile
    var screenListener: (() -> Unit)? = null

    @Volatile
    var host: Host? = null

    private val lock = Any()

    @Volatile
    private var workingDir: File = env.workspace
    private var session: TerminalSession? = null

    init {
        // Lets MainActivity know whether a shell (and its dev server) is running when the
        // app goes to the background, so it can hold the process with a foreground service.
        AppSessions.register(this)
    }

    fun start(cwd: File = env.workspace, cols: Int = 100, rows: Int = 30) {
        synchronized(lock) {
            if (session?.isRunning == true) return

            errorBuffer.value = null
            try {
                env.ensureDirs()

                val bash = env.bash
                if (!bash.isFile) {
                    fail("bash not found at ${bash.absolutePath}. The Linux bootstrap is missing or incomplete - reinstall it from the setup screen.")
                    return
                }
                if (!bash.canExecute()) {
                    bash.setExecutable(true, false)
                }
                if (!bash.canExecute()) {
                    fail("bash exists but is not executable (${bash.absolutePath}).")
                    return
                }

                // A missing working directory makes the child die right after fork,
                // which looks exactly like a black screen.
                val workDir = when {
                    cwd.isDirectory -> cwd
                    env.workspace.isDirectory -> env.workspace
                    else -> env.home
                }

                val launch = TermuxCommandBuilder.prepare(
                    env.prefix,
                    env.filesDir,
                    bash,
                    emptyList(),
                    loginShell = true,
                )
                val envArray = env.environment().entries
                    .map { "${it.key}=${it.value}" }
                    .toTypedArray()

                val client = buildClient()

                val terminalSession = TerminalSession(
                    launch.executablePath,
                    workDir.absolutePath,
                    launch.arguments.toTypedArray(),
                    envArray,
                    TRANSCRIPT_ROWS,
                    client,
                )
                session = terminalSession

                // TerminalView supplies actual cell pixel dimensions after it attaches.
                terminalSession.updateSize(cols, rows, 0, 0)
                workingDir = workDir
                isRunningBuffer.value = true
                generationBuffer.value = generationBuffer.value + 1
                Log.d("GratuxTerm", "Terminal started: pid=${terminalSession.pid} cwd=${workDir.absolutePath}")
            } catch (t: Throwable) {
                Log.e("GratuxTerm", "Terminal start failed", t)
                session = null
                isRunningBuffer.value = false
                fail("Could not start the terminal: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun fail(message: String) {
        Log.e("GratuxTerm", message)
        errorBuffer.value = message
        isRunningBuffer.value = false
        generationBuffer.value = generationBuffer.value + 1
    }

    private fun buildClient() = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            // Tell the view to repaint directly. Relying on a text StateFlow is not enough:
            // StateFlow drops equal values (cursor moves, colour changes) and the screen
            // would stay stale/black.
            screenListener?.invoke()
            try {
                outputBuffer.value = changedSession.emulator.screen.getTranscriptText()
            } catch (e: Exception) {
                Log.d("GratuxTerm", "screen read error", e)
            }
        }

        override fun onTitleChanged(changedSession: TerminalSession) {}

        override fun onSessionFinished(finishedSession: TerminalSession) {
            val code = runCatching { finishedSession.exitStatus }.getOrDefault(-1)
            // Only react if this was the current session. A session we stopped ourselves
            // (restart/close) reports its exit later and must not show a stale error.
            val wasCurrent = synchronized(lock) {
                if (session === finishedSession) {
                    session = null
                    true
                } else {
                    false
                }
            }
            if (!wasCurrent) return
            isRunningBuffer.value = false
            if (code != 0) {
                errorBuffer.value = "Shell exited with code $code. Tap restart to try again."
            }
            screenListener?.invoke()
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
            host?.copyToClipboard(text)
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            val text = host?.pasteFromClipboard() ?: return
            if (text.isNotEmpty()) {
                runCatching { session?.emulator?.paste(text) }
            }
        }

        override fun onBell(session: TerminalSession) {}
        override fun onColorsChanged(session: TerminalSession) {
            screenListener?.invoke()
        }

        override fun onTerminalCursorStateChange(state: Boolean) {
            screenListener?.invoke()
        }

        override fun getTerminalCursorStyle(): Int = 0

        override fun logError(tag: String, message: String) { Log.e(tag, message) }
        override fun logWarn(tag: String, message: String) { Log.w(tag, message) }
        override fun logInfo(tag: String, message: String) {}
        override fun logDebug(tag: String, message: String) {}
        override fun logVerbose(tag: String, message: String) {}
        override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
            Log.e(tag, message, e)
        }
        override fun logStackTrace(tag: String, e: Exception) {
            Log.e(tag, "stack trace", e)
        }
    }

    fun write(text: String) {
        val current = synchronized(lock) { session } ?: return
        if (isRunningBuffer.value) current.write(text)
    }

    fun execute(command: String) {
        if (!isRunningBuffer.value) start()
        write("$command\n")
    }

    fun clear() {
        outputBuffer.value = ""
        synchronized(lock) { session?.reset() }
        screenListener?.invoke()
    }

    fun stop() {
        val current = synchronized(lock) {
            val value = session
            session = null
            value
        }
        current?.finishIfRunning()
        isRunningBuffer.value = false
    }

    fun restart(cwd: File = env.workspace) {
        stop()
        outputBuffer.value = ""
        errorBuffer.value = null
        start(cwd)
    }

    val underlyingSession: TerminalSession?
        get() = synchronized(lock) { session }

    /** Current working directory of the shell (best effort; updated on start). */
    fun currentDirectory(): String = workingDir.absolutePath

    fun pid(): Int = underlyingSession?.pid ?: -1

    fun resize(cols: Int, rows: Int) {
        runCatching { underlyingSession?.updateSize(cols, rows, 0, 0) }
    }

    private companion object {
        const val TRANSCRIPT_ROWS = 2000
    }
}
