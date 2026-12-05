package com.gratux.extensions

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// The manifest model is split across small files in the manifest/ folder (same package):
//  - ExtensionPlatform.kt          ExtensionPlatform, ExtensionType
//  - ContributionModels.kt         *Contribution data classes, MenuLocations, ExtensionContributions
//  - Versions.kt                   semver helpers
//  - ContributionParser.kt         `contributes` parsing (commands, menus, views, file openers)
//  - LanguageContributionParser.kt languages, servers, configuration, snippets, themes
// This file keeps the parsed manifest and the parser entry points.

/**
 * A parsed and validated `gratux.json`.
 *
 * `meta` holds the raw JSON so the extension host can hand the manifest to the
 * SDK without re-serialising a lossy Kotlin model.
 */
data class ExtensionManifest(
    val schemaVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val publisher: String,
    val description: String,
    val main: String,
    val type: ExtensionType,
    val engines: Map<String, String>,
    val permissions: List<String>,
    val activationEvents: List<String>,
    val dependencies: List<String>,
    val contributes: ExtensionContributions,
    val supportedArchitectures: List<String>,
    val root: File,
    val raw: JSONObject,
    /** Non-fatal hints produced while parsing (unknown permissions are fatal). */
    val warnings: List<String> = emptyList(),
) {
    val mainFile: File get() = File(root, main)

    /** Stable activation event matching, e.g. "onCommand:foo.bar". */
    fun activatesOn(event: String): Boolean {
        return activationEvents.any { declared ->
            declared == "*" || declared == event ||
                (declared.endsWith("*") && event.startsWith(declared.dropLast(1)))
        }
    }

    /** True when the extension needs a real JS entry point. */
    val hasCode: Boolean get() = type != ExtensionType.DECLARATIVE && main.isNotBlank()
}

class ManifestException(message: String) : Exception(message)

object ManifestParser {

    private val ID_PATTERN = Regex("^[a-z0-9][a-z0-9-]*(\\.[a-z0-9][a-z0-9-]*)+$")
    private const val MAX_ID_LENGTH = 128

    private val SUPPORTED_ACTIVATION = Regex(
        "^(" +
            "onStartupFinished|onCommand:.+|onLanguage:.+|onView:.+|onTerminal:.+|" +
            "onFileSystem:.+|workspaceContains:.+|onDebug|onUri" +
            ")$",
    )

    fun parse(root: File): ExtensionManifest {
        val file = File(root, "gratux.json")
        if (!file.isFile) throw ManifestException("gratux.json not found in ${root.name}")
        val raw = try {
            JSONObject(file.readText())
        } catch (e: Exception) {
            throw ManifestException("gratux.json is not valid JSON: ${e.message}")
        }
        return parse(raw, root)
    }

    fun parse(raw: JSONObject, root: File): ExtensionManifest {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val schemaVersion = raw.optInt("schemaVersion", 1)
        if (schemaVersion > ExtensionPlatform.MANIFEST_SCHEMA_VERSION) {
            errors += "Manifest schema $schemaVersion is newer than supported (${ExtensionPlatform.MANIFEST_SCHEMA_VERSION})"
        }

        val id = raw.optString("id", "").trim()
        if (id.isBlank()) {
            errors += "id is required"
        } else if (id.length > MAX_ID_LENGTH) {
            errors += "id is longer than $MAX_ID_LENGTH characters"
        } else if (!ID_PATTERN.matches(id)) {
            errors += "id '$id' must look like 'publisher.name' (lowercase letters, digits, '-' and one '.')"
        }

        val name = raw.optString("name", "").trim()
        if (name.isBlank()) errors += "name is required"

        val version = raw.optString("version", "").trim()
        if (version.isBlank()) errors += "version is required"
        else if (!Versions.isValid(version)) errors += "version '$version' is not semver (x.y.z)"

        val publisher = raw.optString("publisher", "").trim().ifBlank {
            id.substringBefore('.').ifBlank { "" }
        }
        if (publisher.isBlank()) errors += "publisher is required"

        val description = raw.optString("description", "")

        val type = when (raw.optString("type", "").lowercase()) {
            "", "typescript", "ts" -> ExtensionType.TYPESCRIPT
            "javascript", "js" -> ExtensionType.JAVASCRIPT
            "declarative", "manifest" -> ExtensionType.DECLARATIVE
            else -> {
                errors += "type must be one of typescript, javascript, declarative"
                ExtensionType.JAVASCRIPT
            }
        }

        var main = raw.optString("main", "").trim()
        if (main.isBlank() && type != ExtensionType.DECLARATIVE) main = "dist/extension.js"
        if (main.contains("..")) errors += "main must stay inside the extension folder"
        if (type != ExtensionType.DECLARATIVE && main.isBlank()) errors += "main is required"

        val engines = mutableMapOf<String, String>()
        raw.optJSONObject("engines")?.let { obj ->
            for (key in obj.keys()) engines[key] = obj.optString(key)
        }
        val range = engines["gratux"]
        when {
            range.isNullOrBlank() -> warnings += "engines.gratux is missing; compatibility is not enforced"
            !Versions.satisfies(ExtensionPlatform.SDK_VERSION, range) ->
                errors += "requires Gratux SDK $range, this build provides ${ExtensionPlatform.SDK_VERSION}"
        }

        val permissions = mutableListOf<String>()
        val permissionArray = raw.optJSONArray("permissions") ?: JSONArray()
        for (i in 0 until permissionArray.length()) {
            val permission = permissionArray.optString(i).trim()
            if (permission.isBlank()) continue
            if (!Permissions.isKnown(permission)) {
                errors += "unknown permission '$permission'"
            } else if (permission !in permissions) {
                permissions += permission
            }
        }

        val activationEvents = mutableListOf<String>()
        val activationArray = raw.optJSONArray("activationEvents") ?: JSONArray()
        for (i in 0 until activationArray.length()) {
            val event = activationArray.optString(i).trim()
            if (event.isNotBlank() && event !in activationEvents) activationEvents += event
        }
        if (type != ExtensionType.DECLARATIVE && activationEvents.isEmpty()) {
            activationEvents += "onStartupFinished"
        }
        for (event in activationEvents) {
            if (event != "*" && !SUPPORTED_ACTIVATION.matches(event)) {
                warnings += "unsupported activation event '$event'"
            }
        }

        val dependencies = mutableListOf<String>()
        val dependencyArray = raw.optJSONArray("dependencies") ?: JSONArray()
        for (i in 0 until dependencyArray.length()) {
            val dep = dependencyArray.optString(i).trim()
            if (dep.isNotBlank()) dependencies += dep
        }

        val arch = mutableListOf<String>()
        raw.optJSONObject("platform")?.optJSONArray("arch")?.let { arr ->
            for (i in 0 until arr.length()) arch += arr.optString(i).lowercase()
        }

        val contributes = ContributionParser.parse(raw.optJSONObject("contributes"), errors, warnings)

        if (errors.isNotEmpty()) throw ManifestException(errors.joinToString("; "))

        return ExtensionManifest(
            schemaVersion = schemaVersion,
            id = id,
            name = name,
            version = version,
            publisher = publisher,
            description = description,
            main = main,
            type = type,
            engines = engines,
            permissions = permissions,
            activationEvents = activationEvents,
            dependencies = dependencies,
            contributes = contributes,
            supportedArchitectures = arch,
            root = root,
            raw = raw,
            warnings = warnings,
        )
    }
}
