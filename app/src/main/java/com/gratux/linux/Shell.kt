package com.gratux.linux

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Runs non-interactive commands inside the Gratux prefix.
 */
class Shell(private val env: TermuxEnv) {

    fun processBuilder(command: String, cwd: File = env.workspace): ProcessBuilder {
        val pb = if (env.isInstalled) {
            val launch = TermuxCommandBuilder.prepare(
                env.prefix,
                env.filesDir,
                env.bash,
                listOf("-l", "-c", command),
            )
            ProcessBuilder(launch.processBuilderArguments())
        } else {
            ProcessBuilder("/system/bin/sh", "-c", command)
        }
        pb.directory(cwd)
        pb.redirectErrorStream(true)
        val environment = pb.environment()
        environment.clear()
        environment.putAll(env.environment())
        return pb
    }

    suspend fun run(
        command: String,
        cwd: File = env.workspace,
        onLine: (String) -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {        env.ensureDirs()
        val process = processBuilder(command, cwd).start()
        try {
            BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    onLine(Ansi.strip(line))
                }
            }
            process.waitFor()
        } catch (t: Throwable) {
            onLine("[error] ${t.message}")
            process.destroy()
            -1
        }
    }

    companion object {
        /** Single-quotes a value for safe use in a POSIX shell command. */
        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
    }
}
