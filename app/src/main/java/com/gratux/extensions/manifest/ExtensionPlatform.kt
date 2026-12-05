package com.gratux.extensions

/** Version of the extension platform / SDK contract understood by this app build. */
object ExtensionPlatform {
    /** Version of the SDK API surface (semver). Extensions declare `engines.gratux`. */
    const val SDK_VERSION = "1.0.0"

    /** Manifest schema version understood by this build. */
    const val MANIFEST_SCHEMA_VERSION = 1

    /** Android platform id reported to extensions. */
    const val PLATFORM = "android"
}

enum class ExtensionType { TYPESCRIPT, JAVASCRIPT, DECLARATIVE }
