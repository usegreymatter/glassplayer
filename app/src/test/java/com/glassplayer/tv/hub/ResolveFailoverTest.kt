package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.AllDebridClient
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.DirectStreamProber
import com.glassplayer.tv.hub.data.MultiDebridRouter
import com.glassplayer.tv.hub.data.NetworkRetryPlan
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.data.isProviderOutage
import com.glassplayer.tv.hub.data.planNetworkRetry
import com.glassplayer.tv.hub.data.resolveWithDeadline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ResolveFailoverTest {

    // ── Fakes ───────────────────────────────────────────────────────────────

    private fun response(req: Request, code: Int, body: String, headers: Map<String, String> = emptyMap()) =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("x")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun http(handler: (Request) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val (code, body) = handler(chain.request())
                response(chain.request(), code, body)
            })
            .build()

    private fun Request.form(name: String): List<String> {
        val form = body as? FormBody ?: return emptyList()
        return (0 until form.size).filter { form.name(it) == name }.map(form::value)
    }

    private fun ranked(hashChar: Char = 'a') = RankedStream(
        stream = ScraperStream(title = "Movie.mkv", infoHash = hashChar.toString().repeat(40), source = "test"),
        score = 1
    )

    private fun result(url: String) = ResolvedStreamResult(
        rankedStream = ranked(),
        unrestrictedLink = RdUnrestrictedLink(id = "id", filename = "Movie.mkv", downloadUrl = url)
    )

    private class Provider(private val resolve: suspend () -> ResolvedStreamResult) : DebridProvider {
        val invalidated = mutableListOf<String>()
        override suspend fun resolveBestCachedStream(
            rankedStreams: List<RankedStream>,
            maxAttempts: Int,
            season: Int?,
            episode: Int?,
            onProgress: ((String) -> Unit)?
        ) = resolve()

        override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = Result.failure(IOException())
        override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean) = emptyList<RdTorrent>()
        override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = Result.failure(IOException())
        override suspend fun unrestrictDirectLink(link: String): Result<String> = Result.failure(IOException())
        override suspend fun deleteTorrent(torrentId: String) = Unit
        override fun invalidateResolvedLink(downloadUrl: String) {
            invalidated += downloadUrl
        }
        override fun clearAllCaches() = Unit
    }

    private fun router(vararg providers: Pair<String, DebridProvider>, timeoutMs: Long = 200L) =
        MultiDebridRouter(
            providers.map { (name, p) -> MultiDebridRouter.ProviderEntry(name, p) { true } },
            providerTimeoutMs = timeoutMs
        )

    /** Simulates a blocking socket read that ignores coroutine cancellation. */
    private fun stuckProvider(release: CountDownLatch) = Provider {
        release.await(10, TimeUnit.SECONDS)
        throw IOException("late")
    }

    // ── 2a. Deadlines and cancellation ──────────────────────────────────────

    @Test
    fun router_movesPastAProviderStuckInBlockingIo() = runBlocking {
        val release = CountDownLatch(1)
        val startNs = System.nanoTime()

        val resolved = router(
            "Real-Debrid" to stuckProvider(release),
            "TorBox" to Provider { result("https://cdn.example/ok.mkv") }
        ).resolveBestCachedStream(listOf(ranked()))
        release.countDown()

        assertEquals("TorBox", resolved.providerName)
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startNs) < 5)
    }

    @Test
    fun router_timeoutOfTheOnlyProviderIsAReadableError() = runBlocking {
        val release = CountDownLatch(1)
        val error = runCatching {
            router("Real-Debrid" to stuckProvider(release)).resolveBestCachedStream(listOf(ranked()))
        }.exceptionOrNull()
        release.countDown()

        assertTrue(error is IOException)
        assertTrue(error!!.message!!.startsWith("Real-Debrid did not respond in time"))
    }

    @Test
    fun interactiveDeadline_throwsAUserMessageNotACancellation() = runBlocking {
        val release = CountDownLatch(1)
        val error = runCatching {
            resolveWithDeadline(timeoutMs = 100L) {
                kotlinx.coroutines.withContext(Dispatchers.IO) { release.await(10, TimeUnit.SECONDS) }
            }
        }.exceptionOrNull()
        release.countDown()

        assertTrue(error is DebridException)
        assertTrue(error!!.message!!.contains("took too long"))
    }

    @Test
    fun routerCancellation_propagatesAndDoesNotFailOver() = runBlocking {
        var secondCalled = false
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            router(
                "Real-Debrid" to Provider { awaitCancellation() },
                "TorBox" to Provider { secondCalled = true; result("x") },
                timeoutMs = 10_000L
            ).resolveBestCachedStream(listOf(ranked()))
        }
        delay(50)
        job.cancel()
        val error = runCatching { job.await() }.exceptionOrNull()

        assertTrue(error is CancellationException)
        assertFalse(secondCalled)
    }

    @Test
    fun abandonedProvider_doesNotGoOnToTheNextCandidate() = runBlocking {
        val release = CountDownLatch(1)
        val uploads = java.util.concurrent.atomic.AtomicInteger()
        val client = allDebrid { req ->
            if (req.url.encodedPath.endsWith("/magnet/upload")) {
                uploads.incrementAndGet()
                release.await(10, TimeUnit.SECONDS)
            }
            200 to """{"status":"success","data":{"magnets":[{"id":7,"ready":false}]}}"""
        }
        val job = async(Dispatchers.IO) { client.resolveBestCachedStream(listOf(ranked('a'), ranked('b'))) }
        while (uploads.get() == 0) delay(5)

        job.cancel()
        release.countDown()
        job.join()

        assertEquals(1, uploads.get())
    }

    // ── 2b. Outages fail over, "not cached" keeps trying ────────────────────

    @Test
    fun providerOutage_is5xxExceptPerFileRealDebridCodes() {
        assertTrue(isProviderOutage(500))
        assertTrue(isProviderOutage(503, rdErrorCode = 25))
        assertFalse(isProviderOutage(404))
        assertFalse(isProviderOutage(503, rdErrorCode = 19))
        assertFalse(isProviderOutage(503, rdErrorCode = 35))
    }

    private fun realDebridAddMagnetCalls(code: Int, body: String): Int {
        var adds = 0
        val client = RealDebridClient(
            keyStore = V51DedupAndCreditsTest.FakeRdStore(),
            apiBaseUrl = "https://mock.rd.local",
            httpClient = http { req ->
                if (req.url.encodedPath.endsWith("/torrents/addMagnet")) {
                    adds++
                    code to body
                } else {
                    200 to "[]"
                }
            },
            magnetPollDelayMs = 1L
        )
        runBlocking { runCatching { client.resolveBestCachedStream(listOf(ranked('a'), ranked('b'))) } }
        return adds
    }

    @Test
    fun realDebrid_outageStopsAtTheFirstCandidate() {
        assertEquals(1, realDebridAddMagnetCalls(502, "Bad Gateway"))
    }

    @Test
    fun realDebrid_rejectedTorrentStillTriesTheNextCandidate() {
        assertEquals(2, realDebridAddMagnetCalls(404, """{"error":"not found","error_code":7}"""))
        assertEquals(2, realDebridAddMagnetCalls(503, """{"error":"infringing_file","error_code":35}"""))
    }

    private fun allDebrid(handler: (Request) -> Pair<Int, String>) = AllDebridClient(
        apiKeyProvider = { "ad_key" },
        baseUrl = "https://mock.ad.local/v4",
        httpClient = http(handler)
    )

    @Test
    fun allDebrid_outageAndNetworkFailureStopAtTheFirstCandidate() = runBlocking {
        var uploads = 0
        val down = allDebrid { uploads++; 503 to "Service Unavailable" }
        val downError = runCatching { down.resolveBestCachedStream(listOf(ranked('a'), ranked('b'))) }.exceptionOrNull()
        assertEquals(503, (downError as DebridException).httpCode)
        assertEquals(1, uploads)

        uploads = 0
        val offline = allDebrid { uploads++; throw IOException("unreachable") }
        val offlineError = runCatching { offline.resolveBestCachedStream(listOf(ranked('a'), ranked('b'))) }.exceptionOrNull()
        assertEquals("unreachable", offlineError?.message)
        assertEquals(1, uploads)
    }

    // ── 2c. One bounded retry after a player network error ──────────────────

    @Test
    fun networkRetryPlan_table() {
        val both = listOf("Real-Debrid", "TorBox")
        assertEquals(NetworkRetryPlan("Real-Debrid"), planNetworkRetry(2001, false, "Real-Debrid", both))
        assertEquals(NetworkRetryPlan(null), planNetworkRetry(2004, false, "Real-Debrid", listOf("Real-Debrid")))
        assertEquals(NetworkRetryPlan(null), planNetworkRetry(2000, false, null, emptyList()))
        assertNull(planNetworkRetry(2001, true, "Real-Debrid", both))
        assertNull(planNetworkRetry(1999, false, "Real-Debrid", both))
        assertNull(planNetworkRetry(3001, false, "Real-Debrid", both))
    }

    @Test
    fun router_excludingSkipsTheFailedProviderAndInvalidationReachesAll() = runBlocking {
        val first = Provider { result("https://cdn.example/dead.mkv") }
        val second = Provider { result("https://cdn.example/fresh.mkv") }
        val router = router("Real-Debrid" to first, "TorBox" to second)

        router.invalidateResolvedLink("https://cdn.example/dead.mkv")
        val resolved = router.excluding("Real-Debrid").resolveBestCachedStream(listOf(ranked()))

        assertEquals("TorBox", resolved.providerName)
        assertEquals(1, first.invalidated.size)
        assertEquals(1, second.invalidated.size)
    }

    // ── 2d. AllDebrid v4.1 status + magnet/files ────────────────────────────

    private val filesBody = """
        {"status":"success","data":{"magnets":[{"id":7,"files":[
          {"n":"Season 1","e":[{"n":"Movie.mkv","s":6000000000,"l":"https://alldebrid.com/f/abc"}]}
        ]}]}}
    """.trimIndent()

    private fun allDebridV41(calls: MutableList<String>, statusId: Int = 7) = allDebrid { req ->
        val path = req.url.encodedPath
        calls += "${req.method} $path"
        200 to when (path) {
            "/v4/magnet/upload" -> """{"status":"success","data":{"magnets":[{"id":7,"ready":true}]}}"""
            "/v4.1/magnet/status" ->
                """{"status":"success","data":{"magnets":[{"id":$statusId,"statusCode":4,"filename":"Movie"}]}}"""
            "/v4/magnet/files" -> {
                assertEquals(listOf("7"), req.form("id[]"))
                filesBody
            }
            "/v4/link/unlock" ->
                """{"status":"success","data":{"link":"https://cdn.alldebrid.com/dl/movie.mkv"}}"""
            else -> """{"status":"success","data":{}}"""
        }
    }

    @Test
    fun allDebrid_resolvesThroughV41StatusAndTheFileTree_thenInvalidates() = runBlocking {
        val calls = mutableListOf<String>()
        val client = allDebridV41(calls)

        val url = client.resolveBestCachedStream(listOf(ranked())).unrestrictedLink.downloadUrl
        assertEquals("https://cdn.alldebrid.com/dl/movie.mkv", url)
        assertTrue("POST /v4.1/magnet/status" in calls)
        assertTrue("POST /v4/magnet/files" in calls)

        client.resolveBestCachedStream(listOf(ranked()))
        assertEquals(1, calls.count { it.endsWith("/magnet/upload") })

        client.invalidateResolvedLink(url)
        client.resolveBestCachedStream(listOf(ranked()))
        assertEquals(2, calls.count { it.endsWith("/magnet/upload") })
    }

    @Test
    fun allDebrid_neverPlaysAnotherMagnetWhenTheRequestedIdIsMissing() = runBlocking {
        val calls = mutableListOf<String>()
        val error = runCatching {
            allDebridV41(calls, statusId = 99).resolveBestCachedStream(listOf(ranked()))
        }.exceptionOrNull()

        assertTrue(error!!.message!!.contains("not found"))
        assertFalse(calls.any { it.endsWith("/link/unlock") })
    }

    @Test
    fun allDebrid_libraryListingAttachesLinksFromMagnetFiles() = runBlocking {
        val torrents = allDebridV41(mutableListOf()).getTorrents()

        assertEquals(listOf("https://alldebrid.com/f/abc"), torrents.single().links)
        assertEquals("Season 1/Movie.mkv", torrents.single().files.single().path)
    }

    // ── 2e. Proxy probe ─────────────────────────────────────────────────────

    private val proxyUrl = "https://comet.elfhosted.com/playback/abc"

    @Test
    fun probe_unknownOrLargeRangeTotalIsNotAOneByteClip() {
        assertNull(DirectStreamProber.parseTotalLengthBytes("bytes 0-0/*", 1L))
        for (range in listOf("bytes 0-0/*", "bytes 0-0/8000000000")) {
            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    response(chain.request(), 206, "x", mapOf("Content-Range" to range, "Content-Type" to "video/mp4"))
                })
                .build()
            assertEquals(
                DirectStreamProber.ProbeResult.Ready(proxyUrl),
                DirectStreamProber.probeDirectStream(proxyUrl, client)
            )
        }
    }

    @Test
    fun probe_returnsTheRedirectTarget() {
        val target = "https://cdn.example.com/dl/movie.mkv"
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val redirect = Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .build()
                response(
                    chain.request().newBuilder().url(target).build(),
                    206,
                    "x",
                    mapOf("Content-Range" to "bytes 0-0/8000000000")
                ).newBuilder().priorResponse(redirect).build()
            })
            .build()

        assertEquals(DirectStreamProber.ProbeResult.Ready(target), DirectStreamProber.probeDirectStream(proxyUrl, client))
    }

    // ── 2f. Scraper cancellation ────────────────────────────────────────────

    @Test
    fun scraper_doesNotSwallowCancellationAsAnEmptyResult() = runBlocking {
        val client = StreamScraperClient(
            baseUrlsProvider = { listOf("https://addon.invalid") },
            httpClient = http { throw CancellationException("cancelled") }
        )

        val error = runCatching { client.fetchAndRankMovieStreams("tt0000001") }.exceptionOrNull()

        assertTrue(error is CancellationException)
    }
}
