package com.gratux.extensions.runtime

import com.gratux.extensions.*
import com.gratux.extensions.ExtensionRuntime.ApiException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** `commands.*` API plus command execution (palette, status bar, other extensions). */
internal class RuntimeCommands(
    private val state: RuntimeState,
    private val ui: ExtensionUiState,
    private val callbacks: IdeCallbacks,
    private val scope: CoroutineScope,
    private val activate: (String) -> Unit,
) {
    private val waiters = ConcurrentHashMap<Long, CompletableDeferred<Any?>>()

    suspend fun handle(extensionId: String, method: String, p: JSONObject): Any? = when (method) {
        "commands.register" -> {
            val id = p.optString("id")
            if (id.isBlank()) throw ApiException("invalid", "Command id is required")
            state.commandOwners[id] = extensionId
            okResult()
        }
        "commands.unregister" -> {
            state.commandOwners.remove(p.optString("id"), extensionId)
            okResult()
        }
        "commands.execute" -> execute(p.optString("id"), p.optJSONArray("args"))
        "commands.list" -> JSONArray(state.commandOwners.keys.sorted())
        else -> unknownApi(method)
    }

    suspend fun execute(id: String, args: JSONArray?): Any? {
        if (id.isBlank()) throw ApiException("invalid", "Command id is required")
        val owner = state.commandOwners[id]
        if (owner == null) {
            val builtin = runCatching {
                callbacks.runBuiltinCommand(id, args?.let { array -> (0 until array.length()).map { array.opt(it) } } ?: emptyList())
            }
            if (builtin.isSuccess) return builtin.getOrNull() ?: okResult()
            throw ApiException("no_command", "Unknown command '$id'")
        }
        activate(owner)
        val requestId = state.requestSequence.getAndIncrement()
        val waiter = CompletableDeferred<Any?>()
        waiters[requestId] = waiter
        state.host?.dispatchCommand(owner, id, (args ?: JSONArray()).toString(), requestId)
        return withContext(Dispatchers.Default) {
            try {
                withTimeout(15_000) { waiter.await() }
            } catch (error: TimeoutCancellationException) {
                waiters.remove(requestId, waiter)
                throw ApiException("command_timeout", "Command '$id' did not answer")
            }
        }
    }

    /** Handles a `runtime.commandResult` report from the host. */
    fun onResult(params: JSONObject) {
        val requestId = params.optLong("requestId", 0)
        waiters.remove(requestId)?.let { waiter ->
            if (params.optBoolean("ok", false)) waiter.complete(params.opt("result"))
            else waiter.completeExceptionally(ApiException("command_failed", params.optString("error", "Command failed")))
        }
    }

    /** Runs a contributed command from the command palette or a status bar item. */
    fun run(id: String, args: Array<out Any?>) {
        scope.launch {
            runCatching {
                if (!state.contributionsReady) {
                    val ready = withTimeoutOrNull(10_000) {
                        while (!state.contributionsReady) delay(25)
                        true
                    }
                    if (ready != true) throw ApiException("host_not_ready", "Extension host is not ready yet")
                }
                val array = JSONArray()
                args.forEach { array.put(it ?: JSONObject.NULL) }
                execute(id, array)
            }.onFailure {
                ui.toast("Command $id failed: ${it.message}")
                ui.log("platform", "error", "command $id failed: ${it.message}")
            }
        }
    }
}
