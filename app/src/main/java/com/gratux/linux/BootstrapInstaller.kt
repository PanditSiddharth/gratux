package com.gratux.linux

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Downloads and installs the Termux Play Store bootstrap archive into the
 * Gratux prefix.
 *
 * The archive contains prebuilt Android binaries (bash, coreutils, dpkg-deb,
 * curl, apt, ...) and is published by the Termux Play Store packages project.
 * Gratux verifies its pinned SHA-256 before extraction.
 */
class BootstrapInstaller(
    private val context: Context,
    private val env: TermuxEnv,
) {
    data class Progress(
        val phase: String,
        val bytesDone: Long = 0,
        val bytesTotal: Long = 0,
        val filesDone: Int = 0,
    )

    private val release = "bootstrap-2026.10.04-r1"
    private val expectedSha256 = when (env.arch) {
        "aarch64" -> "75a71ea34d5a0acef2cf15849b31b11d5c293fc34df5c74f4f905438202dad0d"
        "arm" -> "2e053f50d36b01d00c330b509001fd630661a44a54998db503311033147d4ac6"
        "x86_64" -> "3a2cd78d8546dad406a52b0458299b625ab059174503c70b4cd1c7093ae6069e"
        else -> error("Unsupported Termux Play bootstrap architecture: ${env.arch}")
    }
    private val downloadUrl =
        "https://github.com/termux-play-store/termux-packages/releases/download/$release/bootstrap-${env.arch}.zip"

    private val defaultPrefix = "${TermuxEnv.TERMUX_DATA}/files/usr"

    suspend fun install(onProgress: (Progress) -> Unit = {}): Unit = withContext(Dispatchers.IO) {
        env.ensureDirs()
        // Markers of an earlier install do not describe the files extracted now.
        env.binPatchMarker.delete()
        env.termuxExecMarker.delete()
        val zip = File(context.cacheDir, "bootstrap-${env.arch}.zip")

        if (!zip.isFile || zip.length() < 1_000_000L || !hasExpectedChecksum(zip)) {
            download(zip, onProgress)
        }

        onProgress(Progress("Extracting Termux bootstrap"))
        extract(zip, onProgress)
        onProgress(Progress("Creating symlinks"))
        createSymlinks(zip)
        onProgress(Progress("Relocating Termux prefix"))
        relocateBootstrap()
        onProgress(Progress("Installing pkg"))
        installPkgScript()
        onProgress(Progress("Installing gratux commands"))
        installGratuxCommands()
        installNodeWrappers()
        onProgress(Progress("Finalizing"))
        finalizeInstall()
        onProgress(Progress("Ready"))
    }

    private fun hasExpectedChecksum(file: File): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        }
        return actual.equals(expectedSha256, ignoreCase = true)
    }

    /** Re-installs scripts on upgrade without touching the downloaded userland. */
    fun ensureRuntimeScripts() {
        if (!env.isInstalled) return
        env.ensureDirs()
        // Installs made by older app versions only relocated text files. Redo the
        // relocation once, without reinstalling.
        if (!File(env.stateDir, RELOCATION_MARKER).exists()) {
            runCatching { relocateBootstrap() }
                .onFailure { Log.e(TAG, "Relocation failed", it) }
        }
        installPkgScript()
        installGratuxCommands()
        installNodeWrappers()
        detectTermuxExec()
        // Repair bins cached by an older app version before the user runs them.
        val fixer = File(env.prefix, "libexec/gratux/fix-node-shebangs.sh")
        if (fixer.isFile) runCatching {
            val launch = TermuxCommandBuilder.prepare(
                env.prefix,
                env.filesDir,
                env.bash,
                listOf(fixer.absolutePath),
            )
            val pb = ProcessBuilder(launch.processBuilderArguments())
            pb.environment()["PATH"] = "${env.prefix.absolutePath}/bin:${System.getenv("PATH") ?: "/system/bin"}"
            pb.environment()["LD_LIBRARY_PATH"] = "${env.prefix.absolutePath}/lib"
            pb.environment()["HOME"] = env.home.absolutePath
            pb.directory(env.workspace)
            pb.start().waitFor()
        }
        writeGratuxProfile()
    }

    private fun download(target: File, onProgress: (Progress) -> Unit) {
        val part = File(target.parentFile, target.name + ".part")
        part.delete()
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 30_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "Gratux/0.1 (Android)")
            }
            val code = conn.responseCode
            if (code !in 200..299) error("Download failed: HTTP $code")
            val total = conn.contentLengthLong
            var done = 0L
            var lastReport = 0L
            conn.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 120 || (total > 0 && done >= total)) {
                            lastReport = now
                            onProgress(Progress("Downloading bootstrap", done, total))
                        }
                    }
                }
            }
            if (total > 0 && done != total) error("Incomplete download ($done/$total bytes)")
            if (!hasExpectedChecksum(part)) error("Bootstrap checksum verification failed")
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
        } catch (t: Throwable) {
            part.delete()
            throw IllegalStateException("Could not download the Termux bootstrap: ${t.message}", t)
        } finally {
            conn?.disconnect()
        }
    }

    private fun extract(zip: File, onProgress: (Progress) -> Unit) {
        var count = 0
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.trimStart('/')
                if (name.isEmpty() || name.contains("..")) continue
                if (name == "SYMLINKS.txt") continue
                val out = File(env.prefix, name)
                if (entry.isDirectory) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                FileOutputStream(out).use { zis.copyTo(it, 64 * 1024) }
                if (name.startsWith("bin/") || name.startsWith("libexec/") ||
                    name.startsWith("var/lib/dpkg/info/")
                ) {
                    out.setExecutable(true, false)
                }
                count++
                if (count % 200 == 0) {
                    onProgress(Progress("Extracting Termux bootstrap", filesDone = count))
                }
            }
        }
        if (count < 100) error("Bootstrap archive looks incomplete ($count files)")
    }

    private fun createSymlinks(zip: File) {
        val links = StringBuilder()
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name == "SYMLINKS.txt") {
                    zis.readBytes().toString(Charsets.UTF_8).let { links.append(it) }
                    break
                }
            }
        }
        if (links.isEmpty()) return
        for (line in links.lineSequence()) {
            val sep = line.indexOf('←') // "←"
            if (sep <= 0) continue
            val target = line.substring(0, sep)
            val linkPath = line.substring(sep + 1).removePrefix("./")
            if (linkPath.isEmpty() || linkPath.contains("..")) continue
            val link = File(env.prefix, linkPath)
            link.parentFile?.mkdirs()
            val exists = runCatching { Os.lstat(link.absolutePath) }.isSuccess
            if (exists) link.delete()
            runCatching { Os.symlink(target, link.absolutePath) }
        }
    }

    /**
     * Moves every hard-coded com.termux path of the prefix into the Gratux app.
     * With a same-length data path this includes binaries, which also makes
     * compiled-in paths (Python, git, apt, bash, ...) correct.
     */
    private fun relocateBootstrap() {
        // Patched bash reads etc/profile, which sources profile.d. Termux's first-run
        // script there only works inside the Termux app.
        File(env.prefix, SECOND_STAGE_FALLBACK).delete()
        val complete = if (env.canPatchBinaries) {
            patchPrefix()
        } else {
            relocateTextFiles()
            true
        }
        if (!complete) return // try again on the next start
        runCatching {
            env.stateDir.mkdirs()
            File(env.stateDir, RELOCATION_MARKER).writeText("ok\n")
        }
    }

    /** Same-length replacement in all files and symlinks. True when nothing failed. */
    private fun patchPrefix(): Boolean {
        val from = TermuxEnv.TERMUX_DATA.toByteArray()
        val to = env.dataDirAlias.toByteArray()
        check(from.size == to.size)
        // Our own scripts and the sid database/cache are not Termux files.
        val skip = setOf(File(env.prefix, "libexec/gratux").path, env.stateDir.path)
        var failures = 0

        fun attempt(file: File, action: () -> Unit) {
            runCatching(action).onFailure {
                failures++
                Log.w(TAG, "Could not patch ${file.path}: ${it.message}")
            }
        }

        env.prefix.walkTopDown()
            .onEnter { dir ->
                when {
                    dir.path in skip -> false
                    isSymlink(dir) -> {
                        // Never walk through a link; only fix where it points.
                        attempt(dir) { retargetSymlink(dir) }
                        false
                    }
                    else -> true
                }
            }
            .forEach { file ->
                attempt(file) {
                    val mode = Os.lstat(file.path).st_mode
                    when {
                        OsConstants.S_ISLNK(mode) -> retargetSymlink(file)
                        OsConstants.S_ISREG(mode) -> patchFile(file, from, to, mode)
                    }
                }
            }

        if (failures > 0) return false
        env.stateDir.mkdirs()
        env.binPatchMarker.writeText(env.dataDirAlias)
        return true
    }

    private fun isSymlink(file: File): Boolean =
        runCatching { OsConstants.S_ISLNK(Os.lstat(file.path).st_mode) }.getOrDefault(false)

    private fun retargetSymlink(link: File) {
        val target = Os.readlink(link.path)
        if (!target.startsWith(TermuxEnv.TERMUX_DATA + "/")) return
        link.delete()
        Os.symlink(env.dataDirAlias + target.removePrefix(TermuxEnv.TERMUX_DATA), link.path)
    }

    /** Patches a copy and renames it over the original, so running programs stay intact. */
    private fun patchFile(file: File, from: ByteArray, to: ByteArray, mode: Int) {
        val offsets = findOffsets(file, from)
        if (offsets.isEmpty()) return
        val copy = File(file.parentFile, ".gratux-patch.tmp")
        try {
            val modified = file.lastModified()
            file.copyTo(copy, overwrite = true)
            RandomAccessFile(copy, "rw").use { out ->
                for (at in offsets) {
                    out.seek(at)
                    out.write(to)
                }
            }
            Os.chmod(copy.path, mode and PERMISSION_BITS)
            // Keeps compiled caches (.pyc, ...) valid.
            copy.setLastModified(modified)
            Os.rename(copy.path, file.path)
        } finally {
            copy.delete()
        }
    }

    /** Positions of [needle] in the file, read in chunks to keep memory use low. */
    private fun findOffsets(file: File, needle: ByteArray): List<Long> {
        val offsets = mutableListOf<Long>()
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024 + needle.size)
            var kept = 0
            var base = 0L
            while (true) {
                val n = input.read(buf, kept, buf.size - kept)
                if (n < 0) break
                val len = kept + n
                var i = 0
                while (i <= len - needle.size) {
                    if (matchesAt(buf, i, needle)) {
                        offsets += base + i
                        i += needle.size
                    } else {
                        i++
                    }
                }
                // Carry the unchecked tail over: a match may span two chunks.
                kept = len - i
                System.arraycopy(buf, i, buf, 0, kept)
                base += i
            }
        }
        return offsets
    }

    private fun matchesAt(data: ByteArray, at: Int, needle: ByteArray): Boolean {
        for (j in needle.indices) {
            if (data[at + j] != needle[j]) return false
        }
        return true
    }

    /**
     * Fallback when binaries cannot be patched. Termux scripts hard-code several
     * locations of the com.termux app, not only the prefix. They must all point into
     * the Gratux app, otherwise startup scripts try to mkdir/cp inside
     * /data/data/com.termux (permission denied). Order matters: most specific first.
     */
    private fun relocationRules(): List<Pair<ByteArray, ByteArray>> {
        val dataDir = context.applicationInfo.dataDir
        return listOf(
            defaultPrefix to env.prefix.absolutePath,
            "${TermuxEnv.TERMUX_DATA}/files/home" to env.home.absolutePath,
            "${TermuxEnv.TERMUX_DATA}/files" to env.filesDir.absolutePath,
            TermuxEnv.TERMUX_DATA to dataDir,
        ).map { it.first.toByteArray() to it.second.toByteArray() }
    }

    private fun relocateTextFiles() {
        val rules = relocationRules()
        val roots = listOf("etc", "bin", "libexec", "share", "var/lib/dpkg/info", "lib/pkgconfig")
        for (root in roots) {
            val dir = File(env.prefix, root)
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".so") }.forEach { file ->
                if (file.length() > 512 * 1024) return@forEach
                if (looksBinary(file)) return@forEach
                var data = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
                var changed = false
                for ((from, to) in rules) {
                    if (indexOf(data, from) >= 0) {
                        data = replaceBytes(data, from, to)
                        changed = true
                    }
                }
                if (changed) runCatching { file.writeBytes(data) }
            }
        }
    }

    /**
     * Enables termux-exec only after checking that it works here: a broken
     * LD_PRELOAD library would stop every program from starting.
     */
    private fun detectTermuxExec() {
        var working: String? = null
        if (env.isBinaryPatched) {
            for (name in listOf("libtermux-exec-ld-preload.so", "libtermux-exec.so")) {
                val library = File(env.prefix, "lib/$name")
                if (!library.isFile) continue
                val works = runCatching {
                    // Android has no /usr/bin/env: this only succeeds through termux-exec.
                    val launch = TermuxCommandBuilder.prepare(
                        env.prefix,
                        env.filesDir,
                        env.bash,
                        listOf("-c", "/usr/bin/env true"),
                    )
                    val builder = ProcessBuilder(launch.processBuilderArguments())
                    builder.environment().clear()
                    builder.environment().putAll(
                        env.environment(mapOf("LD_PRELOAD" to library.absolutePath)),
                    )
                    builder.redirectErrorStream(true)
                    val process = builder.start()
                    val finished = process.waitFor(10, TimeUnit.SECONDS)
                    if (!finished) process.destroyForcibly()
                    finished && process.exitValue() == 0
                }.getOrDefault(false)
                if (works) {
                    working = library.absolutePath
                    break
                }
            }
        }
        runCatching {
            val found = working
            if (found != null) env.termuxExecMarker.writeText(found) else env.termuxExecMarker.delete()
        }
    }

    private fun installPkgScript() {
        val body = context.assets.open("sid.sh").use { it.readBytes().toString(Charsets.UTF_8) }
        val script = "#!${env.prefix.absolutePath}/bin/bash\n" +
            body.substringAfter('\n')
        val libexec = File(env.prefix, "libexec/gratux").apply { mkdirs() }
        File(libexec, "sid").apply {
            writeText(script)
            setExecutable(true, false)
        }
        // Primary command: sid
        File(env.prefix, "bin/sid").apply {
            writeText(script)
            setExecutable(true, false)
        }
        // Backwards-compatible alias
        File(env.prefix, "bin/pkg").apply {
            writeText("#!/system/bin/sh\nexec \"${env.prefix.absolutePath}/bin/sid\" \"\$@\"\n")
            setExecutable(true, false)
        }
        installAptCompat()
    }

    /**
     * The real apt cannot install Termux packages here (they are built for another app
     * directory and must be relocated, which only sid does). Many packages and install
     * scripts still call apt, apt-get, apt-cache, apt-mark, dpkg or sudo, and crashed
     * because those commands failed. They are replaced with wrappers that speak the
     * apt/dpkg command line and use sid behind the scenes.
     */
    private fun installAptCompat() {
        val prefix = env.prefix.absolutePath
        val libexec = File(env.prefix, "libexec/gratux").apply { mkdirs() }

        val body = context.assets.open("apt-compat.sh").use { it.readBytes().toString(Charsets.UTF_8) }
        File(libexec, "apt-compat").apply {
            writeText("#!$prefix/bin/bash\n" + body.substringAfter('\n'))
            setExecutable(true, false)
        }

        for (name in listOf("apt", "apt-get", "apt-cache", "apt-mark", "aptitude", "sudo")) {
            writeExecutable(
                name,
                "#!/system/bin/sh\nexec \"$prefix/libexec/gratux/apt-compat\" $name \"\$@\"\n",
            )
        }

        // dpkg: keep the real binary. Queries (-l, -s, -L, --compare-versions, ...) still use it,
        // only installing and removing goes through sid.
        val dpkg = File(env.prefix, "bin/dpkg")
        val real = File(libexec, "dpkg.real")
        if (dpkg.isFile && !isDpkgWrapper(dpkg)) {
            runCatching {
                dpkg.copyTo(real, overwrite = true)
                real.setExecutable(true, false)
                dpkg.delete()
            }.onFailure { Log.w(TAG, "Could not keep the real dpkg: ${it.message}") }
        }
        if (real.isFile || !dpkg.isFile) {
            writeExecutable(
                "dpkg",
                "#!/system/bin/sh\n# GRATUX_DPKG_WRAPPER\nexec \"$prefix/libexec/gratux/apt-compat\" dpkg \"\$@\"\n",
            )
        }
    }

    private fun isDpkgWrapper(file: File): Boolean = runCatching {
        FileInputStream(file).use { input ->
            val head = ByteArray(256)
            val n = input.read(head)
            n > 0 && String(head, 0, n, Charsets.ISO_8859_1).contains("GRATUX_DPKG_WRAPPER")
        }
    }.getOrDefault(false)

    /** Reads an asset script and rewrites its shebang and hard-coded Termux paths. */
    private fun assetScript(asset: String): String {
        val body = context.assets.open(asset).use { it.readBytes().toString(Charsets.UTF_8) }
        return "#!${env.prefix.absolutePath}/bin/sh\n" +
            body.substringAfter('\n').replace(defaultPrefix, env.prefix.absolutePath)
    }

    private fun writeExecutable(name: String, content: String) {
        File(env.prefix, "bin/$name").apply {
            parentFile?.mkdirs()
            delete()
            writeText(content)
            setExecutable(true, false)
        }
    }

    private fun installGratuxCommands() {
        // One script, three names: `code` (VS Code style), `gratux` and `open`.
        val opener = assetScript("gratux.sh")
        writeExecutable("gratux", opener)
        writeExecutable("code", opener)
        writeExecutable("open", opener)
        // Environment checker / repair tool for all languages and npm projects.
        writeExecutable("gratux-doctor", assetScript("doctor.sh"))
    }

    /**
     * npm links local packages (including the `npx` cache) with a
     * `#!/usr/bin/env node` shebang. Android has no `/usr/bin/env`, so commands
     * such as `npx create-next-app@latest` fail with "not found" even though the
     * package was downloaded. npm/npx are wrapped so every invocation rewrites
     * newly created bin shebangs to the real Gratux interpreter.
     */
    private fun installNodeWrappers() {
        if (!File(env.prefix, "bin/node").isFile) return
        val prefix = env.prefix.absolutePath
        val node = "$prefix/bin/node"
        val libexec = File(env.prefix, "libexec/gratux").apply { mkdirs() }

        val fixer = File(libexec, "fix-node-shebangs.sh")
        fixer.writeText(
            """
            #!/system/bin/sh
            # GRATUX_SHEBANG_FIXER
            fix() {
              # A glob can expand to several bin directories; process all of them.
              for d in "${'$'}@"; do
                [ -d "${'$'}d" ] || continue
                for f in "${'$'}d"/*; do
                  [ -L "${'$'}f" ] || continue
                  t=${'$'}(readlink -f "${'$'}f" 2>/dev/null) || continue
                  [ -f "${'$'}t" ] || continue
                  first=${'$'}(head -n 1 "${'$'}t" 2>/dev/null)
                  case "${'$'}first" in
                    '#!/usr/bin/env '*)
                      cmd=${'$'}(printf '%s\n' "${'$'}first" | awk '{print ${'$'}2}')
                      if [ -n "${'$'}cmd" ] && [ -x "$prefix/bin/${'$'}cmd" ]; then
                        sed -i "1s|.*|#!$prefix/bin/${'$'}cmd|" "${'$'}t"
                        chmod 755 "${'$'}t"
                      fi
                      ;;
                  esac
                done
              done
            }
            fix "${'$'}HOME/.npm/_npx/"*/node_modules/.bin
            fix "$prefix/lib/node_modules/"*/node_modules/.bin
            fix "${'$'}PWD/node_modules/.bin"
            for d in "${'$'}PWD"/*/node_modules/.bin; do fix "${'$'}d"; done
            exit 0
            """.trimIndent() + "\n",
        )
        fixer.setExecutable(true, false)

        fun wrap(name: String, cli: String) {
            // Run npm's own CLI in place: npx-cli.js requires ./npm-cli.js
            // relatively, so copying it elsewhere breaks module resolution.
            val target = File(env.prefix, "lib/node_modules/npm/bin/$cli")
            if (!target.isFile) return
            val wrapper = File(env.prefix, "bin/$name")
            wrapper.delete()
            wrapper.writeText(
                """
                #!/system/bin/sh
                # GRATUX_NODE_WRAPPER
                # Fix cached bins BEFORE npx runs them (an old cache may still
                # contain the broken /usr/bin/env shebang).
                "$prefix/bin/bash" "$fixer" >/dev/null 2>&1
                "$node" "$target" "${'$'}@"
                code=${'$'}?
                "$prefix/bin/bash" "$fixer" >/dev/null 2>&1
                exit ${'$'}code
                """.trimIndent() + "\n",
            )
            wrapper.setExecutable(true, false)
        }
        wrap("npm", "npm-cli.js")
        wrap("npx", "npx-cli.js")
        patchNpmBinLinks()
    }

    /**
     * npm links bins with a `#!/usr/bin/env node` shebang and only fixes their
     * permissions/line endings. Patch that step to rewrite the shebang to the
     * Gratux interpreter at link time, so an npx package can run on the very
     * first invocation (a post-run fixer would be too late).
     */
    private fun patchNpmBinLinks() {
        val file = File(env.prefix, "lib/node_modules/npm/node_modules/bin-links/lib/fix-bin.js")
        if (!file.isFile) return
        val text = runCatching { file.readText() }.getOrNull() ?: return
        if (text.contains("GRATUX_SHEBANG_PATCH")) return

        val helper = """
            // GRATUX_SHEBANG_PATCH - Android has no /usr/bin/env
            const GRATUX_BIN = '${env.prefix.absolutePath}/bin'
            const rewriteGratuxShebang = file => readFile(file, 'utf8').then(content => {
              const m = /^#!\/usr\/bin\/env\s+(\S+)/.exec(content)
              if (!m) return null
              const target = GRATUX_BIN + '/' + m[1]
              return stat(target).then(
                () => writeFileAtomic(file, content.replace(/^#!\/usr\/bin\/env\s+\S+/, '#!' + target)),
                () => null,
              )
            }).catch(() => null)

        """.trimIndent()
        val start = "const fixBin = (file, mode = execMode) => stat(file)"
        val end = "  .then(isWHB => isWHB ? dos2Unix(file) : null)\n\nmodule.exports = fixBin"
        if (!text.contains(start) || !text.contains(end)) return
        val patched = text
            .replace(start, helper + start)
            .replace(end, "  .then(isWHB => isWHB ? dos2Unix(file) : null)\n  .then(() => rewriteGratuxShebang(file))\n\nmodule.exports = fixBin")
        runCatching { file.writeText(patched) }
    }

    private fun writeGratuxProfile() {
        File(env.prefix, "etc/profile.d").mkdirs()
        File(env.prefix, "etc/profile.d/00-gratux.sh").writeText(
            """
            # Gratux environment
            export TERMUX__PREFIX="${'$'}{PREFIX:-${env.prefix.absolutePath}}"
            export GRATUX_ARCH="${env.arch}"
            # Java build tools (Gradle, Maven) look for JAVA_HOME.
            if [ -z "${'$'}JAVA_HOME" ]; then
              for d in "${'$'}PREFIX"/lib/jvm/java-*-openjdk; do
                if [ -x "${'$'}d/bin/java" ]; then export JAVA_HOME="${'$'}d"; fi
              done
              unset d
            fi
            """.trimIndent() + "\n",
        )
    }

    private fun finalizeInstall() {
        writeGratuxProfile()
        detectTermuxExec()
        File(env.stateDir, ".bootstrap").writeText("$release\n${env.arch}\n")
        // Remove the downloaded archive, it can always be fetched again.
        File(context.cacheDir, "bootstrap-${env.arch}.zip").delete()
    }

    private fun looksBinary(file: File): Boolean {
        val head = runCatching {
            FileInputStream(file).use { input ->
                val buf = ByteArray(512)
                val n = input.read(buf)
                if (n <= 0) return true
                buf.copyOf(n)
            }
        }.getOrNull() ?: return true
        if (head.size >= 2 && head[0] == '#'.code.toByte() && head[1] == '!'.code.toByte()) {
            return false
        }
        return head.any { it == 0.toByte() }
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int =
        indexOfRange(haystack, needle, 0)

    private fun replaceBytes(data: ByteArray, from: ByteArray, to: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 256)
        var i = 0
        while (i < data.size) {
            val at = indexOfRange(data, from, i)
            if (at < 0) {
                out.write(data, i, data.size - i)
                break
            }
            out.write(data, i, at - i)
            out.write(to)
            i = at + from.size
        }
        return out.toByteArray()
    }

    private fun indexOfRange(data: ByteArray, needle: ByteArray, start: Int): Int {
        if (needle.isEmpty() || data.size - start < needle.size) return -1
        for (i in start..data.size - needle.size) {
            if (matchesAt(data, i, needle)) return i
        }
        return -1
    }

    private companion object {
        const val TAG = "GratuxBootstrap"
        const val RELOCATION_MARKER = ".relocated-v3"
        const val SECOND_STAGE_FALLBACK = "etc/profile.d/01-termux-bootstrap-second-stage-fallback.sh"

        /** rwx bits plus setuid/setgid/sticky (octal 07777). */
        const val PERMISSION_BITS = 0xFFF
    }
}
