package com.gratux.extensions

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.webkit.WebResourceResponse
import com.gratux.linux.Workspace
import java.io.File
import java.io.EOFException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * `contributes.fileOpeners` in `gratux.json`:
 *
 * ```json
 * "fileOpeners": [
 *   { "title": "Video Player", "extensions": ["mp4", "webm"], "command": "mp4Player.openFile", "priority": 10 }
 * ]
 * ```
 *
 * Tapping a file with one of those extensions in the explorer runs `command` with the
 * absolute path as its first argument instead of loading the file into the text editor.
 * When several enabled extensions claim an extension, the highest `priority` wins.
 */
class FileOpeners(
    private val paths: ExtensionPaths,
    private val store: ExtensionStore,
) {
    data class Opener(
        val extensionId: String,
        val title: String,
        val command: String,
        val extensions: Set<String>,
        val priority: Int,
    )

    /** The opener that should handle [file], or null when no enabled extension claims it. */
    fun find(file: File): Opener? {
        val extension = file.extension.lowercase()
        if (extension.isEmpty()) return null
        var best: Opener? = null
        for (entry in store.all().sortedBy { it.id }) {
            if (!entry.enabled) continue
            for (opener in openersOf(entry.id)) {
                if (extension !in opener.extensions) continue
                val current = best
                if (current == null || opener.priority > current.priority) best = opener
            }
        }
        return best
    }

    /** Read from disk on every call: a handful of tiny manifests, and always up to date. */
    private fun openersOf(extensionId: String): List<Opener> {
        val manifest = runCatching { ManifestParser.parse(paths.packageDir(extensionId)) }.getOrNull()
            ?: return emptyList()
        return manifest.contributes.fileOpeners.map { opener ->
            Opener(
                extensionId = extensionId,
                title = opener.title,
                command = opener.command,
                extensions = opener.extensions,
                priority = opener.priority,
            )
        }
    }
}

/**
 * Streams workspace files and user-picked Android documents to extension WebViews, with
 * HTTP Range support, so media can play and seek without loading the complete file into
 * the base64 bridge.
 *
 * URL shape (served by `ExtensionViewPanel`):
 * Workspace: `https://gratux.extension/<extensionId>/__file__/<absolute path>`
 * Android document: `https://gratux.extension/<extensionId>/__document__?uri=<encoded content URI>`
 *
 * Workspace files require `filesystem.read` and stay inside the workspace unless
 * `filesystem.unrestricted` was granted. Picked documents require `android.documents`.
 */
