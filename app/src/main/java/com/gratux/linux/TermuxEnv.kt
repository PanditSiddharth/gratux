package com.gratux.linux

import android.content.Context
import android.os.Build
import android.system.Os
import java.io.File

/**
 * Describes the Gratux Linux prefix and the environment used to run Termux
 * binaries inside it.
 *
 * Termux packages are built for the prefix /data/data/com.termux/files/usr.
 * "/data/data/com.gratux" has exactly the same length, so Gratux rewrites that
 * path in place inside binaries, scripts and symlinks (see [BootstrapInstaller]
 * and the sid script). Where that is impossible (secondary Android user, work
 * profile, different applicationId) only text files are relocated and the
 * environment below points tools at the real Gratux paths.
 */
class TermuxEnv(context: Context) {
    private val appContext = context.applicationContext

    /** The app's private data folder under its /data/data name. */
    val dataDirAlias: String = "/data/data/${appContext.packageName}"

    val filesDir: File = preferredFilesDir()
    val prefix: File = File(filesDir, "usr")
    val home: File = File(filesDir, "home")
    val tmp: File = File(filesDir, "tmp")
    val workspace: File = File(filesDir, "workspace")
    val stateDir: File = File(prefix, "var/lib/gratux")

    val bash: File get() = File(prefix, "bin/bash")
    val pkg: File get() = File(prefix, "bin/pkg")
    val isInstalled: Boolean get() = bash.isFile && File(prefix, "bin/pkg").isFile

    /** True when Termux paths can be rewritten inside binaries (same length). */
    val canPatchBinaries: Boolean =
        dataDirAlias.length == TERMUX_DATA.length && filesDir.path == "$dataDirAlias/files"

    /** Written after every file of the prefix was patched; holds the new data path. */
    val binPatchMarker: File get() = File(stateDir, ".binpatched")

    /** Holds the path of the termux-exec library, once it was seen to work. */
    val termuxExecMarker: File get() = File(stateDir, ".termux-exec")

    val isBinaryPatched: Boolean get() = canPatchBinaries && binPatchMarker.isFile

    /** Script npm/npx use as their shell; fixes "#!/usr/bin/env node" shebangs first. */
    val npmShell: File get() = File(prefix, "libexec/gratux/npm-shell")

    /**
     * Node preload script (NODE_OPTIONS=--require). Unpatched Termux node has the
     * shell path /data/data/com.termux/files/usr/bin/sh compiled in; the shim also
     * covers Android limits of the os module.
     */
    val nodeShim: File get() = File(prefix, "libexec/gratux/node-shim.js")

    val arch: String
        get() {
            // Use the primary ABI. Emulators report arm64-v8a in the supported
            // list as well, but the first entry is the one the app runs on.
            for (abi in Build.SUPPORTED_ABIS) {
                when (abi) {
                    "arm64-v8a" -> return "aarch64"
                    "armeabi-v7a", "armeabi" -> return "arm"
                    "x86_64" -> return "x86_64"
                    "x86" -> return "i686"
                }
            }
            return "aarch64"
        }

    /**
     * Android reports /data/user/0/<pkg>/files. For the primary user that is the
     * same folder as /data/data/<pkg>/files, which is the form patched binaries use.
     */
    private fun preferredFilesDir(): File {
        val real = appContext.filesDir
        val alias = File("$dataDirAlias/files")
        val same = runCatching {
            val a = Os.stat(alias.path)
            val b = Os.stat(real.path)
            a.st_dev == b.st_dev && a.st_ino == b.st_ino
        }.getOrDefault(false)
        return if (same) alias else real
    }

    fun ensureDirs() {
        for (dir in listOf(prefix, home, tmp, workspace, stateDir)) {
            dir.mkdirs()
            // Keep the directories private but usable by the app process.
            dir.setReadable(true, true)
            dir.setExecutable(true, true)
            dir.setWritable(true, true)
        }
        installShellDefaults()
    }

    /**
     * Files every terminal depends on. Safe to call repeatedly: user-editable files
     * (.bashrc, .bash_profile, colors.properties) are only created when missing,
     * while the npm shell and the node shim are always refreshed.
     */
    private fun installShellDefaults() {
        runCatching {
            val p = prefix.absolutePath
            copyAsset("npm-shell.sh", npmShell, overwrite = true, executable = true, prefix = p)
            copyAsset("node-shim.js", nodeShim, overwrite = true, executable = false, prefix = p)
            copyAsset("bashrc.sh", File(home, ".bashrc"), overwrite = false, prefix = p)
            copyAsset("bash_profile.sh", File(home, ".bash_profile"), overwrite = false, prefix = p)
            copyAsset(
                "colors.properties",
                File(home, ".termux/colors.properties"),
                overwrite = false,
                prefix = p,
            )
        }
        runCatching { migrateBashrc() }
    }

    /**
     * Early versions of the default ~/.bashrc sourced every script in
     * $PREFIX/etc/profile.d. Termux ships first-run ("second stage") scripts there that
     * are written for the Termux app and print errors on the first terminal start.
     * Replace just that loop, leaving any other edits of the user untouched.
     */
    private fun migrateBashrc() {
        val file = File(home, ".bashrc")
        if (!file.isFile) return
        val text = file.readText()
        val oldLoop = "for f in \"\$PREFIX\"/etc/profile.d/*.sh; do\n" +
            "  [ -r \"\$f\" ] && . \"\$f\"\n" +
            "done\n" +
            "unset f\n"
        if (!text.contains(oldLoop)) return
        val gratuxOnly = "[ -r \"\$PREFIX/etc/profile.d/00-gratux.sh\" ] && . \"\$PREFIX/etc/profile.d/00-gratux.sh\"\n"
        file.writeText(text.replace(oldLoop, gratuxOnly))
    }

