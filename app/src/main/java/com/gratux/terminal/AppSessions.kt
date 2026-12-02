package com.gratux.terminal

import java.util.Collections
import java.util.WeakHashMap

/**
 * Process-wide registry of shell sessions. MainActivity asks it whether anything is still
 * running when the app goes to the background: if so it starts [KeepAliveService] so the
 * process - and the dev server the user started in that shell - is not recycled while they
 * look at http://localhost:3000 in the browser.
 *
 * Weak keys: a session that nobody references any more must not keep the registry alive.
 */
object AppSessions {
    private val sessions: MutableSet<TermuxTerminalSession> =
        Collections.newSetFromMap(WeakHashMap<TermuxTerminalSession, Boolean>())

    fun register(session: TermuxTerminalSession) {
        synchronized(sessions) { sessions.add(session) }
    }

    /** True when at least one shell is currently running. */
    fun anyRunning(): Boolean = synchronized(sessions) {
        sessions.any { runCatching { it.isRunning.value }.getOrDefault(false) }
    }
}