class WorkspaceFileServer(
    private val workspace: Workspace,
    private val store: ExtensionStore,
    private val contentResolver: ContentResolver,
) {
    /** Canonical file the extension may read, or null when access is not allowed. */
    fun resolve(extensionId: String, rawPath: String): File? {
        val entry = store.get(extensionId) ?: return null
        if (!entry.enabled) return null
        val granted = entry.grantedPermissions
        if (Permissions.FILESYSTEM_READ !in granted) return null
        return runCatching {
            val file = File(rawPath).canonicalFile
            val root = workspace.root.canonicalFile
            val inside = file.path == root.path || file.path.startsWith(root.path + File.separator)
            if (file.isFile && (inside || Permissions.FILESYSTEM_UNRESTRICTED in granted)) file else null
        }.getOrNull()
    }

    /** Full response, or a 206 partial response when the request carries a `Range` header. */
    fun respond(file: File, rangeHeader: String?): WebResourceResponse {
        val length = file.length()
        val mimeType = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.extension.lowercase())
            ?: "application/octet-stream"
        val headers = mutableMapOf(
            "Accept-Ranges" to "bytes",
            "Cache-Control" to "no-store",
        )
        val range = parseRange(rangeHeader, length)
        return if (range == null) {
            headers["Content-Length"] = length.toString()
            WebResourceResponse(mimeType, null, 200, "OK", headers, SliceStream(file, 0L, length))
        } else {
            val size = range.last - range.first + 1
            headers["Content-Length"] = size.toString()
            headers["Content-Range"] = "bytes ${range.first}-${range.last}/$length"
            WebResourceResponse(mimeType, null, 206, "Partial Content", headers, SliceStream(file, range.first, size))
        }
    }

    /** Whether this extension can stream a user-picked Android content URI. */
    fun canReadDocument(extensionId: String, rawUri: String): Boolean {
        val entry = store.get(extensionId) ?: return false
        if (!entry.enabled || Permissions.ANDROID_DOCUMENTS !in entry.grantedPermissions) return false
        return runCatching { Uri.parse(rawUri).scheme == ContentResolver.SCHEME_CONTENT }.getOrDefault(false)
    }

    /**
     * Streams a picked document directly from its content provider. Unlike the SDK byte
     * bridge this does not buffer the whole document, and supports range requests when the
     * provider reports its size.
     */
    fun respondDocument(extensionId: String, rawUri: String, rangeHeader: String?): WebResourceResponse {
        if (!canReadDocument(extensionId, rawUri)) {
            throw SecurityException("The extension does not have permission to read this document")
        }
        val uri = Uri.parse(rawUri)
        val size = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst() && index >= 0 && !cursor.isNull(index)) {
                cursor.getLong(index).takeIf { it >= 0L }
            } else {
                null
            }
        }
        val mimeType = contentResolver.getType(uri)
            ?: MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(uri.lastPathSegment?.substringAfterLast('.')?.lowercase())
            ?: "application/octet-stream"
        val headers = mutableMapOf("Cache-Control" to "no-store")
        if (size != null) headers["Accept-Ranges"] = "bytes"
        val range = size?.let { parseRange(rangeHeader, it) }
        val input = contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open the selected document")

        if (range == null) {
            if (size != null) headers["Content-Length"] = size.toString()
            return WebResourceResponse(mimeType, null, 200, "OK", headers, input)
        }

        val length = range.last - range.first + 1
        try {
            skipFully(input, range.first)
        } catch (error: Exception) {
            input.close()
            throw error
        }
        headers["Content-Length"] = length.toString()
        headers["Content-Range"] = "bytes ${range.first}-${range.last}/$size"
        return WebResourceResponse(
            mimeType,
            null,
            206,
            "Partial Content",
            headers,
            LimitedInputStream(input, length),
        )
    }

    /** Supports `bytes=a-b`, `bytes=a-` and `bytes=-n`; anything else falls back to the full file. */
    private fun parseRange(header: String?, length: Long): LongRange? {
        if (header.isNullOrBlank() || length <= 0L || !header.startsWith("bytes=")) return null
        val spec = header.removePrefix("bytes=").substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val first = spec.substring(0, dash).trim()
        val last = spec.substring(dash + 1).trim()
        val start: Long
        val end: Long
        if (first.isEmpty()) {
            val suffix = last.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            start = (length - suffix).coerceAtLeast(0L)
            end = length - 1
        } else {
            start = first.toLongOrNull() ?: return null
            end = if (last.isEmpty()) length - 1 else (last.toLongOrNull() ?: return null).coerceAtMost(length - 1)
        }
        if (start > end || start >= length) return null
        return start..end
    }

    private fun skipFully(input: InputStream, amount: Long) {
        var remaining = amount
        val buffer = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw EOFException("The selected document ended before the requested range")
            if (read == 0) {
                if (input.read() < 0) throw EOFException("The selected document ended before the requested range")
                remaining--
            } else {
                remaining -= read
            }
        }
    }

    private class LimitedInputStream(
        private val input: InputStream,
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            return input.read().also { if (it >= 0) remaining-- }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0L) return -1
            val count = input.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (count > 0) remaining -= count
            return count
        }

        override fun available(): Int = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()

        override fun close() = input.close()
    }

    /** Reads at most [remaining] bytes of [file] starting at [start]. */
    private class SliceStream(file: File, start: Long, private var remaining: Long) : InputStream() {
        private val input = RandomAccessFile(file, "r").also { it.seek(start) }

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val value = input.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0L) return -1
            val wanted = minOf(length.toLong(), remaining).toInt()
            val count = input.read(buffer, offset, wanted)
            if (count > 0) remaining -= count
            return count
        }

        override fun available(): Int = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()

        override fun close() {
            runCatching { input.close() }
        }
    }
}
