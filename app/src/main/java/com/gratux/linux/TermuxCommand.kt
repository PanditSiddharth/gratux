package com.gratux.linux

import android.os.Process
import java.io.File
import java.io.FileInputStream

internal data class TermuxCommand(
    val executablePath: String,
    val arguments: List<String>,
) {
    fun processBuilderArguments(): List<String> =
        listOf(executablePath) + arguments.drop(1)
}

internal object TermuxCommandBuilder {
    fun prepare(
        prefix: File,
        filesDir: File,
        executable: File,
        arguments: List<String>,
        loginShell: Boolean = false,
        is64Bit: Boolean = Process.is64Bit(),
    ): TermuxCommand {
        require(executable.isFile) { "Executable not found: ${executable.absolutePath}" }

        val interpreter = findInterpreter(prefix, executable)
        val binary = interpreter ?: executable
        val binaryPath = binary.canonicalPath
        val privateFilesPath = filesDir.canonicalPath + File.separator
        val runsFromPrivateStorage = binaryPath.startsWith(privateFilesPath)
        val processName = (if (loginShell) "-" else "") + executable.name
        val commandArguments = buildList {
            add(processName)
            if (runsFromPrivateStorage) add(binaryPath)
            if (interpreter != null) add(executable.absolutePath)
            addAll(arguments)
        }

        val commandPath = if (runsFromPrivateStorage) {
            "/system/bin/linker${if (is64Bit) "64" else ""}"
        } else {
            binaryPath
        }
        return TermuxCommand(commandPath, commandArguments)
    }

    private fun findInterpreter(prefix: File, executable: File): File? {
        val header = ByteArray(256)
        val count = FileInputStream(executable).use { it.read(header) }
        if (count >= 4 &&
            header[0] == 0x7f.toByte() &&
            header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        ) {
            return null
        }

        if (count >= 2 && header[0] == '#'.code.toByte() && header[1] == '!'.code.toByte()) {
            val line = String(header, 2, count - 2, Charsets.UTF_8)
                .substringBefore('\n')
                .trim()
                .trimEnd('\r')
            val interpreterPath = line.split(Regex("\\s+")).firstOrNull()
                ?: error("Invalid shebang in ${executable.absolutePath}")
            val interpreter = when {
                interpreterPath.startsWith("/usr/") || interpreterPath.startsWith("/bin/") ->
                    File(prefix, "bin/${interpreterPath.substringAfterLast('/')}")
                else -> File(interpreterPath)
            }
            require(interpreter.isFile) {
                "Script interpreter not found: ${interpreter.absolutePath}"
            }
            return interpreter
        }

        return File(prefix, "bin/sh").also {
            require(it.isFile) { "Shell not found: ${it.absolutePath}" }
        }
    }
}
