package com.glassplayer.tv.hub

import com.glassplayer.tv.EngineExitProbe
import com.glassplayer.tv.hub.data.HomeCacheClient
import com.glassplayer.tv.hub.data.HomeCacheJob
import com.glassplayer.tv.hub.data.WatchPartyClient
import com.glassplayer.tv.hub.data.WatchPartyEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Regression tests for isolated backlog root causes: Home Cache ids, Watch Party leaks, exit capture. */
class BacklogIsolatedBugFixesTest {

    private val jsonType = "application/json".toMediaType()

    private fun lookupHomeCache(
        jobsJson: String,
        mediaType: String = "movie",
        season: Int? = null,
        episode: Int? = null
    ): String? = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(jobsJson.toResponseBody(jsonType))
                .build()
        }.build()
        HomeCacheClient(http).findReadyStreamUrl(
            "http://nas.local:8780",
            550,
            mediaType,
            season,
            episode
        )
    }

    @Test
    fun compositeCacheKey_distinguishesMovieFromTvAndEpisode() {
        assertEquals("movie:550", HomeCacheClient.compositeCacheKey("movie", 550))
        assertEquals("tv:550", HomeCacheClient.compositeCacheKey("tv", 550))
        assertEquals("tv:550:s1e2", HomeCacheClient.compositeCacheKey("tv", 550, 1, 2))
        assertEquals("movie:550", HomeCacheClient.compositeCacheKey(" MOVIE", 550))
    }

    @Test
    fun findReadyStreamUrl_movieAndTvWithSameTmdbIdNeverCrossMatch() {
        val jobs = """
            [
              {"id":"m1","title":"Fight Club","status":"ready","progress":100,
               "stream_url":"http://nas.local/movie.mkv","tmdb_id":550,"media_type":"movie"},
              {"id":"t1","title":"Fight Club S1E2","status":"ready","progress":100,
               "stream_url":"http://nas.local/show.mkv","tmdb_id":550,"media_type":"tv",
               "season":1,"episode":2}
            ]
        """.trimIndent()
        assertEquals("http://nas.local/movie.mkv", lookupHomeCache(jobs, "movie"))
        assertEquals("http://nas.local/show.mkv", lookupHomeCache(jobs, "tv", 1, 2))
        assertNull(lookupHomeCache(jobs, "tv"))
        assertNull(lookupHomeCache(jobs, "movie", 1, 2))
    }

    @Test
    fun findReadyStreamUrl_legacyServerWithoutMediaTypeStillSeparatesMovieAndTv() {
        val movieJob = """
            [{"id":"m1","title":"Fight Club","status":"ready","progress":100,
              "stream_url":"http://nas.local/movie.mkv","tmdb_id":550}]
        """.trimIndent()
        assertNull(lookupHomeCache(movieJob, "tv", 1, 2))
        assertEquals("http://nas.local/movie.mkv", lookupHomeCache(movieJob, "movie"))

        val markedTvJob = """
            [{"id":"t1","title":"Some Show S1E2","status":"ready","progress":100,
              "stream_url":"http://nas.local/show.mkv","tmdb_id":550}]
        """.trimIndent()
        assertNull(lookupHomeCache(markedTvJob, "movie"))
        assertEquals("http://nas.local/show.mkv", lookupHomeCache(markedTvJob, "tv", 1, 2))

        val numberedTvJob = """
            [{"id":"t2","title":"Some Show","status":"ready","progress":100,
              "stream_url":"http://nas.local/show2.mkv","tmdb_id":550,"season":1,"episode":2}]
        """.trimIndent()
        assertNull(lookupHomeCache(numberedTvJob, "movie"))
        assertEquals("http://nas.local/show2.mkv", lookupHomeCache(numberedTvJob, "tv", 1, 2))
    }

    @Test
    fun findReadyStreamUrl_rejectsMismatchedCompositeCacheKey() {
        val mismatched = """
            [{"id":"m1","title":"Fight Club","status":"ready","progress":100,
              "stream_url":"http://nas.local/movie.mkv","tmdb_id":550,
              "media_type":"movie","cache_key":"tv:550"}]
        """.trimIndent()
        assertNull(lookupHomeCache(mismatched, "movie"))

        val matching = """
            [{"id":"t1","title":"Some Show S1E2","status":"ready","progress":100,
              "stream_url":"http://nas.local/show.mkv","tmdb_id":550,
              "cache_key":"tv:550:s1e2"}]
        """.trimIndent()
        assertEquals("http://nas.local/show.mkv", lookupHomeCache(matching, "tv", 1, 2))
        assertNull(lookupHomeCache(matching, "movie"))
    }

    @Test
    fun startPreload_sendsCompositeCacheKeyAndParsesMediaType() = runBlocking {
        val bodies = Collections.synchronizedList(mutableListOf<String>())
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            if (req.method == "POST") {
                val buffer = Buffer()
                req.body?.writeTo(buffer)
                bodies += buffer.readUtf8()
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    """{"job":{"id":"j1","title":"Some Show S1E2","status":"ready","progress":100,
                        "stream_url":"/files/show.mkv","tmdb_id":550,"media_type":"tv"}}"""
                        .toResponseBody(jsonType)
                )
                .build()
        }.build()
        val result = HomeCacheClient(http).startPreload(
            "http://nas.local:8780",
            "https://cdn.example/show.mkv",
            "Some Show S1E2",
            550,
            "tv",
            1,
            2
        )
        assertTrue(result.isSuccess)
        val job = result.getOrThrow()
        assertEquals("tv", job.mediaType)
        assertEquals("http://nas.local:8780/files/show.mkv", job.streamUrl)
        val payload = JSONObject(bodies.single())
        assertEquals("tv:550:s1e2", payload.getString("cache_key"))
        assertEquals("tv", payload.getString("media_type"))
        assertEquals(550, payload.getInt("tmdb_id"))
        assertNull(HomeCacheJob("id", "title", "ready").mediaType)
    }

    /** A stream line held behind [gate], then closed only when OkHttp closes the body. */
    private class HeldLineBody(
        private val gate: CountDownLatch,
        private val line: String?,
        private val closed: CountDownLatch
    ) : ResponseBody() {
        override fun contentType(): MediaType? = null
        override fun contentLength(): Long = -1L
        override fun source(): BufferedSource {
            val raw = object : Source {
                private var sent = false
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (!sent) {
                        gate.await(5, TimeUnit.SECONDS)
                        sent = true
                        val text = line ?: return -1L
                        val encoded = "$text\n"
                        sink.writeUtf8(encoded)
                        return encoded.toByteArray(Charsets.UTF_8).size.toLong()
                    }
                    return -1L
                }

                override fun timeout(): Timeout = Timeout.NONE
                override fun close() {
                    closed.countDown()
                }
            }
            return raw.buffer()
        }
    }

    private fun ntfyLine(action: String, sender: String = "peer"): String {
        val body = JSONObject()
            .put("action", action)
            .put("pos", 12.5)
            .put("sender", sender)
            .toString()
        return JSONObject()
            .put("event", "message")
            .put("message", body)
            .toString()
    }

    @Test
    fun watchParty_eventsArrivingAfterStopAreDropped() = runBlocking {
        val gate = CountDownLatch(1)
        val connected = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<WatchPartyEvent>())
        val connectionChanges = Collections.synchronizedList(mutableListOf<Boolean>())
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(HeldLineBody(gate, ntfyLine("pause"), closed))
                .build()
        }.build()
        val client = WatchPartyClient(http)
        val parent = Job()
        val scope = CoroutineScope(parent + Dispatchers.IO)
        try {
            client.startRoom(
                scope,
                "GP-ABCD-EFGH",
                onEvent = { events += it },
                onConnectionChanged = { isConnected ->
                    connectionChanges += isConnected
                    if (isConnected) connected.countDown()
                }
            )
            assertTrue(connected.await(5, TimeUnit.SECONDS))
            client.stop()
            val changesBefore = connectionChanges.size
            gate.countDown()
            assertTrue(closed.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertTrue(events.isEmpty())
            assertEquals(changesBefore, connectionChanges.size)
        } finally {
            gate.countDown()
            client.stop(true)
            parent.cancelAndJoin()
        }
    }

    @Test
    fun watchParty_staleRoomEventsAndCallbacksAreDroppedAfterSwitch() = runBlocking {
        val oldGate = CountDownLatch(1)
        val oldConnected = CountDownLatch(1)
        val oldClosed = CountDownLatch(1)
        val newGate = CountDownLatch(1)
        val newConnected = CountDownLatch(1)
        val newClosed = CountDownLatch(1)
        val requests = AtomicInteger(0)
        val oldEvents = Collections.synchronizedList(mutableListOf<WatchPartyEvent>())
        val oldChanges = Collections.synchronizedList(mutableListOf<Boolean>())
        val newEvents = Collections.synchronizedList(mutableListOf<WatchPartyEvent>())
        val newChanges = Collections.synchronizedList(mutableListOf<Boolean>())
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val n = requests.incrementAndGet()
            val body = if (n == 1) {
                HeldLineBody(oldGate, ntfyLine("pause", "old-peer"), oldClosed)
            } else {
                HeldLineBody(newGate, null, newClosed)
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
        }.build()
        val client = WatchPartyClient(http)
        val parent = Job()
        val scope = CoroutineScope(parent + Dispatchers.IO)
        try {
            client.startRoom(
                scope,
                "GP-ABCD-EFGH",
                onEvent = { oldEvents += it },
                onConnectionChanged = {
                    oldChanges += it
                    if (it) oldConnected.countDown()
                }
            )
            assertTrue(oldConnected.await(5, TimeUnit.SECONDS))
            client.startRoom(
                scope,
                "GP-WXYZ-9876",
                onEvent = { newEvents += it },
                onConnectionChanged = {
                    newChanges += it
                    if (it) newConnected.countDown()
                }
            )
            assertTrue(newConnected.await(5, TimeUnit.SECONDS))
            val oldChangesBefore = oldChanges.size
            oldGate.countDown()
            assertTrue(oldClosed.await(5, TimeUnit.SECONDS))
            Thread.sleep(100)
            assertTrue(oldEvents.isEmpty())
            assertEquals(oldChangesBefore, oldChanges.size)
            assertTrue(newEvents.isEmpty())
        } finally {
            oldGate.countDown()
            newGate.countDown()
            client.stop(true)
            parent.cancelAndJoin()
        }
    }

    @Test
    fun captureBeforeRelease_readsLivePositionStrictlyBeforeRelease() {
        val engine = Any()
        val probe = EngineExitProbe<Any>()
        probe.attach(engine)
        val order = mutableListOf<String>()
        val result = probe.captureBeforeRelease(
            engine,
            readLive = {
                order += "read"
                assertEquals(listOf("read"), order)
                42_500L to 100_000L
            },
            release = { order += "release" }
        )
        assertEquals(listOf("read", "release"), order)
        assertEquals(42_500L to 100_000L, result)
        assertEquals(42_500L to 100_000L, probe.read { 0L to 0L })
    }

    @Test
    fun captureBeforeRelease_releasesEvenWhenReadThrows() {
        val engine = Any()
        val probe = EngineExitProbe<Any>()
        probe.attach(engine)
        var threw = false
        var released = false
        try {
            probe.captureBeforeRelease(
                engine,
                readLive = { throw IllegalStateException("engine gone") },
                release = { released = true }
            )
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertTrue(released)
    }

    @Test
    fun capture_neverOverwritesValidPositiveSnapshotWithZeroTeardownReading() {
        val engine = Any()
        val probe = EngineExitProbe<Any>()
        probe.attach(engine)
        probe.capture(engine, 12_345L, 60_000L)
        probe.capture(engine, 0L, 0L)
        probe.capture(engine, 0L, 60_000L)
        probe.capture(engine, 12_345L, 0L)
        assertEquals(12_345L to 60_000L, probe.read { 0L to 0L })
        val fallback = probe.captureBeforeRelease(
            engine,
            readLive = { 0L to 0L },
            release = {}
        )
        assertEquals(12_345L to 60_000L, fallback)
        assertEquals(12_345L to 60_000L, probe.read { 0L to 0L })
    }

    @Test
    fun attachNewEngineClearsPreviousEngineSnapshot() {
        val first = Any()
        val second = Any()
        val probe = EngineExitProbe<Any>()
        probe.attach(first)
        probe.capture(first, 50_000L, 100_000L)
        probe.attach(second)
        assertNull(
            probe.captureBeforeRelease(
                second,
                readLive = { 0L to 0L },
                release = {}
            )
        )
        assertEquals(1L to 2L, probe.read { 1L to 2L })
        probe.capture(first, 99_000L, 100_000L)
        assertEquals(1L to 2L, probe.read { 1L to 2L })
    }

}
