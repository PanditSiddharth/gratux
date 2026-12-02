package com.gratux.linux

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * Tiny static file server behind the Run button for HTML files.
 *
 * A browser cannot open files from the app's private folder (and file:// pages cannot load
 * their relative CSS/JS/module imports reliably), so the workspace is served on
 * http://127.0.0.1:<port>/ instead. It only listens on the loopback interface, only answers
 * GET/HEAD, and never leaves the served folder. Responses are sent with `no-store`, so a
 * browser refresh always shows the latest saved edit.
 */
class StaticServer {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var root: File? = null
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "gratux-static").apply { isDaemon = true }
    }

    /** Serves [dir] and returns the port. The port stays the same while the server runs. */
    @Synchronized
    fun serve(dir: File): Int {
        root = dir.canonicalFile
        val running = server
        if (running != null && !running.isClosed) return running.localPort
        val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        server = socket
        pool.execute { acceptLoop(socket) }
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                break
            }
            pool.execute { runCatching { handle(client) } }
        }
    }

    private fun handle(client: Socket) {
        client.use { c ->
            c.soTimeout = 15_000
            val reader = c.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine() ?: return
            // Request headers are not needed; read them to the blank line.
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }
            val out = BufferedOutputStream(c.getOutputStream())
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0)
            if (parts.size < 2 || (method != "GET" && method != "HEAD")) {
                text(out, 405, "Method Not Allowed", "Method not allowed", false)
                return
            }
            val head = method == "HEAD"
            val base = root ?: run {
                text(out, 503, "Service Unavailable", "No folder is being served", head)
                return
            }
            val rawPath = parts[1].substringBefore('?').substringBefore('#')
            val decoded = try {
                // "+" is a literal plus in a path, URLDecoder would turn it into a space.
                URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")
            } catch (e: Exception) {
                rawPath
            }
            val target = try {
                File(base, decoded.trimStart('/')).canonicalFile
            } catch (e: Exception) {
                text(out, 400, "Bad Request", "Bad request", head)
                return
            }
            val inside = target.path == base.path || target.path.startsWith(base.path + File.separator)
            if (!inside) {
                text(out, 403, "Forbidden", "Forbidden", head)
                return
            }
            if (target.isDirectory) {
                if (!rawPath.endsWith("/")) {
                    // Relative links inside the folder need the trailing slash.
                    respond(out, 301, "Moved Permanently", "text/plain", ByteArray(0), head, "Location: $rawPath/\r\n")
                    return
                }
                val index = File(target, "index.html")
                if (index.isFile) {
                    sendFile(out, index, head)
                } else {
                    html(out, listing(target, base, decoded), head)
                }
                return
            }
            if (!target.isFile) {
                text(out, 404, "Not Found", "Not found: $decoded", head)
                return
            }
            sendFile(out, target, head)
        }
    }

    private fun sendFile(out: OutputStream, file: File, head: Boolean) {
        val header = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: ${mimeOf(file)}\r\n" +
            "Content-Length: ${file.length()}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        if (!head) {
            FileInputStream(file).use { it.copyTo(out, 64 * 1024) }
        }
        out.flush()
    }

    private fun respond(
        out: OutputStream,
        code: Int,
        status: String,
        type: String,
        body: ByteArray,
        head: Boolean,
        extraHeaders: String = "",
    ) {
        val header = "HTTP/1.1 $code $status\r\n" +
            "Content-Type: $type\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n" +
            extraHeaders + "\r\n"
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        if (!head) out.write(body)
        out.flush()
    }

    private fun text(out: OutputStream, code: Int, status: String, message: String, head: Boolean) =
        respond(out, code, status, "text/plain; charset=utf-8", message.toByteArray(Charsets.UTF_8), head)

    private fun html(out: OutputStream, page: String, head: Boolean) =
        respond(out, 200, "OK", "text/html; charset=utf-8", page.toByteArray(Charsets.UTF_8), head)

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Plain folder listing, shown when a folder has no index.html. */
    private fun listing(dir: File, base: File, shownPath: String): String {
        val names = dir.listFiles()
            ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            ?: emptyList()
        val sb = StringBuilder()
        sb.append("<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
        sb.append("<title>").append(escape(shownPath)).append("</title>")
        sb.append("<body style=\"font-family:monospace;padding:12px\"><h3>Index of ").append(escape(shownPath)).append("</h3><ul>")
        if (dir.path != base.path) sb.append("<li><a href=\"../\">../</a></li>")
        for (f in names) {
            val suffix = if (f.isDirectory) "/" else ""
            val href = java.net.URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")
            sb.append("<li><a href=\"").append(href).append(suffix).append("\">")
                .append(escape(f.name)).append(suffix).append("</a></li>")
        }
        sb.append("</ul></body>")
        return sb.toString()
    }

    private fun mimeOf(file: File): String = when (file.extension.lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js", "mjs", "cjs" -> "text/javascript; charset=utf-8"
        "json", "map" -> "application/json; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "ico" -> "image/x-icon"
        "txt", "md" -> "text/plain; charset=utf-8"
        "xml" -> "application/xml; charset=utf-8"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "mp3" -> "audio/mpeg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "wasm" -> "application/wasm"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}
