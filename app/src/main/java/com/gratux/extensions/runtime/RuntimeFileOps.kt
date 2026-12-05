package com.gratux.extensions.runtime

import android.util.Base64
import com.gratux.extensions.ExtensionRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/** Stateless file helpers used by the `fs.*` and `android.*Document*` APIs. */
internal object RuntimeFileOps {

    const val MAX_BINARY_READ_BYTES = 16L * 1024 * 1024

    fun readDirectory(file: File): JSONArray {
        val out = JSONArray()
        file.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))?.forEach { child ->
            out.put(
                JSONObject()
                    .put("name", child.name)
                    .put("path", child.absolutePath)
                    .put("type", if (child.isDirectory) "directory" else "file"),
            )
        }
        return out
    }

    fun statOf(file: File): JSONObject = JSONObject()
        .put("type", if (file.isDirectory) "directory" else if (file.isFile) "file" else "unknown")
        .put("size", if (file.isFile) file.length() else 0)
        .put("modified", file.lastModified())
        .put("path", file.absolutePath)

    fun copyTree(source: File, target: File) {
        target.mkdirs()
        source.listFiles()?.forEach { child ->
            val out = File(target, child.name)
            if (child.isDirectory) copyTree(child, out) else child.copyTo(out, overwrite = true)
        }
    }

    fun readBase64(input: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_BINARY_READ_BYTES) {
                throw ExtensionRuntime.ApiException("too_large", "Binary document exceeds the 16 MB SDK read limit")
            }
            output.write(buffer, 0, read)
        }
        return Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
    }

    /** Language id for a file: just its lower-case extension. */
    fun languageOf(file: File?): String {
        if (file == null) return ""
        return file.extension.lowercase()
    }
}
