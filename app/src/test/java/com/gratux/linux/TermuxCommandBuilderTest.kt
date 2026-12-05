package com.gratux.linux

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxCommandBuilderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun privateElfIsStartedThroughAndroidLinker() {
        val files = temporaryFolder.newFolder("files")
        val prefix = File(files, "usr").apply { mkdirs() }
        val binary = File(prefix, "bin/bash").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        }

        val launch = TermuxCommandBuilder.prepare(
            prefix,
            files,
            binary,
            listOf("-l", "-c", "echo ready"),
            is64Bit = true,
        )

        assertEquals("/system/bin/linker64", launch.executablePath)
        assertEquals(
            listOf("bash", binary.canonicalPath, "-l", "-c", "echo ready"),
            launch.arguments,
        )
        assertEquals(
            listOf("/system/bin/linker64", binary.canonicalPath, "-l", "-c", "echo ready"),
            launch.processBuilderArguments(),
        )
    }

    @Test
    fun envShebangRunsTheNamedProgramInsteadOfEnv() {
        // `#!/usr/bin/env node` must become `node <script>`: Android cannot exec a
        // script whose shebang points at env, and env would then exec the script again.
        val files = temporaryFolder.newFolder("files")
        val prefix = File(files, "usr").apply { mkdirs() }
        val node = File(prefix, "bin/node").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        }
        val script = File(prefix, "bin/language-server").apply {
            parentFile?.mkdirs()
            writeText("#!/usr/bin/env node\n")
        }

        val launch = TermuxCommandBuilder.prepare(
            prefix,
            files,
            script,
            listOf("--stdio"),
            is64Bit = false,
        )

        assertEquals("/system/bin/linker", launch.executablePath)
        assertEquals(
            listOf("language-server", node.canonicalPath, script.absolutePath, "--stdio"),
            launch.arguments,
        )
    }

    @Test
    fun scriptWithoutShebangUsesPrefixShell() {
        val files = temporaryFolder.newFolder("files")
        val prefix = File(files, "usr").apply { mkdirs() }
        val shell = File(prefix, "bin/sh").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        }
        val script = File(prefix, "libexec/task").apply {
            parentFile?.mkdirs()
            writeText("echo ready\n")
        }

        val launch = TermuxCommandBuilder.prepare(
            prefix,
            files,
            script,
            emptyList(),
            is64Bit = true,
        )

        assertEquals("/system/bin/linker64", launch.executablePath)
        assertEquals(listOf("task", shell.canonicalPath, script.absolutePath), launch.arguments)
    }
}
