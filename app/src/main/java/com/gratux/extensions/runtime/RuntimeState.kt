package com.gratux.extensions.runtime

import com.gratux.extensions.ExtensionHost
import com.gratux.extensions.ExtensionManifest
import com.gratux.extensions.ExtensionRuntime
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal fun okResult(): JSONObject = JSONObject().put("ok", true)

internal fun unknownApi(method: String): Nothing =
    throw ExtensionRuntime.ApiException("unknown_method", "Unknown API '$method'")

/** Mutable state shared by every runtime component. */
internal class RuntimeState {
    @Volatile var host: ExtensionHost? = null
    @Volatile var hostReady: Boolean = false
    @Volatile var contributionsReady: Boolean = false
    @Volatile var selectionJson: String = "[]"
    @Volatile var documentVersion: Int = 0

    /** extension id -> token (one per loaded module). */
    val tokens = ConcurrentHashMap<String, String>()
    /** token -> extension id. The only source of identity for API calls. */
    val identities = ConcurrentHashMap<String, String>()
    /** registered command id -> owning extension id. */
    val commandOwners = ConcurrentHashMap<String, String>()
    val manifests = ConcurrentHashMap<String, ExtensionManifest>()
    val disabled = mutableSetOf<String>()

    val requestSequence = AtomicLong(1)
    val messageSequence = AtomicLong(1)

    fun emit(event: String, payload: String) {
        host?.emit(event, payload)
    }
}
