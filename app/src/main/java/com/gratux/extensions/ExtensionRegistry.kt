package com.gratux.extensions

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/** One downloadable release of an extension. */
data class RegistryRelease(
    val version: String,
    /** `asset:extensions/foo.gxp`, `file:/abs/path` or `https://...` (future provider). */
    val location: String,
    val hash: String,
    val notes: String = "",
    val publishedAt: String = "",
)

/**
 * A registry listing. Deliberately independent of the local JSON file: a future
 * Gratux marketplace provider only has to implement [ExtensionRegistryProvider].
 */
data class RegistryExtension(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val publisher: String,
    val type: String,
    val sdkRange: String,
    val categories: List<String>,
    val permissions: List<String>,
    val icon: String = "",
    val verified: Boolean = false,
    val downloads: Long = 0,
    val releases: List<RegistryRelease> = emptyList(),
    val longDescription: String = "",
    val repository: String = "",
) {
    val latest: RegistryRelease? get() = releases.maxWithOrNull { a, b -> Versions.compare(a.version, b.version) }
}

/**
 * Provider interface for extension listings.
 *
 * The app only talks to this interface. `LocalAssetRegistryProvider` reads the
 * bundled `assets/extensions/registry.json`; a remote provider can be added
 * later without touching the installer or the Extensions page.
 */
interface ExtensionRegistryProvider {
    val id: String
    suspend fun list(): List<RegistryExtension>

    /** Opens the package stream for a release. */
    suspend fun open(release: RegistryRelease): InputStream
}

class RegistryException(message: String) : Exception(message)

/** Reads the registry bundled in the APK. */
class LocalAssetRegistryProvider(
    private val context: Context,
    private val assetPath: String = "extensions/registry.json",
) : ExtensionRegistryProvider {

    override val id: String = "local-assets"

    override suspend fun list(): List<RegistryExtension> {
        val text = runCatching {
            context.assets.open(assetPath).use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrElse { throw RegistryException("Bundled registry is missing ($assetPath): ${it.message}") }
        return parse(text)
    }

    override suspend fun open(release: RegistryRelease): InputStream {
        val path = release.location.removePrefix("asset:")
        return context.assets.open(path)
    }

    companion object {
        fun parse(text: String): List<RegistryExtension> {
            val root = try {
                JSONObject(text)
            } catch (e: Exception) {
                throw RegistryException("Registry is not valid JSON: ${e.message}")
            }
            val array = root.optJSONArray("extensions") ?: throw RegistryException("Registry has no extensions array")
            val out = mutableListOf<RegistryExtension>()
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                if (id.isBlank()) continue
                val releases = mutableListOf<RegistryRelease>()
                o.optJSONArray("releases")?.let { arr ->
                    for (j in 0 until arr.length()) {
                        val r = arr.optJSONObject(j) ?: continue
                        val location = r.optString("package", r.optString("location", ""))
                        val hash = r.optString("hash", "")
                        if (location.isBlank()) continue
                        releases += RegistryRelease(
                            version = r.optString("version", o.optString("version", "0.0.0")),
                            location = location,
                            hash = hash,
                            notes = r.optString("notes", ""),
                            publishedAt = r.optString("date", ""),
                        )
                    }
                }
                if (releases.isEmpty()) {
                    val location = o.optString("package", "")
                    if (location.isNotBlank()) {
                        releases += RegistryRelease(
                            version = o.optString("version", "0.0.0"),
                            location = location,
                            hash = o.optString("hash", ""),
                        )
                    }
                }
                val categories = mutableListOf<String>()
                o.optJSONArray("categories")?.let { c ->
                    for (j in 0 until c.length()) categories += c.optString(j)
                }
                val permissions = mutableListOf<String>()
                o.optJSONArray("permissions")?.let { p ->
                    for (j in 0 until p.length()) permissions += p.optString(j)
                }
                out += RegistryExtension(
                    id = id,
                    name = o.optString("name", id),
                    description = o.optString("description", ""),
                    version = o.optString("version", "0.0.0"),
                    publisher = o.optString("publisher", id.substringBefore('.')),
                    type = o.optString("type", "typescript"),
                    sdkRange = o.optString("sdk", "*"),
                    categories = categories,
                    permissions = permissions,
                    icon = o.optString("icon", ""),
                    verified = o.optBoolean("verified", false),
                    downloads = o.optLong("downloads", 0),
                    releases = releases,
                    longDescription = o.optString("longDescription", ""),
                    repository = o.optString("repository", ""),
                )
            }
            return out.sortedBy { it.name.lowercase() }
        }
    }
}

/** In-memory fallback used by unit tests and by the app when the asset is missing. */
class StaticRegistryProvider(
    override val id: String,
    private val entries: List<RegistryExtension>,
) : ExtensionRegistryProvider {
    override suspend fun list(): List<RegistryExtension> = entries
    override suspend fun open(release: RegistryRelease): InputStream =
        throw RegistryException("Static provider cannot open ${release.location}")
}

internal fun JSONArray.toStringList(): List<String> =
    (0 until length()).map { optString(it) }

internal fun jsonStringList(value: List<String>): JSONArray {
    val array = JSONArray()
    value.forEach { array.put(it) }
    return array
}

internal fun File.ensureParent(): File {
    parentFile?.mkdirs()
    return this
}
