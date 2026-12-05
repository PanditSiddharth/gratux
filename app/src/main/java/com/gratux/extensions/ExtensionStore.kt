package com.gratux.extensions

import android.content.Context
import com.gratux.linux.TermuxEnv
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Persisted state of one installed extension. The manifest lives on disk (it is
 * re-parsed on every start so a broken package is detected), everything the user
 * can change is kept in `extensions-state/installed.json`.
 */
data class InstalledExtension(
    val id: String,
    val version: String,
    val enabled: Boolean,
    val grantedPermissions: Set<String>,
    val installedAt: Long,
    val updatedAt: Long,
    val source: String,
    val packageHash: String,
    val verified: Boolean,
)

/**
 * Filesystem layout of the extension platform.
 *
 *   filesDir/extensions/<id>/gratux.json        installed extension package
 *   filesDir/extensions/<id>/dist/extension.js
 *   filesDir/extension-data/<id>/               private extension storage
 *   filesDir/extensions-state/installed.json    enabled/permission state
 *   filesDir/extensions-state/logs/<id>.log     captured host logs
 */
class ExtensionPaths(private val context: Context) {
    val extensionsRoot: File = File(context.filesDir, "extensions")
    val dataRoot: File = File(context.filesDir, "extension-data")
    val stateRoot: File = File(context.filesDir, "extensions-state")
    val installedFile: File = File(stateRoot, "installed.json")
    val logsRoot: File = File(stateRoot, "logs")

    fun packageDir(id: String): File = File(extensionsRoot, id)
    fun dataDir(id: String): File = File(dataRoot, id)
    fun logFile(id: String): File = File(logsRoot, "$id.log")

    fun ensure() {
        extensionsRoot.mkdirs()
        dataRoot.mkdirs()
        stateRoot.mkdirs()
        logsRoot.mkdirs()
    }
}

/**
 * Thread-safe store of installed extension state. All writes are atomic
 * (temporary file + rename) so a killed process cannot leave half a JSON file.
 */
class ExtensionStore(private val paths: ExtensionPaths) {

    private val lock = Any()
    private var cache: MutableMap<String, InstalledExtension>? = null

    fun all(): List<InstalledExtension> = synchronized(lock) { load().values.toList() }

    fun get(id: String): InstalledExtension? = synchronized(lock) { load()[id] }

    fun put(extension: InstalledExtension): InstalledExtension = synchronized(lock) {
        val map = load()
        map[extension.id] = extension
        persist(map)
        extension
    }

    fun remove(id: String): Boolean = synchronized(lock) {
        val map = load()
        val removed = map.remove(id) != null
        if (removed) persist(map)
        removed
    }

    fun setEnabled(id: String, enabled: Boolean): InstalledExtension? = synchronized(lock) {
        val map = load()
        val current = map[id] ?: return null
        val next = current.copy(enabled = enabled, updatedAt = System.currentTimeMillis())
        map[id] = next
        persist(map)
        next
    }

    fun grant(id: String, permissions: Collection<String>): InstalledExtension? = synchronized(lock) {
        val map = load()
        val current = map[id] ?: return null
        val next = current.copy(
            grantedPermissions = current.grantedPermissions + permissions,
            updatedAt = System.currentTimeMillis(),
        )
        map[id] = next
        persist(map)
        next
    }

    fun revoke(id: String, permission: String): InstalledExtension? = synchronized(lock) {
        val map = load()
        val current = map[id] ?: return null
        val next = current.copy(
            grantedPermissions = current.grantedPermissions - permission,
            updatedAt = System.currentTimeMillis(),
        )
        map[id] = next
        persist(map)
        next
    }

    private fun load(): MutableMap<String, InstalledExtension> {
        cache?.let { return it }
        paths.ensure()
        val map = linkedMapOf<String, InstalledExtension>()
        if (paths.installedFile.isFile) {
            runCatching {
                val root = JSONObject(paths.installedFile.readText())
                val array = root.optJSONArray("extensions") ?: JSONArray()
                for (i in 0 until array.length()) {
                    val o = array.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    if (id.isBlank()) continue
                    val granted = mutableSetOf<String>()
                    o.optJSONArray("grantedPermissions")?.let { g ->
                        for (j in 0 until g.length()) granted += g.optString(j)
                    }
                    map[id] = InstalledExtension(
                        id = id,
                        version = o.optString("version", "0.0.0"),
                        enabled = o.optBoolean("enabled", true),
                        grantedPermissions = granted,
                        installedAt = o.optLong("installedAt", 0L),
                        updatedAt = o.optLong("updatedAt", 0L),
                        source = o.optString("source", ""),
                        packageHash = o.optString("packageHash", ""),
                        verified = o.optBoolean("verified", false),
                    )
                }
            }
        }
        cache = map
        return map
    }

