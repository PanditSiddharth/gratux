package com.gratux.extensions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks running AI streaming requests so they can be cancelled by id and cleaned
 * up when the extension host is disposed.
 */
object AiStreams {

    private val jobs = ConcurrentHashMap<String, Job>()

    fun start(
        requestId: String,
        scope: CoroutineScope,
        work: suspend () -> String,
        onDone: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        jobs.remove(requestId)?.cancel()
        jobs[requestId] = scope.launch {
            try {
                val text = work()
                onDone(text)
            } catch (e: kotlinx.coroutines.CancellationException) {
                onError("Cancelled")
            } catch (e: Throwable) {
                onError(e.message ?: e.javaClass.simpleName)
            } finally {
                jobs.remove(requestId)
            }
        }
    }

    fun cancel(requestId: String): Boolean {
        val job = jobs.remove(requestId) ?: return false
        job.cancel()
        return true
    }

    fun cancelAll() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }
}