    private fun copyAsset(
        asset: String,
        dest: File,
        overwrite: Boolean,
        executable: Boolean = false,
        prefix: String,
    ) {
        if (!overwrite && dest.exists()) return
        val text = appContext.assets.open(asset).use { it.readBytes().toString(Charsets.UTF_8) }
            .replace("@PREFIX@", prefix)
        dest.parentFile?.mkdirs()
        if (dest.exists() && dest.readText() == text) {
            if (executable) dest.setExecutable(true, false)
            return
        }
        dest.writeText(text)
        if (executable) dest.setExecutable(true, false)
    }

    /**
     * Environment for every process started in the Gratux prefix.
     */
    fun environment(extra: Map<String, String> = emptyMap()): Map<String, String> {
        val p = prefix.absolutePath
        val h = home.absolutePath
        val cert = "$p/etc/tls/cert.pem"
        // Where "pip install --user", "go install", "cargo install" and composer put commands.
        val userBins = listOf(
            "$h/.local/bin",
            "$h/go/bin",
            "$h/.cargo/bin",
            "$h/.composer/vendor/bin",
            "$h/.config/composer/vendor/bin",
        ).joinToString(":")
        val env = linkedMapOf(
            "PREFIX" to p,
            "TERMUX__PREFIX" to p,
            "HOME" to h,
            "TMPDIR" to tmp.absolutePath,
            "PATH" to "$p/bin:$userBins:/system/bin:/system/xbin",
            "LD_LIBRARY_PATH" to "$p/lib",
            "SHELL" to "$p/bin/bash",
            "TERM" to "xterm-256color",
            "LANG" to "en_US.UTF-8",
            "LC_ALL" to "en_US.UTF-8",
            "COLORTERM" to "truecolor",
            "GRATUX_ARCH" to arch,
            // Compiled-in Termux paths that cannot be relocated without patching.
            "SSL_CERT_FILE" to cert,
            "CURL_CA_BUNDLE" to cert,
            "REQUESTS_CA_BUNDLE" to cert,
            "PIP_CERT" to cert,
            "GIT_SSL_CAINFO" to cert,
            "NODE_EXTRA_CA_CERTS" to cert,
            "GIT_EXEC_PATH" to "$p/libexec/git-core",
            "GIT_TEMPLATE_DIR" to "$p/share/git-core/templates",
            "OPENSSL_CONF" to "$p/etc/tls/openssl.cnf",
            "TERMINFO" to "$p/share/terminfo",
            "TERMINFO_DIRS" to "$p/share/terminfo",
            "PKG_CONFIG_LIBDIR" to "$p/lib/pkgconfig:$p/share/pkgconfig",
            "PKG_CONFIG_PATH" to "$p/lib/pkgconfig:$p/share/pkgconfig",
            "GRATUX_OPEN_FILE" to "${filesDir.absolutePath}/.open_request",
            "GRATUX_PREVIEW_FILE" to "${filesDir.absolutePath}/.preview_request",
            "GRATUX_CHAT_FILE" to "${filesDir.absolutePath}/.chat_request",
            "GRATUX_PERMISSION_FILE" to "${filesDir.absolutePath}/.permission_request",
            "GRATUX_FILE_REQUEST_FILE" to "${filesDir.absolutePath}/.file_request",
            // npm, npx and "npm run" start commands through this shell, which fixes
            // "#!/usr/bin/env node" bins (Android has no /usr/bin/env).
            "npm_config_script_shell" to npmShell.absolutePath,
            "npm_config_update_notifier" to "false",
            // Next.js / SWC: no native Android binary exists, so the wasm build is used.
            "NEXT_TELEMETRY_DISABLED" to "1",
            // Rust based Python packages (maturin) refuse to build without this.
            "ANDROID_API_LEVEL" to Build.VERSION.SDK_INT.toString(),
            "ANDROID__BUILD_VERSION_SDK" to Build.VERSION.SDK_INT.toString(),
            // node-gyp: "Undefined variable android_ndk_path in binding.gyp".
            "GYP_DEFINES" to "android_ndk_path=''",
        )
        // Fix hard-coded Termux shell path, os.networkInterfaces(), os.cpus() in Node.
        if (nodeShim.isFile) {
            env["NODE_OPTIONS"] = "--require ${nodeShim.absolutePath}"
        }
        if (isBinaryPatched) {
            // Library paths inside the binaries are correct now. A global
            // LD_LIBRARY_PATH would break Android's own commands (am, pm, ...).
            env.remove("LD_LIBRARY_PATH")
            env["TERMUX__ROOTFS"] = filesDir.absolutePath
            env["TERMUX__HOME"] = h
            env["TERMUX_APP__DATA_DIR"] = dataDirAlias
            env["TERMUX_APP__LEGACY_DATA_DIR"] = dataDirAlias
            // Many build scripts detect Termux through this variable.
            env["TERMUX_VERSION"] = "0.118.3"
            // termux-exec makes "#!/usr/bin/env x" and "#!/bin/sh" scripts work.
            val exec = runCatching { termuxExecMarker.readText().trim() }.getOrNull()
            if (!exec.isNullOrEmpty() && File(exec).isFile) env["LD_PRELOAD"] = exec
        }
        for (key in INHERITED) {
            System.getenv(key)?.let { env[key] = it }
        }
        env.putAll(extra)
        return env
    }

    companion object {
        const val TERMUX_DATA = "/data/data/com.termux"

        private val INHERITED = listOf(
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_STORAGE",
            "EXTERNAL_STORAGE",
            "ANDROID_ART_ROOT",
            "ANDROID_I18N_ROOT",
            "ANDROID_TZDATA_ROOT",
            "BOOTCLASSPATH",
        )
    }
}
