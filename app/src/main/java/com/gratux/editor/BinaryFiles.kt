package com.gratux.editor

import java.io.File

/**
 * Decides whether a file may be loaded into the text editor.
 *
 * Opening a video or an archive as text used to read the whole file into a String, push
 * it into CodeMirror and mirror it to the extension host. That froze the UI (command
 * palette and toolbar stopped responding) and, because the last open file is restored on
 * start, it repeated after every restart.
 */
object BinaryFiles {
    /** Largest file the text editor loads. CodeMirror and the extension host each get a copy. */
    const val MAX_TEXT_BYTES = 8L * 1024 * 1024

    private val BINARY_EXTENSIONS = setOf(
        // video
        "mp4", "m4v", "mkv", "mov", "avi", "webm", "ogv", "3gp", "flv", "wmv",
        // audio
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma",
        // images (svg is text and stays editable)
        "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "avif", "heic", "tif", "tiff",
        // documents
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        // archives and packages
        "zip", "gz", "tgz", "bz2", "xz", "7z", "rar", "tar", "jar", "apk", "aab", "gxpkg", "gxp",
        // compiled output and databases
        "so", "dll", "exe", "bin", "class", "o", "a", "dex", "wasm", "pyc", "db", "sqlite",
        // fonts
        "ttf", "otf", "woff", "woff2", "eot",
    )

    fun isKnownBinaryName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in BINARY_EXTENSIONS

    fun isKnownBinary(file: File): Boolean = isKnownBinaryName(file.name)

    /** True when the first [limit] bytes contain a NUL, which text files never do. */
    fun hasNul(bytes: ByteArray, limit: Int = 8192): Boolean {
        val count = minOf(bytes.size, limit)
        for (index in 0 until count) {
            if (bytes[index].toInt() == 0) return true
        }
        return false
    }

    /** Known binary extension, or a NUL byte in the first 8 KB of the file. */
    fun looksBinary(file: File): Boolean {
        if (isKnownBinary(file)) return true
        return runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                val read = input.read(buffer)
                read > 0 && hasNul(buffer, read)
            }
        }.getOrDefault(false)
    }
}
