package com.gratux.extensions.runtime

import com.gratux.extensions.ExtensionRuntime.ApiException
import com.gratux.extensions.IdeCallbacks
import com.gratux.linux.TermuxEnv
import com.gratux.linux.Workspace
import com.gratux.terminal.TermuxTerminalSession
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** `terminal.*` API; maps terminal sessions to the stable string ids that extensions see. */
internal class RuntimeTerminals(
    private val env: TermuxEnv,
    private val workspace: Workspace,
    private val callbacks: IdeCallbacks,
) {
    private val terminalIds = ConcurrentHashMap<String, TermuxTerminalSession>()
    private val reverseTerminalIds = ConcurrentHashMap<TermuxTerminalSession, String>()
    private val terminalSequence = AtomicLong(1)

    fun sync(method: String, p: JSONObject): Any? = when (method) {
        "terminal.create" -> create(p)
        "terminal.active" -> JSONObject().put("id", activeId())
        else -> throw ApiException("unknown_method", "Unknown synchronous API '$method'")
    }

    fun handle(method: String, p: JSONObject): Any? = when (method) {
        "terminal.sendText" -> {
            val session = require(p)
            session.write(p.optString("text") + if (p.optBoolean("addNewline", true)) "\r" else "")
            okResult()
        }
        "terminal.execute" -> {
            require(p).execute(p.optString("command"))
            okResult()
        }
        "terminal.read" -> require(p).output.value
        "terminal.resize" -> {
            require(p).resize(p.optInt("cols", 80), p.optInt("rows", 24))
            okResult()
        }
        "terminal.show" -> {
            callbacks.showTerminal(require(p))
            okResult()
        }
        "terminal.close" -> {
            val session = byId(p.optString("id"))
            if (session != null) callbacks.closeTerminal(session)
            okResult()
        }
        "terminal.list" -> list()
        "terminal.getProfiles" -> profiles()
        else -> unknownApi(method)
    }

    private fun require(p: JSONObject): TermuxTerminalSession =
        byId(p.optString("id")) ?: throw ApiException("no_terminal", "Unknown terminal")

    fun idOf(session: TermuxTerminalSession?): String {
        if (session == null) return ""
        return reverseTerminalIds.getOrPut(session) {
            val id = "t${terminalSequence.getAndIncrement()}"
            terminalIds[id] = session
            id
        }
    }

    fun activeId(): String = idOf(callbacks.activeTerminalOrNull())

    fun byId(id: String): TermuxTerminalSession? {
        terminalIds[id]?.let { return it }
        val session = callbacks.terminalForId(id)
        if (session != null) terminalIds[id] = session
        return session
    }

    fun create(p: JSONObject): JSONObject {
        val session = callbacks.createTerminal(
            p.optString("cwd").ifBlank { workspace.root.absolutePath },
            p.optString("name"),
            p.optBoolean("showInPanel", true),
        )
        val id = idOf(session)
        return JSONObject()
            .put("id", id)
            .put("name", p.optString("name", "bash"))
            .put("cwd", session.currentDirectory())
            .put("pid", session.pid())
            .put("shellPath", env.bash.absolutePath)
    }

    fun list(): JSONArray {
        val out = JSONArray()
        callbacks.terminalSessions().forEach { session ->
            out.put(
                JSONObject()
                    .put("id", idOf(session))
                    .put("name", "bash")
                    .put("cwd", session.currentDirectory())
                    .put("pid", session.pid()),
            )
        }
        return out
    }

    fun profiles(): JSONArray = JSONArray().put(
        JSONObject()
            .put("shellPath", env.bash.absolutePath)
            .put("name", "bash")
            .put("environment", JSONObject())
            .put("cwd", workspace.root.absolutePath),
    )
}
