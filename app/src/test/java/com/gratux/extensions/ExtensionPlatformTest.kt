package com.gratux.extensions

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/**
 * JVM tests for the parts of the extension platform that do not need Android:
 * manifest validation, semver matching, the permission table, and the bundled
 * registry + packages (hash, zip layout, manifest contents).
 */
class ExtensionPlatformTest {

    // ------------------------------------------------------------- manifest

    private fun manifestJson(
        id: String = "acme.demo",
        version: String = "1.0.0",
        engine: String? = "^1.0.0",
        permissions: List<String> = listOf("editor.read", "commands.register"),
    ): JSONObject = JSONObject()
        .put("schemaVersion", 1)
        .put("id", id)
        .put("name", "Demo")
        .put("version", version)
        .put("publisher", "acme")
        .put("type", "typescript")
        .put("main", "dist/extension.js")
        .put("permissions", JSONArray(permissions))
        .apply {
            if (engine != null) put("engines", JSONObject().put("gratux", engine))
            put(
                "contributes",
                JSONObject().put(
                    "commands",
                    JSONArray().put(JSONObject().put("id", "demo.run").put("title", "Run demo")),
                ),
            )
        }

    @Test
    fun `parses a valid manifest`() {
        val manifest = ManifestParser.parse(manifestJson(), File("/tmp/demo"))
        assertEquals("acme.demo", manifest.id)
        assertEquals("1.0.0", manifest.version)
        assertEquals("acme", manifest.publisher)
        assertEquals("dist/extension.js", manifest.main)
        assertEquals(ExtensionType.TYPESCRIPT, manifest.type)
        assertEquals(listOf("editor.read", "commands.register"), manifest.permissions)
        assertEquals(1, manifest.contributes.commands.size)
        assertEquals("demo.run", manifest.contributes.commands.first().id)
        assertNotNull(manifest.raw)
    }

    @Test
    fun `parses file opener contributions and normalizes extensions`() {
        val raw = manifestJson()
        raw.getJSONObject("contributes").put(
            "fileOpeners",
            JSONArray().put(
                JSONObject()
                    .put("title", "Video Player")
                    .put("extensions", JSONArray().put(".MP4").put("m4v"))
                    .put("command", "demo.run")
                    .put("priority", 10),
            ),
        )

        val opener = ManifestParser.parse(raw, File("/tmp/demo")).contributes.fileOpeners.single()
        assertEquals("Video Player", opener.title)
        assertEquals(setOf("mp4", "m4v"), opener.extensions)
        assertEquals("demo.run", opener.command)
        assertEquals(10, opener.priority)
    }

    @Test
    fun `rejects file opener that references an undeclared command`() {
        val raw = manifestJson()
        raw.getJSONObject("contributes").put(
            "fileOpeners",
            JSONArray().put(
                JSONObject().put("extensions", JSONArray().put("mp4")).put("command", "demo.missing"),
            ),
        )

        try {
            ManifestParser.parse(raw, File("/tmp/demo"))
            fail("Expected ManifestException")
        } catch (e: ManifestException) {
            assertTrue(e.message!!.contains("undeclared command 'demo.missing'"))
        }
    }

    @Test
    fun `rejects an id without a publisher`() {
        try {
            ManifestParser.parse(manifestJson(id = "nodots"), File("/tmp/demo"))
            fail("Expected ManifestException")
        } catch (e: ManifestException) {
            assertTrue(e.message!!.contains("publisher.name"))
        }
    }

    @Test
    fun `rejects an unknown permission`() {
        try {
            ManifestParser.parse(manifestJson(permissions = listOf("editor.read", "root.everything")), File("/tmp/demo"))
            fail("Expected ManifestException")
        } catch (e: ManifestException) {
            assertTrue(e.message!!.contains("root.everything"))
        }
    }

    @Test
    fun `rejects an incompatible sdk range`() {
        try {
            ManifestParser.parse(manifestJson(engine = "^2.0.0"), File("/tmp/demo"))
            fail("Expected ManifestException")
        } catch (e: ManifestException) {
            assertTrue(e.message!!.contains("SDK"))
        }
    }

