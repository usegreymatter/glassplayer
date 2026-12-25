package com.glassplayer.tv.hub.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WatchPartyLeaveTest {
    private val ndjsonType = "application/x-ndjson".toMediaType()
    private val jsonType = "application/json".toMediaType()

    private fun streamResponse(request: Request, text: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(text.toResponseBody(ndjsonType))
            .build()

    private fun ntfyLine(action: String, sender: String = "peer", id: String? = null): String {
        val body = JSONObject()
            .put("action", action)
            .put("pos", 12.5)
            .put("sender", sender)
            .toString()
        val wrapper = JSONObject()
            .put("event", "message")
            .put("message", body)
        if (id != null) wrapper.put("id", id)
        return wrapper.toString()
    }

    @Test fun aFailureAfterLeavingReportsNoDisconnect() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
            throw IOException("socket closed")
        }.build()
        val parent = Job()
        val client = WatchPartyClient(http)
        val changes = Collections.synchronizedList(mutableListOf<Boolean>())
        client.startRoom(CoroutineScope(parent + Dispatchers.IO), "GP-ABCD-EFGH", onEvent = {}) { changes.add(it) }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        client.stop()
        release.countDown()
        parent.cancelAndJoin()
        assertEquals(emptyList<Boolean>(), changes.toList())
    }

    @Test fun cleanStreamEofBacksOffBeforeReconnecting() = runBlocking {
        val requests = AtomicInteger(0)
        val first = CountDownLatch(1)
        val second = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val n = requests.incrementAndGet()
            if (n == 1) first.countDown() else if (n == 2) second.countDown()
            streamResponse(chain.request(), "")
        }.build()
        val parent = Job()
        val scope = CoroutineScope(parent + Dispatchers.IO)
        val client = WatchPartyClient(http)
        try {
            client.startRoom(scope, "GP-ABCD-EFGH", onEvent = {}, onConnectionChanged = {})
            assertTrue(first.await(10, TimeUnit.SECONDS))
            assertFalse(
                "a clean stream EOF must wait for reconnect backoff instead of reconnecting immediately",
                second.await(400, TimeUnit.MILLISECONDS)
            )
            assertTrue("clean EOF should reconnect after the backoff window", second.await(5, TimeUnit.SECONDS))
        } finally {
            client.stop(true)
            parent.cancelAndJoin()
        }
    }

    @Test fun reconnectResumesStreamWithSinceCursor() = runBlocking {
        val urls = Collections.synchronizedList(mutableListOf<String>())
        val requests = AtomicInteger(0)
        val secondRequest = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            urls += req.url.toString()
            val n = requests.incrementAndGet()
            if (n == 1) {
                streamResponse(req, ntfyLine("pause", sender = "peer1", id = "msg-1") + "\n")
            } else {
                secondRequest.countDown()
                streamResponse(req, "")
            }
        }.build()
        val parent = Job()
        val scope = CoroutineScope(parent + Dispatchers.IO)
        val client = WatchPartyClient(http)
        try {
            client.startRoom(scope, "GP-ABCD-EFGH", onEvent = {}, onConnectionChanged = {})
            assertTrue(secondRequest.await(10, TimeUnit.SECONDS))
            assertEquals(
                "https://ntfy.sh/glassplayer-party-gpabcdefgh/json",
                urls[0]
            )
            assertEquals(
                "https://ntfy.sh/glassplayer-party-gpabcdefgh/json?since=msg-1",
                urls[1]
            )
        } finally {
            client.stop(true)
            parent.cancelAndJoin()
        }
    }

    @Test fun outboundSendsAreSerializedInFifoOrder() = runBlocking {
        val actions = Collections.synchronizedList(mutableListOf<String>())
        val order = AtomicInteger(0)
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val moreThanOne = CountDownLatch(1)
        val completed = CountDownLatch(3)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.method != "POST") {
                return@addInterceptor streamResponse(req, "")
            }
            val current = inFlight.incrementAndGet()
            if (current > maxInFlight.get()) maxInFlight.set(current)
            val buffer = Buffer()
            req.body?.writeTo(buffer)
            val action = JSONObject(buffer.readUtf8()).getString("action")
            actions += action
            if (order.incrementAndGet() == 1) {
                firstStarted.countDown()
                releaseFirst.await(10, TimeUnit.SECONDS)
            } else {
                moreThanOne.countDown()
            }
            inFlight.decrementAndGet()
            completed.countDown()
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("{}".toResponseBody(jsonType))
                .build()
        }.build()
        val parent = Job()
        val scope = CoroutineScope(parent + Dispatchers.IO)
        val client = WatchPartyClient(http)
        try {
            client.startRoom(scope, "GP-ABCD-EFGH", onEvent = {}, onConnectionChanged = {})
            client.sendEvent(scope, "play", 1.0)
            client.sendEvent(scope, "pause", 2.0)
            client.sendEvent(scope, "seek", 3.0)
            assertTrue(firstStarted.await(10, TimeUnit.SECONDS))
            assertFalse(
                "a second send must not start while the first is still in flight",
                moreThanOne.await(400, TimeUnit.MILLISECONDS)
            )
            releaseFirst.countDown()
            assertTrue(completed.await(10, TimeUnit.SECONDS))
            assertEquals(listOf("play", "pause", "seek"), actions.toList())
            assertEquals(1, maxInFlight.get())
        } finally {
            releaseFirst.countDown()
            client.stop(true)
            parent.cancelAndJoin()
        }
    }
}
