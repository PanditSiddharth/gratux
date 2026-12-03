package com.gratux.extensions

import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Registry served by the Gratux marketplace (https://gratux.studic.in).
 *
 * `GET /api/v1/registry` returns the same JSON as the bundled
 * `assets/extensions/registry.json`, so it is parsed with
 * [LocalAssetRegistryProvider.parse]. Release `package` values are absolute
 * https URLs; their `hash` (sha256 of the .gxp bytes) is verified by
 * [ExtensionInstaller.installZip] before anything is extracted, so the storage
 * host behind the redirect does not have to be trusted.
 *
 * The last good response is cached in [cacheDir] (with its ETag), so the
 * Extensions page still lists the marketplace while the device is offline.
 */
class RemoteRegistryProvider(
    private val cacheDir: File,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : ExtensionRegistryProvider {

    override val id: String = "gratux-marketplace"

    private val cacheFile get() = File(cacheDir, "marketplace-registry.json")
    private val etagFile get() = File(cacheDir, "marketplace-registry.etag")

    override suspend fun list(): List<RegistryExtension> {
        cacheDir.mkdirs()
        val url = URL("${baseUrl.trimEnd('/')}/api/v1/registry")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Gratux/${ExtensionPlatform.SDK_VERSION} (Android)")
            val etag = runCatching { etagFile.readText().trim() }.getOrNull()
            if (!etag.isNullOrBlank() && cacheFile.isFile) setRequestProperty("If-None-Match", etag)
        }
        try {
            return when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> parseCache()
                in 200..299 -> {
                    val text = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    // Parse first: a broken response must never replace a good cache.
                    val parsed = LocalAssetRegistryProvider.parse(text)
                    runCatching {
                        cacheFile.writeText(text)
                        val etag = connection.getHeaderField("ETag")
                        if (etag != null) etagFile.writeText(etag) else etagFile.delete()
                    }
                    parsed
                }
                in 500..599 -> if (cacheFile.isFile) {
                    parseCache()
                } else {
                    throw RegistryException("Marketplace answered HTTP $code")
                }
                else -> throw RegistryException("Marketplace answered HTTP $code")
            }
        } catch (e: RegistryException) {
            throw e
        } catch (e: Exception) {
            // Offline or DNS/TLS failure: fall back to the last good copy if there is one.
            if (cacheFile.isFile) return parseCache()
            throw RegistryException("Could not reach the marketplace: ${e.message}")
        } finally {
            connection.disconnect()
        }
    }

    private fun parseCache(): List<RegistryExtension> =
        LocalAssetRegistryProvider.parse(cacheFile.readText())

    override suspend fun open(release: RegistryRelease): InputStream {
        val location = release.location
        if (!location.startsWith("https://")) {
            throw RegistryException("Only https package links are allowed (got $location)")
        }
        if (release.hash.isBlank()) {
            throw RegistryException("The marketplace release has no checksum; refusing to install it")
        }
        val connection = (URL(location).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Gratux/${ExtensionPlatform.SDK_VERSION} (Android)")
        }
        val code = connection.responseCode
        if (code !in 200..299) {
            connection.disconnect()
            throw RegistryException("Package download failed: HTTP $code")
        }
        return object : FilterInputStream(connection.inputStream) {
            override fun close() {
                try {
                    super.close()
                } finally {
                    connection.disconnect()
                }
            }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://gratux.studic.in"
    }
}

/**
 * Combines the registry bundled in the APK with the marketplace.
 *
 *  - list(): bundled entries first, marketplace entries replace bundled ones with
 *    the same id. If the marketplace is unreachable the bundled list is still shown
 *    ([remoteError] says why).
 *  - open(): `asset:` / `file:` releases come from the local provider, `https://`
 *    releases from the marketplace provider.
 */
class CompositeRegistryProvider(
    private val local: ExtensionRegistryProvider,
    private val remote: ExtensionRegistryProvider,
) : ExtensionRegistryProvider {

    override val id: String = "${local.id}+${remote.id}"

    /** Why the last marketplace refresh failed, or null when it worked. */
    @Volatile
    var remoteError: String? = null
        private set

    override suspend fun list(): List<RegistryExtension> {
        val bundled = runCatching { local.list() }.getOrDefault(emptyList())
        val online = try {
            remote.list().also { remoteError = null }
        } catch (e: Exception) {
            remoteError = e.message ?: e.javaClass.simpleName
            emptyList()
        }
        if (bundled.isEmpty() && online.isEmpty()) {
            throw RegistryException(remoteError ?: "No extensions are available")
        }
        val merged = LinkedHashMap<String, RegistryExtension>()
        bundled.forEach { merged[it.id] = it }
        online.forEach { merged[it.id] = it }
        return merged.values.sortedBy { it.name.lowercase() }
    }

    override suspend fun open(release: RegistryRelease): InputStream = when {
        release.location.startsWith("https://", ignoreCase = true) -> remote.open(release)
        release.location.startsWith("http://", ignoreCase = true) ->
            throw RegistryException("Marketplace extensions must be downloaded over HTTPS")
        else -> local.open(release)
    }
}