    @Test
    fun `missing engine is only a warning`() {
        val manifest = ManifestParser.parse(manifestJson(engine = null), File("/tmp/demo"))
        assertTrue(manifest.warnings.any { it.contains("engines.gratux") })
    }

    // --------------------------------------------------------------- semver

    @Test
    fun `version ranges`() {
        assertTrue(Versions.satisfies("1.0.0", "^1.0.0"))
        assertTrue(Versions.satisfies("1.4.2", "^1.0.0"))
        assertTrue(Versions.satisfies("1.9.0", ">=1.0.0"))
        assertTrue(Versions.satisfies("2.0.0", "*"))
        assertTrue(!Versions.satisfies("2.0.0", "^1.0.0"))
        assertTrue(!Versions.satisfies("0.9.9", ">=1.0.0"))
    }

    @Test
    fun `version compare is numeric`() {
        assertTrue(Versions.compare("1.10.0", "1.9.0") > 0)
        assertTrue(Versions.compare("1.0.1", "1.0.0") > 0)
        assertEquals(0, Versions.compare("2.0.0", "2.0.0"))
    }

    @Test
    fun `remote registry uses cached catalogue for server errors`() = runBlocking {
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "gratux-registry-${System.nanoTime()}")
        cacheDir.mkdirs()
        File(cacheDir, "marketplace-registry.json").writeText(
            """{"schemaVersion":1,"extensions":[{"id":"cached.example","name":"Cached extension"}]}""",
        )

        val server = ServerSocket(0)
        var requestSeen = false
        val serverThread = thread(isDaemon = true) {
            server.accept().use { socket ->
                socket.soTimeout = 5_000
                val request = socket.getInputStream().bufferedReader()
                requestSeen = request.readLine()?.startsWith("GET /api/v1/registry ") == true
                while (request.readLine()?.isNotEmpty() == true) Unit
                socket.getOutputStream().write(
                    "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII),
                )
            }
            server.close()
        }

