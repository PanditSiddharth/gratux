package com.gratux.linux

import java.io.File
import java.io.IOException

/**
 * File operations for the Gratux workspace. The root can be changed at runtime
 * (for example from the explorer, a SAF folder picker, or the terminal).
 */
class Workspace(private val env: TermuxEnv) {

    private var rootOverride: File? = null

    val root: File
        get() = (rootOverride ?: env.workspace).also { runCatching { it.mkdirs() } }

    fun setRoot(dir: File) {
        if (dir.isDirectory) rootOverride = dir
    }

    fun resetRoot() {
        rootOverride = null
    }

    fun children(dir: File): List<File> {
        val files = dir.listFiles() ?: return emptyList()
        return files.sortedWith(
            compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }),
        )
    }

    fun read(file: File): String {
        if (file.length() > MAX_FILE_SIZE) {
            throw IOException("File is too large to open (${file.length()} bytes)")
        }
        return file.readText()
    }

    fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    fun create(dir: File, name: String, directory: Boolean): File {
        val target = File(dir, name)
        if (target.exists()) throw IOException("$name already exists")
        if (directory) {
            if (!target.mkdirs()) throw IOException("Could not create $name")
        } else {
            target.parentFile?.mkdirs()
            if (!target.createNewFile()) throw IOException("Could not create $name")
        }
        return target
    }

    fun rename(file: File, newName: String): File {
        val target = File(file.parentFile, newName)
        if (target.exists()) throw IOException("$newName already exists")
        if (!file.renameTo(target)) throw IOException("Could not rename ${file.name}")
        return target
    }

    fun delete(file: File) {
        if (!file.deleteRecursively()) throw IOException("Could not delete ${file.name}")
    }

    fun relative(file: File): String =
        file.absolutePath.removePrefix(root.absolutePath).removePrefix("/")

    private companion object {
        const val MAX_FILE_SIZE = 2L * 1024 * 1024
    }
}
