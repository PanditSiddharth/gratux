package com.gratux.editor

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LspDiagnosticsTest {

    private fun diagnostic(message: String): JSONObject = JSONObject()
        .put("message", message)
        .put("severity", 1)
        .put(
            "range",
            JSONObject()
                .put("start", JSONObject().put("line", 0).put("character", 0))
                .put("end", JSONObject().put("line", 0).put("character", 1)),
        )

    @Test
    fun publishStoresPerUriAndCompletesWaiter() {
        val store = LspDiagnostics()
        val uri = "file:///workspace/a.js"
        val latch = CountDownLatch(1)
        var received: JSONArray? = null

        Thread {
            received = store.await(uri, 2_000)
            latch.countDown()
        }.start()

        Thread.sleep(50)
        store.publish(uri, JSONArray().put(diagnostic("unexpected token")))

        assertTrue(latch.await(2, TimeUnit.SECONDS))
        assertNotNull(received)
        assertEquals(1, received!!.length())
        assertEquals("unexpected token", received!!.getJSONObject(0).optString("message"))
        assertEquals(1, store.cached(uri)?.length())
    }

    @Test
    fun awaitFallsBackToCachedValueOnTimeout() {
        val store = LspDiagnostics()
        val uri = "file:///workspace/b.js"
        store.publish(uri, JSONArray().put(diagnostic("cached")))

        val result = store.await(uri, 50)
        assertEquals(1, result.length())
        assertEquals("cached", result.getJSONObject(0).optString("message"))
    }

    @Test
    fun awaitReturnsEmptyArrayWhenNothingWasPublished() {
        val store = LspDiagnostics()
        val result = store.await("file:///workspace/c.js", 50)
        assertEquals(0, result.length())
        assertNull(store.cached("file:///workspace/c.js"))
    }

    @Test
    fun clearDropsTheCache() {
        val store = LspDiagnostics()
        val uri = "file:///workspace/d.js"
        store.publish(uri, JSONArray().put(diagnostic("old")))
        store.clear()
        assertNull(store.cached(uri))
    }
}