        try {
            val provider = RemoteRegistryProvider(cacheDir, "http://127.0.0.1:${server.localPort}")
            assertEquals(listOf("cached.example"), provider.list().map { it.id })
            serverThread.join(5_000)
            assertTrue(requestSeen)
            assertTrue(!serverThread.isAlive)
        } finally {
            server.close()
            cacheDir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------- permissions

    @Test
    fun `permission table`() {
        assertTrue(Permissions.isKnown("terminal.execute"))
        assertTrue(Permissions.dangerOf("terminal.execute"))
        assertTrue(Permissions.dangerOf("filesystem.write"))
        assertTrue(Permissions.dangerOf("filesystem.read"))
        assertTrue(!Permissions.dangerOf("editor.read"))
        assertEquals(
            setOf("editor.read", "commands.register"),
            Permissions.initialGrants(listOf("editor.read", "filesystem.read", "commands.register")),
        )
        assertTrue(Permissions.label("network.request").isNotBlank())
    }

    @Test
    fun `webview message is not delivered to a different active view`() {
        val ui = ExtensionUiState()
        ui.viewMessageSink = { viewId, _ -> viewId == "active-view" }

        assertTrue(ui.postToView("active-view", "message"))
        assertFalse(ui.postToView("inactive-view", "message"))
    }

    // ------------------------------------------------- bundled sample assets

    private val assets = File("src/main/assets/extensions")

    @Test
    fun `bundled registry is consistent with the packages`() {
        val registry = LocalAssetRegistryProvider.parse(File(assets, "registry.json").readText())
        assertEquals("five sample extensions are bundled", 5, registry.size)

        for (entry in registry) {
            val release = entry.latest!!
            val path = File(assets, release.location.removePrefix("asset:extensions/"))
            assertTrue("${entry.id} package is missing: $path", path.isFile)

            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(path.readBytes())
            val actual = "sha256:" + digest.digest().joinToString("") { "%02x".format(it) }
            assertEquals("hash of ${entry.id}", release.hash, actual)

            ZipFile(path).use { zip ->
                val manifestEntry = zip.getEntry("gratux.json")
                assertNotNull("${entry.id} has no gratux.json", manifestEntry)
                val manifest = ManifestParser.parse(
                    JSONObject(zip.getInputStream(manifestEntry).use { it.readBytes().toString(Charsets.UTF_8) }),
                    path.parentFile!!,
                )
                assertEquals(entry.id, manifest.id)
                assertEquals(entry.version, manifest.version)
                assertEquals(manifest.permissions.toSet(), entry.permissions.toSet())
                assertNotNull("${entry.id} has no bundled entry point", zip.getEntry(manifest.main))
                assertTrue(manifest.engines["gratux"]!!.isNotBlank())
            }
        }
    }

    @Test
    fun `bundled language extensions are declarative packages with verified hashes`() {
        val languageAssets = File("src/main/assets/language-extensions")
        val registry = LocalAssetRegistryProvider.parse(File(languageAssets, "registry.json").readText())
        assertEquals(11, registry.size)

        for (entry in registry) {
            val release = entry.latest!!
            val path = File(languageAssets, release.location.removePrefix("asset:language-extensions/"))
            assertTrue("${entry.id} package is missing: $path", path.isFile)
            assertTrue(entry.verified)

            val actualHash = MessageDigest.getInstance("SHA-256")
                .digest(path.readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals("sha256:$actualHash", release.hash)

            ZipFile(path).use { zip ->
                val manifestEntry = zip.getEntry("gratux.json")
                assertNotNull("${entry.id} has no gratux.json", manifestEntry)
                val manifest = ManifestParser.parse(
                    JSONObject(zip.getInputStream(manifestEntry).use { it.readBytes().toString(Charsets.UTF_8) }),
                    path.parentFile!!,
                )
                assertEquals(entry.id, manifest.id)
                if (manifest.type == ExtensionType.DECLARATIVE) {
                    assertTrue(manifest.main.isBlank())
                } else {
                    // A code-based language extension owns the server lifecycle and
                    // registers editor providers through the SDK.
                    assertTrue(manifest.main.isNotBlank())
                    assertNotNull(
                        "${entry.id} has no bundled entry point",
                        zip.getEntry(manifest.main),
                    )
                }
                assertEquals(1, manifest.contributes.languageServers.size)
                assertTrue(Permissions.LSP_REGISTER in manifest.permissions)
            }
        }
    }

    // ----------------------------------------------------- language providers

    @Test
    fun `provider selectors match language, pattern, array and null`() {
        assertTrue(ProviderSelectors.matches(null, "js", "file:///a.js"))
        assertTrue(ProviderSelectors.matches("js", "js", "file:///a.js"))
        assertFalse(ProviderSelectors.matches("ts", "js", "file:///a.js"))
        assertTrue(ProviderSelectors.matches(JSONObject().put("language", "js"), "js", "file:///a.js"))
        assertFalse(ProviderSelectors.matches(JSONObject().put("language", "ts"), "js", "file:///a.js"))
        assertTrue(ProviderSelectors.matches(JSONObject().put("pattern", "**/*.js"), "js", "file:///a.js"))
        assertFalse(ProviderSelectors.matches(JSONObject().put("pattern", "**/*.ts"), "js", "file:///a.js"))
        assertTrue(ProviderSelectors.matches(JSONArray().put("ts").put("js"), "js", "file:///a.js"))
        assertFalse(ProviderSelectors.matches(JSONArray().put("ts").put("css"), "js", "file:///a.js"))
    }

    @Test
    fun `lsp methods require the lsp register permission`() {
        listOf("lsp.install", "lsp.complete", "lsp.hover", "lsp.definition", "lsp.diagnostics").forEach {
            assertEquals(Permissions.LSP_REGISTER, ExtensionRuntime.PERMISSIONS[it])
        }
    }
}
