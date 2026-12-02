package com.gratux.extensions

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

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

    // ---------------------------------------------------------- permissions

    @Test
    fun `permission table`() {
        assertTrue(Permissions.isKnown("terminal.execute"))
        assertTrue(Permissions.dangerOf("terminal.execute"))
        assertTrue(Permissions.dangerOf("filesystem.write"))
        assertTrue(!Permissions.dangerOf("editor.read"))
        assertTrue(Permissions.label("network.request").isNotBlank())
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
}
