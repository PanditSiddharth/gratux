package com.gratux.extensions.runtime

import com.gratux.extensions.ExtensionPaths
import java.util.concurrent.ConcurrentHashMap

/** Per-extension log files. */
internal class RuntimeLogs(private val paths: ExtensionPaths) {
    private val logFiles = ConcurrentHashMap<String, java.io.BufferedWriter>()

    fun write(extensionId: String, level: String, message: String) {
        val writer = logFiles.getOrPut(extensionId) {
            val file = paths.logFile(extensionId)
            file.parentFile?.mkdirs()
            file.appendText("")
            file.bufferedWriter()
        }
        runCatching {
            writer.write("${System.currentTimeMillis()} [$level] $message\n")
            writer.flush()
        }
    }

    fun close() {
        logFiles.values.forEach { runCatching { it.close() } }
        logFiles.clear()
    }
}
