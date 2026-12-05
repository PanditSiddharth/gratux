package com.gratux.extensions.runtime

import android.content.Context
import com.gratux.extensions.ExtensionStorage
import com.gratux.extensions.ExtensionRuntime.ApiException
import com.gratux.extensions.Secrets
import com.gratux.linux.Workspace
import org.json.JSONArray
import org.json.JSONObject

/** `storage.*` and `config.*` APIs. */
internal class RuntimeStorageApi(
    private val context: Context,
    private val storage: ExtensionStorage,
    private val workspace: Workspace,
    private val state: RuntimeState,
) {

    fun sync(extensionId: String, method: String, p: JSONObject): Any? = when (method) {
        "config.get" -> configGet(extensionId, p)
        "storage.get" -> {
            val raw = storage.get(extensionId, p.optString("key"))
            JSONObject().put("found", raw != null).put("value", raw?.let { RuntimeJson.parse(it) } ?: JSONObject.NULL)
        }
        "storage.keys" -> JSONArray(storage.keys(extensionId))
        else -> throw ApiException("unknown_method", "Unknown synchronous API '$method'")
    }

    fun handle(extensionId: String, method: String, p: JSONObject): Any? = when (method) {
        "storage.set" -> {
            storage.set(extensionId, p.optString("key"), p.opt("value")?.let { it.toString() })
            okResult()
        }
        "storage.delete" -> {
            storage.set(extensionId, p.optString("key"), null)
            okResult()
        }
        "storage.clear" -> {
            storage.clear(extensionId)
            okResult()
        }
        "storage.secretGet" -> JSONObject().put(
            "value",
            Secrets.get(context, extensionId, p.optString("key")).let { it ?: JSONObject.NULL },
        )
        "storage.secretSet" -> {
            Secrets.set(context, extensionId, p.optString("key"), p.optString("value"))
            okResult()
        }
        "storage.secretDelete" -> {
            Secrets.delete(context, extensionId, p.optString("key"))
            okResult()
        }
        "config.update" -> {
            val key = p.optString("key")
            val target = p.optString("target", "workspace")
            val values = mapOf(key.substringAfterLast('.') to RuntimeJson.normalize(p.opt("value")))
            if (target == "global") storage.writeGlobalSettings(extensionId, values)
            else storage.writeWorkspaceSettings(workspace.root, extensionId, values)
            state.emit(
                "config.didChange",
                JSONObject().put("key", key).put("value", p.opt("value")).put("scope", target).toString(),
            )
            okResult()
        }
        else -> unknownApi(method)
    }

    private fun configGet(extensionId: String, p: JSONObject): JSONObject {
        val key = p.optString("key")
        val leaf = key.substringAfterLast('.')
        val workspaceValues = storage.workspaceSettings(workspace.root, extensionId)
        val globalValues = storage.globalSettings(extensionId)
        val value = when {
            workspaceValues.has(leaf) -> RuntimeJson.normalize(workspaceValues.opt(leaf))
            globalValues.has(leaf) -> RuntimeJson.normalize(globalValues.opt(leaf))
            else -> null
        }
        return JSONObject().put("found", value != null).put("value", value ?: JSONObject.NULL)
    }
}
