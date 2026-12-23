package com.glassplayer.tv

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.QualityRadarItem
import com.glassplayer.tv.hub.data.RadarTargetQuality
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.RealDebridException
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.ShowTrackPreference
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.data.parseReleaseFilename
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class StressTestSuite {

    private class ThreadSafeCredentialStore(
        initial: HubCredentials = HubCredentials()
    ) : CredentialStore {
        private val lock = Any()
        @Volatile
        private var creds: HubCredentials = initial

        override fun getCredentials(): HubCredentials = creds

        override fun saveRdClientCreds(clientId: String, clientSecret: String) {
            synchronized(lock) {
                creds = creds.copy(rdClientId = clientId.trim(), rdClientSecret = clientSecret.trim())
            }
        }

        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {
            synchronized(lock) {
                creds = creds.copy(
                    rdAccessToken = accessToken.trim(),
                    rdRefreshToken = refreshToken.trim(),
                    rdTokenExpiresAtMs = System.currentTimeMillis() + (expiresInSec.coerceAtLeast(60L) * 1000L)
                )
            }
        }

        override fun setRdApiKey(apiKey: String) {
            val clean = apiKey.trim()
            if (clean.isEmpty()) return
            synchronized(lock) {
                creds = creds.copy(
                    rdAccessToken = clean,
                    rdRefreshToken = null,
                    rdClientId = null,
                    rdClientSecret = null,
                    rdTokenExpiresAtMs = Long.MAX_VALUE
                )
            }
        }

        override fun updateFromLanConfig(
            openAiKey: String?,
            tmdbKey: String?,
            subdlKey: String?,
            openSubtitlesKey: String?,
            scraperUrls: List<String>?,
            watchRegion: String?
        ) {
            synchronized(lock) {
                creds = creds.copy(
                    openAiApiKey = openAiKey?.trim()?.takeIf { it.isNotEmpty() } ?: creds.openAiApiKey,
                    tmdbApiKey = tmdbKey?.trim()?.takeIf { it.isNotEmpty() } ?: creds.tmdbApiKey,
                    subdlApiKey = subdlKey?.trim()?.takeIf { it.isNotEmpty() } ?: creds.subdlApiKey,
                    openSubtitlesApiKey = openSubtitlesKey?.trim()?.takeIf { it.isNotEmpty() } ?: creds.openSubtitlesApiKey,
                    scraperBaseUrls = scraperUrls?.takeIf { it.isNotEmpty() } ?: creds.scraperBaseUrls,
                    watchRegion = watchRegion?.trim()?.uppercase()?.takeIf { it.length == 2 } ?: creds.watchRegion
                )
            }
        }

        override fun updateExtendedLanConfig(
            traktClientId: String?,
            traktClientSecret: String?,
            preferredSubtitleLang: String?,
            tvSupportsDolbyVision: Boolean?
        ) {
            synchronized(lock) {
                creds = creds.copy(
                    traktClientId = traktClientId?.trim()?.takeIf { it.isNotEmpty() } ?: creds.traktClientId,
                    traktClientSecret = traktClientSecret?.trim()?.takeIf { it.isNotEmpty() } ?: creds.traktClientSecret,
                    preferredSubtitleLang = preferredSubtitleLang?.trim()?.lowercase()?.takeIf { it.length == 2 }
                        ?: creds.preferredSubtitleLang,
                    tvSupportsDolbyVision = tvSupportsDolbyVision ?: creds.tvSupportsDolbyVision
                )
            }
        }
    }

    private data class MockHttpResponse(
        val code: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
        val contentType: String = "application/json; charset=utf-8"
    )

    private class ConcurrentMockHttpServer(
        private val handler: (method: String, path: String, headers: Map<String, String>, body: String) -> MockHttpResponse
    ) : AutoCloseable {
        private val server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0), 64)
        }
        private val running = AtomicBoolean(true)
        private val pool = Executors.newFixedThreadPool(32) { r ->
            Thread(r, "StressMockHttp").apply { isDaemon = true }
        }
        val baseUrl: String = "http://127.0.0.1:${server.localPort}"

        private val acceptThread = Thread({
            while (running.get()) {
                val sock = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                try {
                    pool.execute { handleSocket(sock) }
                } catch (_: Throwable) {
                    runCatching { sock.close() }
                }
            }
        }, "StressMockHttp-Accept").apply {
            isDaemon = true
            start()
        }

        private fun handleSocket(sock: java.net.Socket) {
            sock.use { client ->
                runCatching {
                    client.soTimeout = 10_000
                    val input = BufferedInputStream(client.getInputStream())
                    val reqLine = readLine(input) ?: return
                    val parts = reqLine.split(' ')
                    if (parts.size < 2) return
                    val method = parts[0].uppercase()
                    val path = parts[1]
                    val headers = LinkedHashMap<String, String>()
                    while (true) {
                        val line = readLine(input) ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            headers[line.substring(0, colon).trim().lowercase()] =
                                line.substring(colon + 1).trim()
                        }
                    }
                    val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                    val bodyBytes = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = input.read(bodyBytes, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    val reqBody = String(bodyBytes, 0, read, StandardCharsets.UTF_8)
                    val resp = handler(method, path, headers, reqBody)
                    val respBytes = resp.body.toByteArray(StandardCharsets.UTF_8)
                    val statusText = when (resp.code) {
                        200 -> "OK"
                        401 -> "Unauthorized"
                        403 -> "Forbidden"
                        404 -> "Not Found"
                        429 -> "Too Many Requests"
                        else -> "Error"
                    }
                    val headerText = buildString {
                        append("HTTP/1.1 ").append(resp.code).append(' ').append(statusText).append("\r\n")
                        append("Content-Type: ").append(resp.contentType).append("\r\n")
                        for ((k, v) in resp.headers) {
                            append(k).append(": ").append(v).append("\r\n")
                        }
                        append("Content-Length: ").append(respBytes.size).append("\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    val out = client.getOutputStream()
                    out.write(headerText.toByteArray(StandardCharsets.US_ASCII))
                    out.write(respBytes)
                    out.flush()
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) {
                    val arr = buf.toByteArray()
                    val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                    return String(arr, 0, len, StandardCharsets.UTF_8)
                }
                buf.write(b)
                prev = b
            }
        }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
            runCatching { pool.shutdownNow() }
        }
    }

    private fun highConcurrencyHttpClient(): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 64
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .build()
    }

    // -------------------------------------------------------------------------
    // 1. Real-Debrid Concurrency + Private API Token vs OAuth Stress
    // -------------------------------------------------------------------------

    @Test
    fun realDebrid_30Concurrent401sDeduplicateOAuthRefreshToExactlyOne() = runBlocking {
        val refreshCalls = AtomicInteger(0)
        val torrentsHits = AtomicInteger(0)

        ConcurrentMockHttpServer { _, path, headers, _ ->
            when {
                path.startsWith("/oauth/v2/token") -> {
                    refreshCalls.incrementAndGet()
                    // Hold briefly so all 30 concurrent callers contend on RealDebridClient.refreshMutex
                    Thread.sleep(80)
                    MockHttpResponse(
                        200,
                        """{"access_token":"fresh_oauth_token","refresh_token":"fresh_refresh","expires_in":3600,"token_type":"Bearer"}"""
                    )
                }
                path.startsWith("/rest/1.0/torrents") -> {
                    torrentsHits.incrementAndGet()
                    if (headers["authorization"] == "Bearer fresh_oauth_token") {
                        MockHttpResponse(
                            200,
                            """[{"id":"T1","filename":"Dune.Part.Two.2024.2160p.mkv","hash":"abcd","bytes":1024,"status":"downloaded","progress":100,"links":["https://rd/1"]}]"""
                        )
                    } else {
                        MockHttpResponse(401, """{"error":"bad_token","error_code":8}""")
                    }
                }
                else -> MockHttpResponse(404, """{"error":"not_found"}""")
            }
        }.use { server ->
            val store = ThreadSafeCredentialStore(
                HubCredentials(
                    rdAccessToken = "stale_oauth_token",
                    rdRefreshToken = "valid_refresh_token",
                    rdClientId = "client_123",
                    rdClientSecret = "secret_456",
                    rdTokenExpiresAtMs = System.currentTimeMillis() + 3_600_000L
                )
            )
            val rd = RealDebridClient(
                keyStore = store,
                oauthBaseUrl = "${server.baseUrl}/oauth/v2",
                apiBaseUrl = "${server.baseUrl}/rest/1.0",
                httpClient = highConcurrencyHttpClient(),
                torrentsCacheTtlMs = 0L
            )

            val results = (1..30).map { i ->
                async(Dispatchers.IO) {
                    rd.getTorrents(limit = 10, page = i, forceRefresh = true)
                }
            }.awaitAll()

            assertEquals("All 30 concurrent requests should succeed", 30, results.size)
            assertTrue("Every response should return torrent T1", results.all { it.size == 1 && it[0].id == "T1" })
            assertEquals("Mutex must deduplicate 30 concurrent 401s to exactly 1 OAuth refresh", 1, refreshCalls.get())
            assertEquals("fresh_oauth_token", store.getCredentials().rdAccessToken)
            assertTrue("Should have served at least 31 API calls", torrentsHits.get() >= 31)
        }
    }

    @Test
    fun realDebrid_20ConcurrentStaticApiKey401sNeverCallOAuthRefresh() = runBlocking {
        val refreshCalls = AtomicInteger(0)
        val authHeadersSeen = AtomicInteger(0)

        ConcurrentMockHttpServer { _, path, headers, _ ->
            when {
                path.startsWith("/oauth/v2/token") -> {
                    refreshCalls.incrementAndGet()
                    MockHttpResponse(500, """{"error":"should_never_be_called"}""")
                }
                path.startsWith("/rest/1.0/torrents") -> {
                    when (headers["authorization"]) {
                        "Bearer RD_STATIC_PRIVATE_KEY_BAD" -> {
                            authHeadersSeen.incrementAndGet()
                            MockHttpResponse(401, """{"error":"bad_token","error_code":8}""")
                        }
                        "Bearer RD_STATIC_PRIVATE_KEY_GOOD" -> {
                            MockHttpResponse(
                                200,
                                """[{"id":"GOOD1","filename":"Interstellar.2014.2160p.mkv","hash":"1234","bytes":2048,"status":"downloaded","progress":100,"links":["https://rd/ok"]}]"""
                            )
                        }
                        else -> MockHttpResponse(403, """{"error":"forbidden"}""")
                    }
                }
                else -> MockHttpResponse(404, """{"error":"not_found"}""")
            }
        }.use { server ->
            val store = ThreadSafeCredentialStore(
                HubCredentials(
                    rdAccessToken = "RD_STATIC_PRIVATE_KEY_BAD",
                    rdRefreshToken = "",
                    rdClientId = "leftover_client",
                    rdClientSecret = "leftover_secret",
                    rdTokenExpiresAtMs = 0L
                )
            )
            assertTrue("hasRdAuth must be true for static API key", store.getCredentials().hasRdAuth)

            val rd = RealDebridClient(
                keyStore = store,
                oauthBaseUrl = "${server.baseUrl}/oauth/v2",
                apiBaseUrl = "${server.baseUrl}/rest/1.0",
                httpClient = highConcurrencyHttpClient(),
                torrentsCacheTtlMs = 0L
            )

            val errors = (1..20).map { i ->
                async(Dispatchers.IO) {
                    runCatching { rd.getTorrents(limit = 5, page = i, forceRefresh = true) }.exceptionOrNull()
                }
            }.awaitAll()

            assertEquals("Zero OAuth refresh calls allowed for static private API key", 0, refreshCalls.get())
            assertEquals("All 20 requests must send Bearer static key", 20, authHeadersSeen.get())
            for (err in errors) {
                assertTrue("Expected RealDebridException, got $err", err is RealDebridException)
                val rdErr = err as RealDebridException
                assertEquals(401, rdErr.httpCode)
                assertEquals(
                    "Real-Debrid API key is invalid or expired — update it in Settings",
                    rdErr.userMessage
                )
            }

            // Now update to a valid direct API key via setRdApiKey() and confirm immediate success
            store.setRdApiKey("  RD_STATIC_PRIVATE_KEY_GOOD  ")
            val creds = store.getCredentials()
            assertTrue(creds.hasRdAuth)
            assertEquals("RD_STATIC_PRIVATE_KEY_GOOD", creds.rdAccessToken)
            assertNull(creds.rdRefreshToken)
            assertNull(creds.rdClientId)
            assertNull(creds.rdClientSecret)
            assertEquals(Long.MAX_VALUE, creds.rdTokenExpiresAtMs)

            val okList = rd.getTorrents(limit = 5, page = 1, forceRefresh = true)
            assertEquals(1, okList.size)
            assertEquals("GOOD1", okList[0].id)
            assertEquals("Still zero OAuth refresh calls", 0, refreshCalls.get())
        }
    }

    @Test
    fun realDebrid_429RetryAfterBurstRecoversCleanly() = runBlocking {
        val hitCounter = AtomicInteger(0)

        ConcurrentMockHttpServer { _, path, _, _ ->
            if (path.startsWith("/rest/1.0/torrents")) {
                val hit = hitCounter.incrementAndGet()
                if (hit <= 8) {
                    MockHttpResponse(
                        code = 429,
                        body = """{"error":"too_many_requests","error_code":34}""",
                        headers = mapOf("Retry-After" to "1")
                    )
                } else {
                    MockHttpResponse(
                        code = 200,
                        body = """[{"id":"REC_$hit","filename":"Recovered.2025.2160p.mkv","hash":"ffff","bytes":4096,"status":"downloaded","progress":100,"links":["https://rd/rec"]}]"""
                    )
                }
            } else {
                MockHttpResponse(404, """{"error":"not_found"}""")
            }
        }.use { server ->
            val store = ThreadSafeCredentialStore().apply { setRdApiKey("RD_RATE_LIMIT_TEST_KEY") }
            val rd = RealDebridClient(
                keyStore = store,
                oauthBaseUrl = "${server.baseUrl}/oauth/v2",
                apiBaseUrl = "${server.baseUrl}/rest/1.0",
                httpClient = highConcurrencyHttpClient(),
                torrentsCacheTtlMs = 0L
            )

            val results = (1..8).map { page ->
                async(Dispatchers.IO) {
                    rd.getTorrents(limit = 5, page = page, forceRefresh = true)
                }
            }.awaitAll()

            assertEquals(8, results.size)
            assertTrue("All 8 burst requests must recover after 429 Retry-After", results.all { it.size == 1 && it[0].id.startsWith("REC_") })
            assertEquals("8 initial 429s + 8 recovered 200s", 16, hitCounter.get())
        }
    }

    // -------------------------------------------------------------------------
    // 2. LanConfigServer Concurrent Hammer Stress
    // -------------------------------------------------------------------------

    @Test
    fun lanConfigServer_30ConcurrentMixedHammerAndStopRebindStress() = runBlocking {
        val store = ThreadSafeCredentialStore(
            HubCredentials(
                rdAccessToken = "initial_oauth_token",
                rdRefreshToken = "initial_refresh",
                watchRegion = "US"
            )
        )
        val orderedMagnets = AtomicInteger(0)
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = store,
            port = 0,
            onOrderMagnet = { magnet, _ ->
                orderedMagnets.incrementAndGet()
                Result.success("Queued $magnet")
            }
        )
        server.start()
        val firstPort = server.boundPort
        try {
            // Verify GET /more renders the direct RD API key field & helper hint
            val homeHtml = httpRequest("GET", "http://127.0.0.1:$firstPort/more").second
            assertTrue("Expected direct RD key label", homeHtml.contains("Real-Debrid key"))
            assertTrue("Expected real-debrid.com/apitoken hint", homeHtml.contains("real-debrid.com/apitoken"))
            assertTrue("Expected rd_api_key input field", homeHtml.contains("""name="rd_api_key""""))

            // Launch 30 concurrent mixed requests
            val responses = (0 until 30).map { i ->
                async(Dispatchers.IO) {
                    when (i % 6) {
                        0 -> httpRequest("GET", "http://127.0.0.1:$firstPort/")
                        1 -> {
                            val encodedKey = URLEncoder.encode("RD_HAMMER_KEY_+!@#\$", "UTF-8")
                            val body = "revision=0&rd_api_key=$encodedKey&watch_region=AE&preferred_sub_lang=en&tv_supports_dv_present=1&tv_supports_dv=1"
                            httpRequest("POST", "http://127.0.0.1:$firstPort/save", body)
                        }
                        2 -> httpRequest("GET", "http://127.0.0.1:$firstPort/order?title=Dune+Part+Two&year=2024")
                        3 -> {
                            val mag = URLEncoder.encode("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567", "UTF-8")
                            httpRequest("POST", "http://127.0.0.1:$firstPort/order", "magnet=$mag&title_hint=Dune+2")
                        }
                        4 -> httpRequest("GET", "http://127.0.0.1:$firstPort/order?title=100%ZZ&year=%GG")
                        else -> httpRequest("GET", "http://127.0.0.1:$firstPort/nonexistent_$i")
                    }
                }
            }.awaitAll()

            assertEquals(30, responses.size)
            responses.forEachIndexed { i, (code, body) ->
                when (i % 6) {
                    0 -> assertEquals("GET / failed", 200, code)
                    1 -> assertEquals("POST /save failed", 200, code)
                    2 -> {
                        assertEquals("GET /order failed", 200, code)
                        assertTrue("Expected prefilled title", body.contains("Dune Part Two (2024)"))
                    }
                    3 -> assertEquals("POST /order failed", 200, code)
                    4 -> assertEquals("Malformed %ZZ should not crash", 200, code)
                    else -> assertEquals("Unknown path should return 404", 404, code)
                }
            }

            assertEquals("All 5 POST /order calls should invoke callback", 5, orderedMagnets.get())
            val afterHammer = store.getCredentials()
            assertEquals("RD_HAMMER_KEY_+!@#\$", afterHammer.rdAccessToken)
            assertNull("setRdApiKey clears rdRefreshToken", afterHammer.rdRefreshToken)
            assertEquals(Long.MAX_VALUE, afterHammer.rdTokenExpiresAtMs)
            assertEquals("AE", afterHammer.watchRegion)
            assertTrue(afterHammer.tvSupportsDolbyVision)

            // Verify blank rd_api_key on subsequent POST /save preserves existing RD token!
            val (preserveCode, _) = httpRequest(
                "POST",
                "http://127.0.0.1:$firstPort/save",
                "revision=0&rd_api_key=&watch_region=GB&tmdb_key=TMDB_NEW_KEY_42"
            )
            assertEquals(200, preserveCode)
            val afterBlankSave = store.getCredentials()
            assertEquals(
                "Blank rd_api_key MUST preserve existing RD token",
                "RD_HAMMER_KEY_+!@#\$",
                afterBlankSave.rdAccessToken
            )
            assertEquals("GB", afterBlankSave.watchRegion)
            assertEquals("TMDB_NEW_KEY_42", afterBlankSave.tmdbApiKey)

            // Stop and cleanly rebind
            server.stop()
            assertFalse(server.isRunning)
            server.start()
            assertTrue(server.isRunning)
            val (healthCode, healthBody) = httpRequest("GET", "http://127.0.0.1:${server.boundPort}/health")
            assertEquals(200, healthCode)
            assertTrue(healthBody.contains("ok"))
        } finally {
            server.stop()
        }
    }

    private fun httpRequest(method: String, urlStr: String, body: String? = null): Pair<Int, String> {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        conn.requestMethod = method
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to text
    }

    // -------------------------------------------------------------------------
    // 3. StreamRanker & ReleaseFilenameParser 1,000-Item Fuzz & Latency Stress
    // -------------------------------------------------------------------------

    @Test
    fun streamRankerAndFilenameParser_1000ItemFuzzAndLatencyUnder1000ms() {
        val templates = listOf(
            "2001.A.Space.Odyssey.1968.2160p.UHD.BluRay.REMUX.HDR10+.TrueHD.Atmos.mkv",
            "1917.2019.2160p.UHD.BluRay.HDR10+.DDP5.1.Atmos.x265.mkv",
            "Blade.Runner.2049.2017.2160p.UHD.BluRay.DV.HDR10.TrueHD.Atmos.mkv",
            "Dune.Part.Two.2024.2160p.HDCAM.x264.AAC.mkv",
            "Blockbuster.2025.1080p.TS.TeleSync.Line.Audio.mkv",
            "New.Release.2025.720p.CAM.XviD-GRP.avi",
            "Oscar.Movie.2025.1080p.SCREENER.DVDScr.x264.mkv",
            "Avatar.2025.2160p.WEB-DL.DV.Profile.5.DDP5.1.Atmos.H.265.mkv",
            "Interstellar.2014.2160p.UHD.BluRay.REMUX.DV.Profile.7.HDR10.TrueHD.Atmos.mkv",
            "Severance.S02E05.2160p.ATVP.WEB-DL.DV.Profile.8.HDR10+.DDP5.1.Atmos.mkv",
            "Breaking.Bad.Season.1.COMPLETE.1080p.BluRay.DTS-HD.MA.x264",
            "Фильм.2024.2160p.HDR10.RUS.mkv",
            "千と千尋の神隠し.Spirited.Away.2001.1080p.BluRay.FLAC.mkv",
            "   ",
            "////weird...___...---((([[]]))).mkv",
            "NoYearNoTechJustAPlainFilename",
            "Show.Name.3x12.720p.HDTV.DD5.1.x264.mkv",
            "Movie.2024.480p.DVDRip.TC.Telecine.mkv"
        )

        val streams = ArrayList<ScraperStream>(1000)
        val rawFilenames = ArrayList<String>(1000)
        var expectedCamCount = 0

        for (i in 0 until 1000) {
            val fn = templates[i % templates.size]
            rawFilenames += fn
            val parsed = parseReleaseFilename(fn)
            if (StreamRanker.isLowQualityCam(fn)) expectedCamCount++

            streams += ScraperStream(
                infoHash = String.format("%040x", i + 1),
                title = fn,
                filename = fn,
                sizeBytes = (1L + (i % 60)) * 1024L * 1024L * 1024L,
                resolution = parsed.resolution,
                hdrTag = parsed.hdrTag,
                audioTag = parsed.audioTag,
                languages = if (fn.contains("RUS")) listOf("ru") else listOf("en"),
                source = "StressSource",
                seeders = (i * 7) % 500
            )
        }

        // Verify iconic year-in-title parses
        val p2001 = parseReleaseFilename(templates[0])
        assertEquals("2001 A Space Odyssey", p2001.title)
        assertEquals(1968, p2001.year)
        assertEquals("2160p", p2001.resolution)
        assertEquals("HDR10+", p2001.hdrTag)
        assertEquals("TrueHD Atmos", p2001.audioTag)

        val p1917 = parseReleaseFilename(templates[1])
        assertEquals("1917", p1917.title)
        assertEquals(2019, p1917.year)

        val p2049 = parseReleaseFilename(templates[2])
        assertEquals("Blade Runner 2049", p2049.title)
        assertEquals(2017, p2049.year)
        assertEquals("HDR+DV", p2049.hdrTag)

        val startNs = System.nanoTime()
        val parsedAll = rawFilenames.map { parseReleaseFilename(it) }
        val rankedAll = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = false, tvSupportsHdr10Plus = true)
        val rankedNoCam = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = true, tvSupportsHdr10Plus = true)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals(1000, parsedAll.size)
        assertEquals(1000, rankedAll.size)
        assertEquals(expectedCamCount, rankedAll.count { it.isCam })
        assertEquals(1000 - expectedCamCount, rankedNoCam.size)
        assertTrue("No CAM streams may survive hideCamStreams=true", rankedNoCam.none { it.isCam })
        assertTrue("Top ranked stream on Samsung profile must be 4K HDR10+", rankedNoCam.first().stream.hdrTag == "HDR10+")
        assertTrue(
            "1,000-item parse + rank took ${elapsedMs}ms (must be < 1000ms)",
            elapsedMs < 1000L
        )
    }

    // -------------------------------------------------------------------------
    // 4. WatchProgressStore Atomic Persistence Stress
    // -------------------------------------------------------------------------

    @Test
    fun watchProgressStore_100RapidInterleavedCoroutineWritesAndReadsZeroCorruption() = runBlocking {
        val tempDir = Files.createTempDirectory("gp_stress_store").toFile()
        try {
            val storageFile = File(tempDir, "hub_watch_progress.json")
            val store = WatchProgressStore(storageFile)

            // 100 concurrent interleaved writers + readers across IO dispatcher
            val jobs = (1..100).map { i ->
                async(Dispatchers.IO) {
                    val movieId = 1000 + (i % 25)
                    store.upsertProgress(
                        WatchProgressEntry(
                            tmdbId = movieId,
                            mediaType = "movie",
                            title = "Stress Movie \"#$movieId\" \\ Café",
                            positionMs = (i * 5_000L) + 600_000L,
                            durationMs = 7_200_000L,
                            updatedAtMs = 1_000_000L + i
                        )
                    )
                    store.addToWatchlist(
                        WatchlistItem(
                            tmdbId = movieId,
                            mediaType = "movie",
                            title = "Watchlist #$movieId",
                            year = "2025",
                            addedAt = 2_000_000L + i
                        )
                    )
                    store.addRadarItem(
                        QualityRadarItem(
                            tmdbId = movieId,
                            mediaType = "movie",
                            title = "Radar #$movieId",
                            year = 2025,
                            targetQuality = if (i % 2 == 0) RadarTargetQuality.FOUR_K else RadarTargetQuality.HD_1080P,
                            addedAt = 3_000_000L + i
                        )
                    )
                    if (i % 4 == 0) {
                        store.updateRadarStatus(movieId, "movie", isReady = true, foundBadge = "4K HDR10+", checkedAt = 4_000_000L + i)
                    }
                    store.saveShowTrackPreference(
                        ShowTrackPreference(
                            tmdbId = movieId,
                            audioLang = if (i % 2 == 0) "ja" else "en",
                            subtitleLang = "en",
                            subtitlesOff = (i % 5 == 0)
                        )
                    )

                    // Interleaved reads
                    val cw = store.getContinueWatching(limit = 50)
                    val wl = store.getWatchlist()
                    val radar = store.getRadarItems()
                    val pref = store.getShowTrackPreference(movieId)
                    assertTrue(cw.isNotEmpty())
                    assertTrue(wl.isNotEmpty())
                    assertTrue(radar.isNotEmpty())
                    assertNotNull(pref)
                }
            }
            jobs.awaitAll()

            // Reload completely fresh store from disk to verify zero JSON corruption & exact cardinality
            val reloaded = WatchProgressStore(storageFile)
            assertEquals("Exactly 25 unique movies in progress", 25, reloaded.getAllEntries().size)
            assertEquals("Exactly 25 unique movies in continue watching", 25, reloaded.getContinueWatching(limit = 50).size)
            assertEquals("Exactly 25 unique movies in watchlist", 25, reloaded.getWatchlist().size)
            assertEquals("Exactly 25 unique movies in quality radar", 25, reloaded.getRadarItems().size)
            for (id in 1000 until 1025) {
                assertNotNull("Missing track pref for $id", reloaded.getShowTrackPreference(id))
                assertTrue("Missing watchlist entry for $id", reloaded.isInWatchlist(id, "movie"))
                assertTrue("Missing radar entry for $id", reloaded.isOnRadar(id, "movie"))
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 5. RebufferTracker & Skip-Intro Boundary Stress
    // -------------------------------------------------------------------------

    @Test
    fun rebufferTrackerAndSkipIntro_500RapidAlternatingEventsBoundaryStress() {
        val tracker = RebufferTracker(windowMs = 60_000L, threshold = 3)
        var now = 10_000L
        tracker.recordPlaybackStart(now)

        // 500 alternating events: seek + immediate rebuffer inside 5s grace window must NEVER trigger
        for (i in 0 until 500) {
            when (i % 3) {
                0 -> {
                    now += 1_000L
                    tracker.recordUserSeek(now)
                }
                1 -> {
                    now += 2_000L // within 5,000ms grace of seek
                    assertFalse(
                        "Rebuffer inside 5s seek grace window must not trigger at iter $i",
                        tracker.recordRebuffer(now)
                    )
                }
                else -> {
                    now += 5_000L
                    tracker.recordPlaybackStart(now)
                }
            }
        }

        // Now verify exact threshold outside grace window
        tracker.reset()
        tracker.recordPlaybackStart(100_000L)
        assertFalse("Grace boundary at +5000ms inclusive is ignored", tracker.recordRebuffer(105_000L))
        assertFalse("1st counted rebuffer", tracker.recordRebuffer(105_001L))
        assertFalse("2nd counted rebuffer", tracker.recordRebuffer(120_000L))
        assertTrue("3rd counted rebuffer inside 60s window MUST trigger", tracker.recordRebuffer(165_000L))

        // Slide past 60s window so the first rebuffer expires
        assertFalse("Window expiry drops count below threshold after reset + 2", run {
            tracker.reset()
            tracker.recordRebuffer(200_000L)
            tracker.recordRebuffer(210_000L)
            // At 270_001L, 200_000L is expired -> only 210_000L + 270_001L = 2 (< 3)
            tracker.recordRebuffer(270_001L)
        })

        // Skip-Intro boundary stress across 500 evaluations
        val chapters = listOf(
            MediaChapter(index = 0, title = "Cold Open", timeSec = 0.0),
            MediaChapter(index = 1, title = "Previously On", timeSec = 60.0),     // 60s..90s (30s Recap)
            MediaChapter(index = 2, title = "Opening Credits", timeSec = 90.0),   // 90s..180s (90s Intro)
            MediaChapter(index = 3, title = "Intro", timeSec = 180.0),            // 180s..190s (10s -> too short, < 15s)
            MediaChapter(index = 4, title = "Main Titles", timeSec = 190.0),      // 190s..450s (260s -> too long, > 210s)
            MediaChapter(index = 5, title = "Act I", timeSec = 450.0)
        )
        val external = listOf(
            SkippableSegment(
                chapterIndex = -1,
                title = "IntroDB Intro",
                kind = SkipSegmentKind.INTRO,
                startMs = 500_000L,
                endMs = 545_000L
            )
        )

        // Exact boundary checks
        assertNull(findActiveSkipSegment(chapters, -1L, 3_600_000L, external))
        assertNull(findActiveSkipSegment(chapters, 59_999L, 3_600_000L, external))
        assertEquals(SkipSegmentKind.RECAP, findActiveSkipSegment(chapters, 60_000L, 3_600_000L, external)?.kind)
        assertEquals(SkipSegmentKind.RECAP, findActiveSkipSegment(chapters, 88_000L, 3_600_000L, external)?.kind)
        assertNull("Within 2s end margin of recap", findActiveSkipSegment(chapters, 88_001L, 3_600_000L, external))
        assertEquals(SkipSegmentKind.INTRO, findActiveSkipSegment(chapters, 90_000L, 3_600_000L, external)?.kind)
        assertEquals(SkipSegmentKind.INTRO, findActiveSkipSegment(chapters, 178_000L, 3_600_000L, external)?.kind)
        assertNull("Within 2s end margin of intro", findActiveSkipSegment(chapters, 178_001L, 3_600_000L, external))
        assertNull("Chapter < 15s ignored", findActiveSkipSegment(chapters, 182_000L, 3_600_000L, external))
        assertNull("Chapter > 210s ignored", findActiveSkipSegment(chapters, 220_000L, 3_600_000L, external))
        assertEquals("IntroDB fallback active", "IntroDB Intro", findActiveSkipSegment(chapters, 520_000L, 3_600_000L, external)?.title)
        assertNull("IntroDB 2s end margin", findActiveSkipSegment(chapters, 543_001L, 3_600_000L, external))

        // 500 rapid position sweeps
        for (step in 0 until 500) {
            val posMs = step * 1_200L
            val seg = findActiveSkipSegment(chapters, posMs, 3_600_000L, external)
            if (seg != null) {
                assertTrue(posMs in seg.startMs..(seg.endMs - 2_000L))
            }
        }
    }
}