    private fun persist(map: Map<String, InstalledExtension>) {
        paths.ensure()
        val array = JSONArray()
        map.values.sortedBy { it.id }.forEach { e ->
            array.put(
                JSONObject()
                    .put("id", e.id)
                    .put("version", e.version)
                    .put("enabled", e.enabled)
                    .put("grantedPermissions", JSONArray(e.grantedPermissions.toList().sorted()))
                    .put("installedAt", e.installedAt)
                    .put("updatedAt", e.updatedAt)
                    .put("source", e.source)
                    .put("packageHash", e.packageHash)
                    .put("verified", e.verified),
            )
        }
        val root = JSONObject().put("schemaVersion", 1).put("extensions", array)
        val tmp = File(paths.installedFile.parentFile, "installed.json.tmp")
        tmp.writeText(root.toString(2))
        if (!tmp.renameTo(paths.installedFile)) {
            paths.installedFile.writeText(root.toString(2))
            tmp.delete()
        }
        cache = map.toMutableMap()
    }
}

/** SHA-256 of a file, used to verify registry packages and detect local edits. */
object Hashes {
    fun sha256(file: File): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Per-extension key/value storage and settings, persisted as JSON. */
class ExtensionStorage(private val paths: ExtensionPaths, private val env: TermuxEnv) {

    private val lock = Any()

    private fun valueFile(id: String): File = File(paths.dataDir(id), "storage.json")

    private fun read(id: String): MutableMap<String, String> {
        val file = valueFile(id)
        val map = linkedMapOf<String, String>()
        if (!file.isFile) return map
        runCatching {
            val json = JSONObject(file.readText())
            for (key in json.keys()) {
                json.opt(key)?.let { map[key] = it.toString() }
            }
        }
        return map
    }

    private fun write(id: String, map: Map<String, String>) {
        val dir = paths.dataDir(id)
        dir.mkdirs()
        val json = JSONObject()
        map.forEach { (k, v) -> json.put(k, v) }
        val tmp = File(dir, "storage.json.tmp")
        tmp.writeText(json.toString(2))
        if (!tmp.renameTo(valueFile(id))) {
            valueFile(id).writeText(json.toString(2))
            tmp.delete()
        }
    }

    fun get(id: String, key: String): String? = synchronized(lock) { read(id)[key] }

    fun keys(id: String): List<String> = synchronized(lock) { read(id).keys.sorted() }

    fun set(id: String, key: String, value: String?) = synchronized(lock) {
        val map = read(id)
        if (value == null) map.remove(key) else map[key] = value
        write(id, map)
    }

    fun clear(id: String) = synchronized(lock) {
        paths.dataDir(id).deleteRecursively()
    }

    /** Global settings (key -> JSON value) shared by all extensions. */
    fun globalSettings(scope: String): JSONObject {
        val file = File(paths.stateRoot, "settings.json")
        val root = if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()) else JSONObject()
        return root.optJSONObject(scope) ?: JSONObject()
    }

    fun writeGlobalSettings(scope: String, values: Map<String, Any?>) {
        synchronized(lock) {
            paths.ensure()
            val file = File(paths.stateRoot, "settings.json")
            val root = if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()) else JSONObject()
            val section = root.optJSONObject(scope) ?: JSONObject()
            values.forEach { (k, v) -> if (v == null) section.remove(k) else section.put(k, v) }
            root.put(scope, section)
            val tmp = File(file.parentFile, "settings.json.tmp")
            tmp.writeText(root.toString(2))
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString(2))
                tmp.delete()
            }
        }
    }

    /** Workspace settings live in <root>/.gratux/settings.json. */
    fun workspaceSettings(root: File, scope: String): JSONObject {
        val file = File(File(root, ".gratux"), "settings.json")
        if (!file.isFile) return JSONObject()
        return runCatching { JSONObject(file.readText()).optJSONObject(scope) }.getOrNull() ?: JSONObject()
    }

    fun writeWorkspaceSettings(root: File, scope: String, values: Map<String, Any?>) {
        synchronized(lock) {
            val dir = File(root, ".gratux")
            dir.mkdirs()
            val file = File(dir, "settings.json")
            val rootJson = if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()) else JSONObject()
            val section = rootJson.optJSONObject(scope) ?: JSONObject()
            values.forEach { (k, v) -> if (v == null) section.remove(k) else section.put(k, v) }
            rootJson.put(scope, section)
            file.writeText(rootJson.toString(2))
        }
    }

    /** Absolute path of the workspace-level config file, for the SDK/Uri helpers. */
    fun workspaceSettingsFile(root: File): File = File(File(root, ".gratux"), "settings.json")

    fun env(): TermuxEnv = env
}
