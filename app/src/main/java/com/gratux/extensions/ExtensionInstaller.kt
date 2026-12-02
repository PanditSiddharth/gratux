package com.gratux.extensions

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

class InstallException(message: String) : Exception(message)

/**
 * Installs, updates and removes extension packages.
 *
 * Installation is transactional: the package is extracted into a staging folder,
 * validated, and only then moved into `extensions/<id>`. The previous version is
 * kept as `<id>.old` until the new one is in place, so a failed update restores
 * the working copy. Nothing is executed during installation.
 */
class ExtensionInstaller(
    private val context: Context,
    private val paths: ExtensionPaths,
    private val store: ExtensionStore,
) {

    /** Extensions may not shadow these top-level folders. */
    private val reservedIds = setOf("extension-data", "extensions-state")

    data class Result(val manifest: ExtensionManifest, val installed: InstalledExtension)

    /**
     * Installs a `.gxp` (zip) package.
     *
     * @param expectedHash optional "sha256:..." from the registry; when present it
     *   must match the bytes, otherwise the package is rejected.
     * @param grantedPermissions permissions the user accepted in the install dialog.
     *   Defaults to all declared permissions.
     */
    fun installZip(
        input: InputStream,
        expectedHash: String? = null,
        source: String = "manual",
        verified: Boolean = false,
        grantedPermissions: Set<String>? = null,
    ): Result {
        paths.ensure()
        val staging = File(paths.stateRoot, "staging-${UUID.randomUUID()}")
        staging.mkdirs()
        // The hash must cover the bytes that were downloaded, not the extracted
        // tree, so the package is spooled to a temporary file first.
        val packageFile = File(paths.stateRoot, "download-${UUID.randomUUID()}.gxp")
        try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            var total = 0L
            packageFile.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_TOTAL_BYTES) {
                        throw InstallException("Package is larger than ${MAX_TOTAL_BYTES / 1024 / 1024} MB")
                    }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
            val hash = "sha256:" + digest.digest().joinToString("") { "%02x".format(it) }
            if (!expectedHash.isNullOrBlank() && !verifyHash(expectedHash, hash)) {
                throw InstallException("Package checksum does not match the registry (expected $expectedHash)")
            }
            extractZip(packageFile.inputStream(), staging)
            return installStaged(staging, hash, source, verified, grantedPermissions)
        } catch (e: Throwable) {
            staging.deleteRecursively()
            throw e
        } finally {
            packageFile.delete()
            input.close()
        }
    }

    /**
     * Installs an already extracted folder (SAF folder picker, development flow).
     */
    fun installFolder(sourceDir: File, source: String = "folder", verified: Boolean = false): Result {
        paths.ensure()
        val staging = File(paths.stateRoot, "staging-${UUID.randomUUID()}")
        staging.mkdirs()
        try {
            copyFolder(sourceDir, staging)
            val hash = Hashes.sha256(File(staging, "gratux.json"))
            return installStaged(staging, hash, source, verified, null)
        } catch (e: Throwable) {
            staging.deleteRecursively()
            throw e
        }
    }

    /** Installs a package selected through the Storage Access Framework. */
    fun installZipFromUri(uri: Uri, source: String = "document"): Result =
        context.contentResolver.openInputStream(uri)?.use { installZip(it, source = source) }
            ?: throw InstallException("Could not open the selected package")

    /** Installs a folder selected through the Storage Access Framework. */
    fun installFolderFromUri(uri: Uri, source: String = "document-tree"): Result {
        val tree = DocumentFile.fromTreeUri(context, uri)
            ?: throw InstallException("Could not read the selected folder")
        paths.ensure()
        val staging = File(paths.stateRoot, "staging-${UUID.randomUUID()}")
        staging.mkdirs()
        try {
            copyDocumentTree(tree, staging)
            val hash = Hashes.sha256(File(staging, "gratux.json"))
            return installStaged(staging, hash, source, false, null)
        } catch (e: Throwable) {
            staging.deleteRecursively()
            throw e
        }
    }

    suspend fun installFromRegistry(provider: ExtensionRegistryProvider, entry: RegistryExtension): Result {
        val release = entry.latest ?: throw InstallException("${entry.name} has no release")
        val declared = entry.permissions.toSet()
        val verified = entry.verified
        return withContext(Dispatchers.IO) {
            val stream = try {
                provider.open(release)
            } catch (e: Exception) {
                throw InstallException("Could not open ${entry.name}: ${e.message}")
            }
            try {
                installZip(
                    input = stream,
                    expectedHash = release.hash.ifBlank { null },
                    source = "${provider.id}:${release.location}",
                    verified = verified,
                    grantedPermissions = declared,
                )
            } finally {
                runCatching { stream.close() }
            }
        }
    }

    private fun installStaged(
        staging: File,
        packageHash: String,
        source: String,
        verified: Boolean,
        grantedPermissions: Set<String>?,
    ): Result {
        // Packages may have the manifest at the root or inside one wrapper folder.
        var root = staging
        if (!File(staging, "gratux.json").isFile) {
            val children = staging.listFiles()?.filter { it.isDirectory } ?: emptyList()
            val candidate = children.singleOrNull()?.takeIf { File(it, "gratux.json").isFile }
                ?: throw InstallException("gratux.json not found in the package")
            root = candidate
        }

        val manifest = try {
            ManifestParser.parse(root)
        } catch (e: ManifestException) {
            throw InstallException("Invalid manifest: ${e.message}")
        }

        if (manifest.id in reservedIds || manifest.id.contains('/') || manifest.id.contains("..")) {
            throw InstallException("Invalid extension id '${manifest.id}'")
        }

        val arch = manifest.supportedArchitectures
        if (arch.isNotEmpty()) {
            val current = TermuxArch.current
            if (!arch.contains(current)) {
                throw InstallException("This package supports ${arch.joinToString()} (device: $current)")
            }
        }

        if (manifest.hasCode) {
            val main = manifest.mainFile
            if (!main.isFile) throw InstallException("Entry point '${manifest.main}' is missing")
            if (main.length() > MAX_ENTRY_BYTES) throw InstallException("Entry point is larger than ${MAX_ENTRY_BYTES / 1024 / 1024} MB")
        }

        for (dependency in manifest.dependencies) {
            if (store.get(dependency) == null) {
                throw InstallException("Requires extension '$dependency', which is not installed")
            }
        }

        val target = paths.packageDir(manifest.id)
        val backup = File(paths.extensionsRoot, "${manifest.id}.old")
        val previous = store.get(manifest.id)
        backup.deleteRecursively()
        if (target.exists()) {
            if (!target.renameTo(backup)) throw InstallException("Could not replace the installed copy of ${manifest.id}")
        }
        try {
            if (!root.renameTo(target)) {
                // rename() fails across mount points; fall back to a copy.
                copyFolder(root, target)
                root.deleteRecursively()
            }
        } catch (e: Throwable) {
            target.deleteRecursively()
            if (backup.exists()) backup.renameTo(target)
            throw InstallException("Could not install ${manifest.id}: ${e.message}")
        }
        backup.deleteRecursively()
        staging.deleteRecursively()

        val now = System.currentTimeMillis()
        val allowed = manifest.permissions.toSet()
        val granted = (grantedPermissions ?: allowed).filter { it in allowed }.toSet() +
            // Keep previously granted permissions that are still declared.
            (previous?.grantedPermissions?.filter { it in allowed }?.toSet() ?: emptySet())
        val installed = InstalledExtension(
            id = manifest.id,
            version = manifest.version,
            enabled = previous?.enabled ?: true,
            grantedPermissions = granted,
            installedAt = previous?.installedAt ?: now,
            updatedAt = now,
            source = source,
            packageHash = packageHash,
            verified = verified,
        )
        store.put(installed)
        return Result(manifest, installed)
    }

    fun uninstall(id: String, removeData: Boolean = false): Boolean {
        if (id.isBlank() || id.contains('/') || id.contains("..")) return false
        val dir = paths.packageDir(id)
        val removed = if (dir.exists()) dir.deleteRecursively() else false
        store.remove(id)
        if (removeData) paths.dataDir(id).deleteRecursively()
        paths.logFile(id).delete()
        return removed || !dir.exists()
    }

    fun setEnabled(id: String, enabled: Boolean): InstalledExtension? = store.setEnabled(id, enabled)

    fun grant(id: String, permissions: Collection<String>): InstalledExtension? {
        val manifest = runCatching { ManifestParser.parse(paths.packageDir(id)) }.getOrNull() ?: return null
        val allowed = manifest.permissions.toSet()
        return store.grant(id, permissions.filter { it in allowed })
    }

    fun revoke(id: String, permission: String): InstalledExtension? = store.revoke(id, permission)

    fun clearData(id: String) = paths.dataDir(id).deleteRecursively()

    // ------------------------------------------------------------------ zip

    private fun extractZip(input: InputStream, target: File) {
        var total = 0L
        var entries = 0
        val canonicalTarget = target.canonicalFile
        val zip = ZipInputStream(input.buffered())
        zip.use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                entries++
                if (entries > MAX_ENTRIES) throw InstallException("Package has too many files")
                val name = entry.name
                if (name.isBlank() || name.endsWith("/")) {
                    stream.closeEntry()
                    continue
                }
                if (name.startsWith("/") || name.contains("..") || name.contains('\\') || name.contains('\u0000')) {
                    throw InstallException("Unsafe path in package: $name")
                }
                val out = File(target, name)
                val canonicalOut = out.canonicalFile
                if (!canonicalOut.path.startsWith(canonicalTarget.path + File.separator)) {
                    throw InstallException("Package escapes the install folder: $name")
                }
                out.parentFile?.mkdirs()
                out.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_TOTAL_BYTES) throw InstallException("Package is larger than ${MAX_TOTAL_BYTES / 1024 / 1024} MB")
                        output.write(buffer, 0, read)
                    }
                }
                stream.closeEntry()
            }
        }
    }

    // ------------------------------------------------------------- folder io

    private fun copyFolder(source: File, target: File) {
        source.listFiles()?.forEach { child ->
            val out = File(target, child.name)
            if (child.isDirectory) {
                out.mkdirs()
                copyFolder(child, out)
            } else if (child.isFile) {
                out.parentFile?.mkdirs()
                child.copyTo(out, overwrite = true)
            }
        }
    }

    private fun copyDocumentTree(source: DocumentFile, target: File) {
        var total = 0L
        for (child in source.listFiles()) {
            val name = child.name ?: continue
            if (name.contains('/') || name.contains("..")) continue
            val out = File(target, name)
            if (child.isDirectory) {
                out.mkdirs()
                copyDocumentTree(child, out)
            } else if (child.isFile) {
                val stream = context.contentResolver.openInputStream(child.uri)
                    ?: throw InstallException("Could not read $name")
                stream.use { input ->
                    out.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_TOTAL_BYTES) throw InstallException("Folder is larger than ${MAX_TOTAL_BYTES / 1024 / 1024} MB")
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
        }
    }

    /**
     * Verifies the package hash supplied by the registry. Zip entries are hashed
     * as they are extracted, so a mismatch aborts before anything is installed.
     */
    fun verifyHash(expected: String, actual: String): Boolean {
        val a = expected.removePrefix("sha256:").lowercase()
        val b = actual.removePrefix("sha256:").lowercase()
        return a.isNotBlank() && a == b
    }

    private companion object {
        const val MAX_ENTRIES = 2000
        const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
        const val MAX_ENTRY_BYTES = 8L * 1024 * 1024
    }
}

/** Device architecture names used in manifests (Termux naming). */
object TermuxArch {
    val current: String
        get() {
            for (abi in android.os.Build.SUPPORTED_ABIS) {
                when (abi) {
                    "arm64-v8a" -> return "aarch64"
                    "armeabi-v7a", "armeabi" -> return "arm"
                    "x86_64" -> return "x86_64"
                    "x86" -> return "i686"
                }
            }
            return "aarch64"
        }
}

internal fun JSONObject.toStringMap(): Map<String, String> {
    val map = mutableMapOf<String, String>()
    for (key in keys()) map[key] = optString(key)
    return map
}
