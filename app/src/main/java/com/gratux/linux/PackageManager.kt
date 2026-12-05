package com.gratux.linux

import java.io.File

data class PackageInfo(val name: String, val version: String)

/**
 * Thin client for the `pkg` script that lives inside the Gratux prefix.
 */
class PackageManager(private val env: TermuxEnv, private val shell: Shell) {

    fun installed(): Set<String> {
        val dir = File(env.stateDir, "installed")
        return dir.listFiles()
            ?.asSequence()
            ?.filter { it.isFile && !it.name.endsWith(".files") }
            ?.map { it.name }
            ?.toSet()
            ?: emptySet()
    }

    suspend fun update(onLine: (String) -> Unit = {}): Int =
        shell.run("sid update", onLine = onLine)

    suspend fun search(query: String, onLine: (String) -> Unit = {}): List<PackageInfo> {
        val found = mutableListOf<PackageInfo>()
        shell.run("sid search ${Shell.quote(query)}", onLine = { line ->
            onLine(line)
            val tab = line.indexOf('\t')
            if (tab > 0) {
                val name = line.substring(0, tab).trim()
                val version = line.substring(tab + 1).trim()
                if (name.isNotEmpty() && version.isNotEmpty()) {
                    found += PackageInfo(name, version)
                }
            }
        })
        return found.distinctBy { it.name }.sortedBy { it.name }
    }

    suspend fun install(name: String, onLine: (String) -> Unit = {}): Int =
        shell.run("sid install ${Shell.quote(name)}", onLine = onLine)

    suspend fun remove(name: String, onLine: (String) -> Unit = {}): Int =
        shell.run("sid uninstall ${Shell.quote(name)}", onLine = onLine)
}
