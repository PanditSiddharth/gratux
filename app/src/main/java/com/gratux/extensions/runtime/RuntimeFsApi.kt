package com.gratux.extensions.runtime

import com.gratux.extensions.*
import com.gratux.extensions.ExtensionRuntime.ApiException
import com.gratux.linux.Workspace
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** `fs.*` and `workspace.*` APIs, with the workspace sandbox checks. */
internal class RuntimeFsApi(
    private val workspace: Workspace,
    private val gate: RuntimePermissionGate,
    private val callbacks: IdeCallbacks,
) {
    private val watchCounter = AtomicLong(1)

    fun sync(extensionId: String, method: String, p: JSONObject): Any? = when (method) {
        "fs.readFileSync" -> workspace.read(File(pathOf(p, extensionId, write = false)))
        "fs.writeFileSync" -> {
            ensureInsideWorkspace(pathOf(p, extensionId, write = true), extensionId)
            workspace.write(File(pathOf(p, extensionId, write = true)), p.optString("content", ""))
            true
        }
        "fs.exists" -> File(p.optString("path", "")).exists()
        "fs.stat" -> RuntimeFileOps.statOf(File(pathOf(p, extensionId, write = false)))
        "workspace.info" -> workspaceInfo()
        else -> throw ApiException("unknown_method", "Unknown synchronous API '$method'")
    }

    fun handle(extensionId: String, method: String, p: JSONObject): Any? = when (method) {
        "workspace.openFile" -> {
            callbacks.openFile(p.optString("path"), p.optInt("line", 0), p.optInt("column", 0))
            okResult()
        }
        "workspace.saveAll" -> JSONObject().put("saved", callbacks.saveActive())
        "workspace.findFiles" -> findFiles(p)
        "workspace.watch" -> JSONObject().put("id", "w${watchCounter.getAndIncrement()}")
        "workspace.unwatch" -> okResult()

        "fs.readFile" -> workspace.read(File(pathOf(p, extensionId, write = false)))
        "fs.readFileBytes" -> {
            val file = File(pathOf(p, extensionId, write = false))
            if (!file.isFile) throw ApiException("io", "Path is not a file")
            file.inputStream().use(RuntimeFileOps::readBase64)
        }
        "fs.stat" -> RuntimeFileOps.statOf(File(pathOf(p, extensionId, write = false)))
        "fs.writeFile" -> {
            val file = File(pathOf(p, extensionId, write = true))
            ensureInsideWorkspace(file.path, extensionId)
            workspace.write(file, p.optString("content", ""))
            okResult()
        }
        "fs.readDirectory" -> RuntimeFileOps.readDirectory(File(pathOf(p, extensionId, write = false)))
        "fs.createDirectory" -> {
            val file = File(pathOf(p, extensionId, write = true))
            ensureInsideWorkspace(file.path, extensionId)
            if (!file.exists() && !file.mkdirs()) throw ApiException("io", "Could not create ${file.path}")
            okResult()
        }
        "fs.delete" -> {
            val file = File(pathOf(p, extensionId, write = true))
            ensureInsideWorkspace(file.path, extensionId)
            if (!file.deleteRecursively()) throw ApiException("io", "Could not delete ${file.path}")
            okResult()
        }
        "fs.rename" -> {
            val from = File(pathOf(p, "from", extensionId, write = true))
            val to = File(pathOf(p, "to", extensionId, write = true))
            ensureInsideWorkspace(to.path, extensionId)
            if (!from.renameTo(to)) throw ApiException("io", "Could not rename to ${to.path}")
            okResult()
        }
        "fs.copy" -> {
            val from = File(pathOf(p, "from", extensionId, write = true))
            val to = File(pathOf(p, "to", extensionId, write = true))
            ensureInsideWorkspace(to.path, extensionId)
            if (from.isDirectory) RuntimeFileOps.copyTree(from, to) else {
                to.parentFile?.mkdirs()
                from.copyTo(to, overwrite = true)
            }
            okResult()
        }
        else -> unknownApi(method)
    }

    private fun workspaceInfo(): JSONObject {
        val root = workspace.root
        return JSONObject()
            .put("root", root.absolutePath)
            .put("name", root.name)
            .put(
                "folders",
                JSONArray().put(
                    JSONObject().put("path", root.absolutePath).put("name", root.name),
                ),
            )
    }

    private fun findFiles(p: JSONObject): JSONArray {
        val include = p.optString("include", "**/*")
        val exclude = p.optString("exclude", "")
        val max = p.optInt("maxResults", 200).coerceIn(1, 2000)
        val root = workspace.root
        val includeRegex = ProviderSelectors.globToRegex(include)
        val excludeRegex = if (exclude.isBlank()) null else ProviderSelectors.globToRegex(exclude)
        val out = JSONArray()
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty() && out.length() < max) {
            val dir = stack.removeFirst()
            val children = dir.listFiles() ?: continue
            for (file in children) {
                if (file.name == ".git" || file.name == "node_modules" || file.name == ".gratux") continue
                val relative = file.absolutePath.removePrefix(root.absolutePath).removePrefix("/")
                if (file.isDirectory) {
                    stack.add(file)
                    continue
                }
                if (!includeRegex.matches(relative)) continue
                if (excludeRegex?.matches(relative) == true) continue
                out.put(
                    JSONObject()
                        .put("path", file.absolutePath)
                        .put("size", file.length())
                        .put("modified", file.lastModified())
                        .put("isDirectory", false),
                )
                if (out.length() >= max) break
            }
        }
        return out
    }

    private fun pathOf(p: JSONObject, extensionId: String, write: Boolean): String =
        pathOf(p, "path", extensionId, write)

    private fun pathOf(p: JSONObject, key: String, extensionId: String, write: Boolean): String {
        val raw = p.optString(key)
        if (raw.isBlank()) throw ApiException("invalid", "A path is required")
        val file = File(raw).canonicalFile
        val root = workspace.root.canonicalFile
        if (write) ensureInsideWorkspace(file.path, extensionId)
        if (!gate.allowed(extensionId, Permissions.FILESYSTEM_UNRESTRICTED) &&
            file.path != root.path && !file.path.startsWith(root.path + File.separator)
        ) {
            throw ApiException(
                "permission_denied",
                "Path is outside the workspace; declare and grant ${Permissions.FILESYSTEM_UNRESTRICTED}",
            )
        }
        return file.path
    }

    private fun ensureInsideWorkspace(path: String, extensionId: String) {
        if (gate.allowed(extensionId, Permissions.FILESYSTEM_UNRESTRICTED)) return
        val root = workspace.root.canonicalPath
        val target = File(path).canonicalPath
        if (!target.startsWith(root + File.separator) && target != root) {
            throw ApiException("permission_denied", "Writing outside the workspace needs filesystem.unrestricted")
        }
    }
}
