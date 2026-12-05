package com.gratux.terminal

import android.os.SystemClock
import android.util.Log
import com.gratux.linux.Ansi
import com.gratux.linux.TermuxCommandBuilder
import com.gratux.linux.TermuxEnv
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import kotlin.concurrent.thread

/**
 * Interactive shell session backed by a real pseudo terminal.
 *
 * Termux ships util-linux `script`, which allocates a PTY and forwards stdin
 * and stdout. Running the shell under it gives job control, line editing and
 * full-screen programs without shipping a JNI PTY layer.
 */
class TerminalSession(private val env: TermuxEnv) {

    val output = MutableStateFlow("")
    val isRunning = MutableStateFlow(false)

    private val lock = Any()
    private val buffer = StringBuilder()
    private var process: Process? = null
    private var stdin: OutputStream? = null
    private var reader: Thread? = null
    private var lastPublish = 0L

    fun start(cwd: File = env.workspace, cols: Int = 100, rows: Int = 30) {
        synchronized(lock) {
            if (process != null) return
            env.ensureDirs()
            val command = if (env.isInstalled) {
                val script = File(env.prefix, "bin/script")
                val launch = TermuxCommandBuilder.prepare(
                    env.prefix,
                    env.filesDir,
                    script,
                    listOf(
                        "-q", "-f", "-c",
                        "stty rows $rows cols $cols 2>/dev/null; exec ${env.bash.path} -l",
                        "/dev/null",
                    ),
                )
                launch.processBuilderArguments()
            } else {
                listOf("/system/bin/sh", "-i")
            }
            Log.d("GratuxTerm", "starting: ${command.joinToString(" ")}")
            val builder = ProcessBuilder(command)
            builder.directory(cwd)
            builder.redirectErrorStream(true)
            val environment = builder.environment()
            environment.clear()
            environment.putAll(env.environment())
            val started = builder.start()
            process = started
            stdin = started.outputStream
            isRunning.value = true
            reader = thread(name = "gratux-terminal", isDaemon = true) {
                readLoop(started)
            }
        }
    }

    private fun readLoop(started: Process) {
        try {
            BufferedReader(InputStreamReader(started.inputStream, Charsets.UTF_8)).use { input ->
                val chunk = CharArray(4096)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    Log.d("GratuxTerm", "read $n bytes")
                    append(String(chunk, 0, n))
                }
            }
        } catch (t: Throwable) {
            Log.e("GratuxTerm", "readLoop error", t)
        } finally {
            synchronized(lock) {
                if (process === started) {
                    process = null
                    stdin = null
                }
            }
            isRunning.value = false
            append("\n[process exited]\n", force = true)
        }
    }

    private fun append(text: String, force: Boolean = false) {
        if (text.isEmpty()) return
        val clean = Ansi.strip(text).replace("\r\n", "\n").replace("\r", "")
        Log.d("GratuxTerm", "append raw='${text.replace("\n", "\\n")}' clean='${clean.replace("\n", "\\n")}'")
        synchronized(lock) {
            buffer.append(clean)
            if (buffer.length > MAX_BUFFER) {
                buffer.delete(0, buffer.length - TRIM_BUFFER)
            }
            output.value = buffer.toString()
        }
    }

    /** Writes raw input to the shell (for example a line plus "\n"). */
    fun write(text: String) {
        val out = synchronized(lock) { stdin } ?: return
        runCatching {
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    /** Sends a complete command line to the shell. */
    fun execute(command: String) {
        if (!isRunning.value) start()
        write(command + "\n")
    }

    fun clear() {
        synchronized(lock) {
            buffer.setLength(0)
            output.value = ""
        }
    }

    fun stop() {
        val current = synchronized(lock) {
            val p = process
            process = null
            stdin = null
            p
        }
        runCatching { current?.destroy() }
        isRunning.value = false
    }

    fun restart(cwd: File = env.workspace) {
        stop()
        synchronized(lock) { buffer.setLength(0) }
        output.value = ""
        start(cwd)
    }

    private companion object {
        const val MAX_BUFFER = 300_000
        const val TRIM_BUFFER = 200_000
    }
}
