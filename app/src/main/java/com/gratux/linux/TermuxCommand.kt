package com.gratux.linux

import android.os.Process
import java.io.File
import java.io.FileInputStream

/**
 * A process launch description: the program to exec and its argv, where
 * `arguments[0]` is the name the process is started under (argv[0]).
 */
internal data class TermuxCommand(
    val executablePath: String,
    val arguments: List<String>,
) {
    /** Argument list for [ProcessBuilder]: program path followed by argv[1..]. */
    fun processBuilderArguments(): List<String> =
        listOf(executablePath) + arguments.drop(1)
}

/**
 * Builds launch descriptions for programs that live in the app's private storage.
 *
 * Since Android 10 the kernel refuses to exec files from the app's writable data
 * directory. The system dynamic linker is allowed to load them though, so such
 * programs are started as `linker64 <program> args...`. Scripts are handled the same
 * way by launching their interpreter through the linker with the script as first
 * argument, because the kernel cannot follow a shebang to a private-storage binary.
 */
internal object TermuxCommandBuilder {

    /** What kind of file the requested executable is. */
    private sealed interface FileKind {
        /** A native ELF binary, launched as-is. */
        data object Native : FileKind

        /** A text file that has to be run by [interpreter]. */
        data class Script(val interpreter: File) : FileKind
    }

    fun prepare(
        prefix: File,
        filesDir: File,
        executable: File,
        arguments: List<String>,
        loginShell: Boolean = false,
        is64Bit: Boolean = Process.is64Bit(),
    ): TermuxCommand {
        require(executable.isFile) { "Executable not found: ${executable.absolutePath}" }

        val kind = classify(prefix, executable)
        val program = when (kind) {
            is FileKind.Native -> executable
            is FileKind.Script -> kind.interpreter
        }

        val programPath = program.canonicalPath
        val needsLinker = programPath.startsWith(filesDir.canonicalPath + File.separator)

        val argv = ArrayList<String>()
        argv += (if (loginShell) "-" else "") + executable.name
        if (needsLinker) argv += programPath
        if (kind is FileKind.Script) argv += executable.absolutePath
        argv += arguments

        val launcher = if (needsLinker) linkerPath(is64Bit) else programPath
        return TermuxCommand(launcher, argv)
    }

    private fun linkerPath(is64Bit: Boolean): String =
        if (is64Bit) "/system/bin/linker64" else "/system/bin/linker"

    /** Looks at the first bytes of [file] to decide how it must be launched. */
    private fun classify(prefix: File, file: File): FileKind {
        val head = ByteArray(HEADER_BYTES)
        val length = FileInputStream(file).use { it.read(head) }

        if (length >= ELF_MAGIC.size && ELF_MAGIC.indices.all { head[it] == ELF_MAGIC[it] }) {
            return FileKind.Native
        }

        val firstLine = readShebang(head, length)
            ?: return FileKind.Script(defaultShell(prefix))

        val words = firstLine.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val declared = words.firstOrNull()
            ?: error("Invalid shebang in ${file.absolutePath}")

        // Android has no /usr/bin/env. When a script asks for it, run the program that
        // `env` would have looked up instead.
        val target = if (isEnv(declared)) {
            val requested = words.drop(1).firstOrNull { !it.startsWith("-") && '=' !in it }
            when {
                requested.isNullOrBlank() -> declared
                requested.startsWith("/") -> requested
                else -> "bin/$requested"
            }
        } else {
            declared
        }

        val interpreter = resolveInterpreter(prefix, target)
        require(interpreter.isFile) { "Script interpreter not found: ${interpreter.absolutePath}" }
        return FileKind.Script(interpreter)
    }

    /** The text after `#!` on the first line, or null when there is no shebang. */
    private fun readShebang(head: ByteArray, length: Int): String? {
        if (length < 2 || head[0] != '#'.code.toByte() || head[1] != '!'.code.toByte()) return null
        return String(head, 2, length - 2, Charsets.UTF_8)
            .lineSequence()
            .first()
            .trimEnd('\r')
    }

    private fun isEnv(path: String): Boolean =
        path == "env" || path == "/bin/env" || path == "/usr/bin/env"

    /** Maps a shebang interpreter onto the Termux prefix where that makes sense. */
    private fun resolveInterpreter(prefix: File, path: String): File = when {
        path.startsWith("bin/") -> File(prefix, path)
        path.startsWith("/usr/") || path.startsWith("/bin/") ->
            File(prefix, "bin/" + path.substringAfterLast('/'))
        else -> File(path)
    }

    private fun defaultShell(prefix: File): File =
        File(prefix, "bin/sh").also { require(it.isFile) { "Shell not found: ${it.absolutePath}" } }

    private const val HEADER_BYTES = 256
    private val ELF_MAGIC = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
}
