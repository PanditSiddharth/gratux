package com.gratux.extensions.runtime

import com.gratux.extensions.*
import com.gratux.extensions.ExtensionRuntime.ApiException
import org.json.JSONArray
import org.json.JSONObject

/** Declared + granted permission checks, and the interactive grant prompt. */
internal class RuntimePermissionGate(
    private val state: RuntimeState,
    private val store: ExtensionStore,
    private val ui: ExtensionUiState,
) {
    private val table = RuntimeApiTable.PERMISSIONS

    fun allowed(extensionId: String, permission: String): Boolean {
        val manifest = state.manifests[extensionId] ?: return false
        val entry = store.get(extensionId) ?: return false
        return permission in manifest.permissions && permission in entry.grantedPermissions
    }

    fun check(manifest: ExtensionManifest, entry: InstalledExtension, method: String) {
        val permission = table[method] ?: return
        if (permission !in manifest.permissions) {
            throw ApiException("permission_missing", "This extension does not declare the '$permission' permission")
        }
        if (permission !in entry.grantedPermissions) {
            throw ApiException(
                "permission_denied",
                "Permission '$permission' is not granted. Call permissions.request('$permission') before this synchronous API.",
            )
        }
    }

    suspend fun ensure(extensionId: String, manifest: ExtensionManifest, method: String) {
        val permission = table[method] ?: return
        if (permission !in manifest.permissions) {
            throw ApiException("permission_missing", "This extension does not declare the '$permission' permission")
        }
        val entry = store.get(extensionId)
            ?: throw ApiException("unknown_extension", "Extension is not installed")
        if (permission in entry.grantedPermissions) return
        if (!request(extensionId, manifest, permission)) {
            throw ApiException("permission_denied", "Permission '$permission' was not granted")
        }
    }

    suspend fun request(extensionId: String, manifest: ExtensionManifest, permission: String): Boolean {
        if (permission !in manifest.permissions) {
            throw ApiException("permission_missing", "This extension does not declare the '$permission' permission")
        }
        val entry = store.get(extensionId)
            ?: throw ApiException("unknown_extension", "Extension is not installed")
        if (permission in entry.grantedPermissions) return true

        val spec = Permissions.byId[permission]
        val granted = ui.requestPermission(
            ExtensionPermissionRequest(
                id = state.messageSequence.getAndIncrement(),
                extensionId = extensionId,
                extensionName = manifest.name,
                permission = permission,
                label = spec?.label ?: permission,
                description = spec?.description.orEmpty(),
            ),
        )
        if (!granted) return false
        val updated = store.grant(extensionId, listOf(permission))
            ?: throw ApiException("unknown_extension", "Extension was removed while permission was being requested")
        state.emit(
            "permissions.didChange",
            JSONObject().put("permission", permission).put("granted", true).toString(),
        )
        return permission in updated.grantedPermissions
    }

    fun info(extensionId: String, manifest: ExtensionManifest): JSONObject {
        val entry = store.get(extensionId)
        return JSONObject()
            .put("declared", JSONArray(manifest.permissions))
            .put("granted", JSONArray(entry?.grantedPermissions?.toList() ?: emptyList<String>()))
    }
}
