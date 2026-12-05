package com.gratux.extensions.runtime

import com.gratux.extensions.*
import com.gratux.extensions.ExtensionRuntime.ApiException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Routes calls coming from the JS host to the per-domain API classes, enforcing
 * the permission checks first. Domain is the part of the method before the dot.
 */
internal class RuntimeDispatcher(
    private val state: RuntimeState,
    private val store: ExtensionStore,
    private val ui: ExtensionUiState,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val gate: RuntimePermissionGate,
    private val commands: RuntimeCommands,
    private val window: RuntimeWindowApi,
    private val fs: RuntimeFsApi,
    private val editor: RuntimeEditorApi,
    private val languages: RuntimeLanguagesApi,
    private val storage: RuntimeStorageApi,
    private val android: RuntimeAndroidApi,
    private val terminals: RuntimeTerminals,
    private val network: RuntimeNetwork,
    private val ai: RuntimeAi,
    private val providers: RuntimeProviders,
) {

    fun onSyncCall(extensionId: String, method: String, params: JSONObject): String {
        // extensionId here already went through token resolution in ExtensionHost.
        return try {
            if (extensionId == ExtensionRuntime.RUNTIME_ID) {
                return ExtensionHost.fail("forbidden", "runtime channel is internal")
            }
            val manifest = state.manifests[extensionId] ?: throw ApiException("unknown_extension", "Extension is not loaded")
            val entry = store.get(extensionId) ?: throw ApiException("unknown_extension", "Extension is not installed")
            gate.check(manifest, entry, method)
            val result = syncDispatch(extensionId, manifest, method, params)
            ExtensionHost.ok(result?.toString() ?: "null")
        } catch (e: ApiException) {
            ExtensionHost.fail(e.code, e.message ?: "error")
        } catch (e: Throwable) {
            ui.log(extensionId, "error", "$method failed: ${e.message}")
            ExtensionHost.fail("internal", e.message ?: e.javaClass.simpleName)
        }
    }

    fun onAsyncCall(requestId: Long, extensionId: String, method: String, params: JSONObject) {
        if (extensionId == ExtensionRuntime.RUNTIME_ID) {
            handleRuntimeReport(method, params)
            return
        }
        val host = state.host ?: return
        val manifest = state.manifests[extensionId]
        val entry = store.get(extensionId)
        if (manifest == null || entry == null) {
            host.reply(requestId, null, "Extension is not installed or not loaded")
            return
        }
        scope.launch {
            try {
                val result = if (method == "permissions.request") {
                    val permission = params.optString("permission").trim()
                    JSONObject().put("granted", gate.request(extensionId, manifest, permission))
                } else {
                    gate.ensure(extensionId, manifest, method)
                    if (method in RuntimeApiTable.IO_METHODS) {
                        withContext(io) { asyncDispatch(extensionId, manifest, method, params) }
                    } else {
                        asyncDispatch(extensionId, manifest, method, params)
                    }
                }
                host.reply(requestId, result?.toString() ?: "null", null)
            } catch (e: ApiException) {
                host.reply(requestId, null, e.message ?: "error")
            } catch (e: Throwable) {
                ui.log(extensionId, "error", "$method failed: ${e.message}")
                host.reply(requestId, null, e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun syncDispatch(extensionId: String, manifest: ExtensionManifest, method: String, p: JSONObject): Any? =
        when (method) {
            "env.info" -> android.envInfo()
            "permissions.list" -> gate.info(extensionId, manifest)
            "editor.getState" -> editor.state()
            "fs.readFileSync", "fs.writeFileSync", "fs.exists", "fs.stat", "workspace.info" ->
                fs.sync(extensionId, method, p)
            "config.get", "storage.get", "storage.keys" -> storage.sync(extensionId, method, p)
            "android.deviceInfo" -> android.deviceInfo()
            "terminal.create", "terminal.active" -> terminals.sync(method, p)
            else -> throw ApiException("unknown_method", "Unknown synchronous API '$method'")
        }

    private suspend fun asyncDispatch(
        extensionId: String,
        manifest: ExtensionManifest,
        method: String,
        p: JSONObject,
    ): Any? = when (method.substringBefore('.')) {
        "commands" -> commands.handle(extensionId, method, p)
        "window" -> window.handle(extensionId, manifest, method, p)
        "workspace", "fs" -> fs.handle(extensionId, method, p)
        "editor" -> editor.handle(extensionId, method, p)
        "languages", "lsp" -> languages.handle(extensionId, manifest, method, p)
        "terminal" -> terminals.handle(method, p)
        "network" -> when (method) {
            "network.fetch" -> network.fetch(p)
            "network.cancelAll" -> {
                network.cancelAll()
                okResult()
            }
            "network.authorizeWebSocket" -> okResult()
            else -> unknownApi(method)
        }
        "storage", "config" -> storage.handle(extensionId, method, p)
        "android" -> android.handle(extensionId, method, p)
        "ai" -> when (method) {
            "ai.providers" -> ai.providers()
            "ai.request" -> ai.request(p)
            "ai.stream" -> ai.stream(p)
            "ai.cancel" -> ai.cancel(p.optString("requestId"))
            "ai.models" -> ai.models(p.optString("provider", ""))
            else -> unknownApi(method)
        }
        else -> unknownApi(method)
    }

    /** Reports the JS runtime sends about itself on the internal channel. */
    private fun handleRuntimeReport(method: String, params: JSONObject) {
        when (method) {
            "runtime.loaded" -> ui.log(params.optString("id", ""), "info", "loaded")
            "runtime.activated" -> {
                val id = params.optString("id", "")
                val error = params.optString("error", "")
                if (error.isNotBlank()) {
                    ui.log(id, "error", "activation failed: $error")
                    ui.lastError = "$id: $error"
                } else {
                    ui.log(id, "info", "activated (${params.optString("event", "manual")})")
                }
            }
            "runtime.deactivated" -> ui.log(params.optString("id", ""), "info", "deactivated")
            "runtime.loadFailed" -> {
                val id = params.optString("id", "")
                val error = params.optString("error", "")
                ui.log(id, "error", "failed to load: $error")
                ui.lastError = "$id: $error"
            }
            "runtime.commandResult" -> commands.onResult(params)
            "runtime.providerResult" -> providers.onResult(params)
        }
    }
}
