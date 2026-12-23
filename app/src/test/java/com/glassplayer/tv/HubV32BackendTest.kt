package com.glassplayer.tv

import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.IntroDbClient
import com.glassplayer.tv.hub.data.IntroSegment
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.SubtitleDownloadClient
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.formatStreamHeadline
import com.glassplayer.tv.hub.data.parseReleaseFilename
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.SceneCandidate
import com.glassplayer.tv.hub.voice.SceneJumpResolver
import com.glassplayer.tv.hub.voice.SceneMatcherClient
import com.glassplayer.tv.hub.voice.SceneSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HubV32BackendTest {

    private class FakeCredentialStore(
        initial: HubCredentials = HubCredentials(rdAccessToken = "test_rd_token")
    ) : CredentialStore {
        @Volatile
        private var creds = initial

        override fun getCredentials(): HubCredentials = creds

        override fun saveRdClientCreds(clientId: String, clientSecret: String) {
            creds = creds.copy(rdClientId = clientId, rdClientSecret = clientSecret)
        }

        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {
            creds = creds.copy(rdAccessToken = accessToken, rdRefreshToken = refreshToken)
        }

        override fun updateFromLanConfig(
            openAiKey: String?,
            tmdbKey: String?,
            subdlKey: String?,
            openSubtitlesKey: String?,
            scraperUrls: List<String>?,
            watchRegion: String?
        ) {
            var next = creds
            if (!openAiKey.isNullOrBlank()) next = next.copy(openAiApiKey = openAiKey.trim())
            if (!tmdbKey.isNullOrBlank()) next = next.copy(tmdbApiKey = tmdbKey.trim())
            if (!subdlKey.isNullOrBlank()) next = next.copy(subdlApiKey = subdlKey.trim())
            if (!openSubtitlesKey.isNullOrBlank()) next = next.copy(openSubtitlesApiKey = openSubtitlesKey.trim())
            if (!scraperUrls.isNullOrEmpty()) next = next.copy(scraperBaseUrls = scraperUrls)
            if (!watchRegion.isNullOrBlank()) next = next.copy(watchRegion = watchRegion.trim().uppercase())
            creds = next
        }

        override fun updateExtendedLanConfig(
            traktClientId: String?,
            traktClientSecret: String?,
            preferredSubtitleLang: String?,
            tvSupportsDolbyVision: Boolean?
        ) {
            var next = creds
            if (!traktClientId.isNullOrBlank()) next = next.copy(traktClientId = traktClientId.trim())
            if (!traktClientSecret.isNullOrBlank()) next = next.copy(traktClientSecret = traktClientSecret.trim())
            if (!preferredSubtitleLang.isNullOrBlank()) next = next.copy(preferredSubtitleLang = preferredSubtitleLang.trim().lowercase())
            if (tvSupportsDolbyVision != null) next = next.copy(tvSupportsDolbyVision = tvSupportsDolbyVision)
            creds = next
        }
    }

    private data class MockResponse(
        val code: Int = 200,
        val contentType: String = "application/json",
        val body: ByteArray
    ) {
        constructor(code: Int = 200, json: String) : this(
            code = code,
            contentType = "application/json",
            body = json.toByteArray(StandardCharsets.UTF_8)
        )
    }

    /** Lightweight local HTTP server for deterministic unit tests without external mock deps. */
    private class LocalMockServer(
        private val handler: (method: String, path: String, body: String) -> MockResponse
    ) : AutoCloseable {
        private val server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        private val running = AtomicBoolean(true)
        val baseUrl: String = "http://127.0.0.1:${server.localPort}"

        private val thread = Thread {
            while (running.get()) {
                val sock = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread {
                    sock.use { client ->
                        runCatching {
                            client.soTimeout = 5000
                            val input = BufferedInputStream(client.getInputStream())
                            val reqLine = readHttpLine(input) ?: return@use
                            val parts = reqLine.split(' ')
                            if (parts.size < 2) return@use
                            val method = parts[0]
                            val path = parts[1]
                            var contentLength = 0
                            while (true) {
                                val line = readHttpLine(input) ?: break
                                if (line.isEmpty()) break
                                if (line.lowercase().startsWith("content-length:")) {
                                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                                }
                            }
                            val bodyBytes = ByteArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = input.read(bodyBytes, read, contentLength - read)
                                if (n <= 0) break
                                read += n
                            }
                            val reqBody = String(bodyBytes, 0, read, StandardCharsets.UTF_8)
                            val resp = handler(method, path, reqBody)
                            val statusText = when (resp.code) {
                                200 -> "OK"
                                204 -> "No Content"
                                404 -> "Not Found"
                                else -> "Error"
                            }
                            val header = buildString {
                                append("HTTP/1.1 ").append(resp.code).append(' ').append(statusText).append("\r\n")
                                append("Content-Type: ").append(resp.contentType).append("\r\n")
                                append("Content-Length: ").append(resp.body.size).append("\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            val out = client.getOutputStream()
                            out.write(header.toByteArray(StandardCharsets.US_ASCII))
                            out.write(resp.body)
                            out.flush()
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
        }

        private fun readHttpLine(input: BufferedInputStream): String? {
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
    }

    // -------------------------------------------------------------------------
    // 1. ReleaseFilenameParser & formatStreamHeadline
    // -------------------------------------------------------------------------

    @Test
    fun parseReleaseFilename_handlesLeadingYearTitlesAndSeries() {
        val odyssey = parseReleaseFilename("/Movies/2001.A.Space.Odyssey.1968.2160p.UHD.BluRay.HDR10+.TrueHD.Atmos.mkv")
        assertEquals("2001 A Space Odyssey", odyssey.title)
        assertEquals(1968, odyssey.year)
        assertNull(odyssey.season)
        assertNull(odyssey.episode)
        assertEquals("2160p", odyssey.resolution)
        assertEquals("HDR10+", odyssey.hdrTag)
        assertEquals("TrueHD Atmos", odyssey.audioTag)
        assertEquals("BluRay", odyssey.sourceTag)

        val war = parseReleaseFilename("1917.2019.2160p.REMUX.HDR10.mkv")
        assertEquals("1917", war.title)
        assertEquals(2019, war.year)
        assertEquals("2160p", war.resolution)
        assertEquals("HDR10", war.hdrTag)
        assertEquals("REMUX", war.sourceTag)

        val severance = parseReleaseFilename("Severance.S02E05.2160p.WEB-DL.DDP5.1.Atmos.mkv")
        assertEquals("Severance", severance.title)
        assertNull(severance.year)
        assertEquals(2, severance.season)
        assertEquals(5, severance.episode)
        assertEquals("2160p", severance.resolution)
        assertEquals("WEB-DL", severance.sourceTag)
        assertEquals("DDP5.1 Atmos", severance.audioTag)
    }

    @Test
    fun formatStreamHeadline_producesHumanReadableSamsungAndDvCopy() {
        val hdr10Plus = StreamRanker.scoreStream(
            ScraperStream(
                infoHash = "1111111111111111111111111111111111111111",
                title = "Dune.Part.Two.2024.2160p.HDR10+.Atmos",
                sizeBytes = 24L * 1024L * 1024L * 1024L,
                resolution = "2160p",
                hdrTag = "HDR10+",
                audioTag = "Atmos",
                source = "Torrentio"
            ),
            tvSupportsDolbyVision = false,
            tvSupportsHdr10Plus = true
        )
        val (primary, secondary) = formatStreamHeadline(hdr10Plus, false, com.glassplayer.tv.hub.data.DeviceCaps(hdrTypes = setOf(4)))
        assertTrue(primary.contains("4K HDR10+"))
        assertTrue(primary.contains("Best for this TV"))
        assertTrue(secondary.contains("24.0 GB"))
        assertTrue(secondary.contains("Atmos"))
        assertTrue(secondary.contains("Torrentio"))

        val dvOnly = StreamRanker.scoreStream(
            ScraperStream(
                infoHash = "2222222222222222222222222222222222222222",
                title = "Movie.2024.2160p.DV",
                resolution = "2160p",
                hdrTag = "DV",
                source = "MediaFusion"
            ),
            tvSupportsDolbyVision = false
        )
        val (dvPrimarySamsung, _) = formatStreamHeadline(dvOnly, tvSupportsDv = false)
        assertTrue(dvPrimarySamsung.contains("DV Only"))
        assertTrue(dvPrimarySamsung.contains("on this TV"))
    }

    // -------------------------------------------------------------------------
    // 2. IntroDbClient (mock HTTP + 404 negative cache)
    // -------------------------------------------------------------------------

    @Test
    fun introDbClient_parsesMsAndSecAndNegativeCaches404() = runBlocking {
        val requestCount = AtomicInteger(0)
        LocalMockServer { _, path, _ ->
            requestCount.incrementAndGet()
            when {
                path.contains("imdb_id=tt11280740") && path.contains("season=1") && path.contains("episode=1") ->
                    MockResponse(200, """{"start_ms":12500,"end_ms":98000}""")
                path.contains("imdb_id=tt11280740") && path.contains("season=1") && path.contains("episode=2") ->
                    MockResponse(200, """{"start_sec":15.5,"end_sec":85.0}""")
                else ->
                    MockResponse(404, """{"error":"not found"}""")
            }
        }.use { server ->
            val client = IntroDbClient(baseUrl = server.baseUrl)

            val seg1 = client.getIntroSegment("tt11280740", 1, 1)
            assertEquals(IntroSegment(12_500L, 98_000L), seg1)
            assertEquals(1, requestCount.get())

            // Cached hit -> 0 extra requests
            val seg1Cached = client.getIntroSegment("tt11280740", 1, 1)
            assertEquals(seg1, seg1Cached)
            assertEquals(1, requestCount.get())

            // Seconds format
            val seg2 = client.getIntroSegment("tt11280740", 1, 2)
            assertEquals(IntroSegment(15_500L, 85_000L), seg2)
            assertEquals(2, requestCount.get())

            // 404 negative cache
            val missing1 = client.getIntroSegment("tt9999999", 2, 9)
            assertNull(missing1)
            assertEquals(3, requestCount.get())

            val missing2 = client.getIntroSegment("tt9999999", 2, 9)
            assertNull(missing2)
            assertEquals(3, requestCount.get())
        }
    }

    // -------------------------------------------------------------------------
    // 3. SceneJumpResolver per-episode cache isolation
    // -------------------------------------------------------------------------

    @Test
    fun sceneJumpResolver_isolatesCachePerEpisode() = runBlocking {
        val tempDir = Files.createTempDirectory("scene_jump_v32").toFile()
        try {
            val capturedTranscripts = CopyOnWriteArrayList<String>()
            val matcher = object : SceneMatcherClient {
                override suspend fun matchSceneFromChapters(
                    movieTitle: String,
                    year: Int?,
                    sceneQuery: String,
                    chapters: List<MediaChapter>
                ): List<SceneCandidate> = emptyList()

                override suspend fun matchSceneFromTranscript(
                    movieTitle: String,
                    year: Int?,
                    sceneQuery: String,
                    compactTranscript: String,
                    durationSec: Double
                ): List<SceneCandidate> {
                    capturedTranscripts += compactTranscript
                    val ts = if (compactTranscript.contains("waffle party")) 120.0 else 45.0
                    return listOf(SceneCandidate("Match", ts, 0.9, SceneSource.SUBTITLE))
                }

                override suspend fun estimateSceneFromStructure(
                    movieTitle: String,
                    year: Int?,
                    sceneQuery: String,
                    durationSec: Double
                ): List<SceneCandidate> = emptyList()
            }

            val resolver = SceneJumpResolver(matcherClient = matcher, cacheDir = tempDir)

            val srtEp1 = """
                1
                00:00:40,000 --> 00:00:48,000
                Who are you? Welcome to Lumon.

                2
                00:49:55,000 --> 00:50:00,000
                End of episode one.
            """.trimIndent()

            val srtEp5 = """
                1
                00:01:55,000 --> 00:02:05,000
                Time for the waffle party in the MDR wing.

                2
                00:49:55,000 --> 00:50:00,000
                End of episode five.
            """.trimIndent()

            val ep1Hits = resolver.resolve(
                movieTitle = "Severance",
                year = 2022,
                tmdbId = 95396,
                sceneQuery = "opening scene",
                durationMs = 3_000_000L,
                srtProvider = { srtEp1 },
                season = 1,
                episode = 1
            )
            assertEquals(40.0, ep1Hits.first().timestampSec, 0.5)

            val ep5Hits = resolver.resolve(
                movieTitle = "Severance",
                year = 2022,
                tmdbId = 95396,
                sceneQuery = "waffle party",
                durationMs = 3_000_000L,
                srtProvider = { srtEp5 },
                season = 1,
                episode = 5
            )
            assertEquals(115.0, ep5Hits.first().timestampSec, 0.5)

            assertTrue(File(tempDir, "scene_transcript_95396_s1e1.txt").isFile)
            assertTrue(File(tempDir, "scene_transcript_95396_s1e5.txt").isFile)
            assertTrue(capturedTranscripts[0].contains("Welcome to Lumon"))
            assertTrue(capturedTranscripts[1].contains("waffle party"))
            assertFalse(capturedTranscripts[1].contains("Welcome to Lumon"))

            // Verify ActiveMovieContext carries season & episode
            val ctx = ActiveMovieContext(
                title = "Severance",
                tmdbId = 95396,
                mediaType = MediaKind.TV,
                season = 1,
                episode = 5
            )
            assertEquals(1, ctx.season)
            assertEquals(5, ctx.episode)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 4. RealDebridClient: forceRefresh, selectFiles invalidation & slow orderMagnet
    // -------------------------------------------------------------------------

    @Test
    fun realDebridClient_forceRefreshAndSlowMagnetConversion() = runBlocking {
        val torrentsHits = AtomicInteger(0)
        val infoPolls = AtomicInteger(0)
        val selectFilesCalled = AtomicBoolean(false)

        LocalMockServer { method, path, _ ->
            when {
                method == "GET" && path.startsWith("/torrents?") -> {
                    val count = torrentsHits.incrementAndGet()
                    MockResponse(
                        200,
                        """[{"id":"t$count","filename":"Movie.$count.mkv","hash":"aaaa","bytes":1000,"status":"downloaded","progress":100,"links":[]}]"""
                    )
                }
                method == "POST" && path == "/torrents/addMagnet" ->
                    MockResponse(200, """{"id":"slow_t1","uri":"https://api.real-debrid.com/rest/1.0/torrents/info/slow_t1"}""")
                method == "GET" && path == "/torrents/info/slow_t1" -> {
                    val poll = infoPolls.incrementAndGet()
                    when {
                        poll <= 6 -> MockResponse(
                            200,
                            """{"id":"slow_t1","filename":"Slow.Movie.mkv","hash":"bbbb","bytes":0,"status":"magnet_conversion","progress":0,"files":[],"links":[]}"""
                        )
                        !selectFilesCalled.get() -> MockResponse(
                            200,
                            """{"id":"slow_t1","filename":"Slow.Movie.mkv","hash":"bbbb","bytes":5000,"status":"waiting_files_selection","progress":0,"files":[{"id":1,"path":"/Slow.Movie.2024.2160p.mkv","bytes":5000,"selected":0}],"links":[]}"""
                        )
                        else -> MockResponse(
                            200,
                            """{"id":"slow_t1","filename":"Slow.Movie.mkv","hash":"bbbb","bytes":5000,"status":"downloading","progress":12,"files":[{"id":1,"path":"/Slow.Movie.2024.2160p.mkv","bytes":5000,"selected":1}],"links":[]}"""
                        )
                    }
                }
                method == "POST" && path == "/torrents/selectFiles/slow_t1" -> {
                    selectFilesCalled.set(true)
                    MockResponse(204, "")
                }
                else -> MockResponse(404, """{"error":"unknown"}""")
            }
        }.use { server ->
            val rd = RealDebridClient(
                keyStore = FakeCredentialStore(),
                apiBaseUrl = server.baseUrl,
                torrentsCacheTtlMs = 30_000L,
                magnetPollDelayMs = 1L
            )

            // 1. Cached getTorrents vs forceRefresh = true
            val first = rd.getTorrents()
            val cached = rd.getTorrents()
            assertEquals("t1", first.first().id)
            assertEquals("t1", cached.first().id)
            assertEquals(1, torrentsHits.get())

            val refreshed = rd.getTorrents(forceRefresh = true)
            assertEquals("t2", refreshed.first().id)
            assertEquals(2, torrentsHits.get())

            // 2. selectFiles() invalidates torrents cache
            rd.selectFiles("slow_t1", listOf(1))
            val afterSelect = rd.getTorrents(forceRefresh = false)
            assertEquals("t3", afterSelect.first().id)
            assertEquals(3, torrentsHits.get())

            // 3. orderMagnet() waits through 6 magnet_conversion polls (> old 4-poll cap) and calls selectFiles
            selectFilesCalled.set(false)
            infoPolls.set(0)
            val ordered = rd.orderMagnet("A1B2C3D4E5F60718293A4B5C6D7E8F9012345678")
            assertTrue(ordered.isSuccess)
            assertTrue(selectFilesCalled.get())
            assertEquals("downloading", ordered.getOrThrow().status)
            assertTrue(infoPolls.get() >= 7)
        }
    }

    // -------------------------------------------------------------------------
    // 5. LanConfigServer malformed % escape handling
    // -------------------------------------------------------------------------

    @Test
    fun lanConfigServer_handlesMalformedPercentEscapesGracefully() {
        val parsed = LanConfigServer.parseFormUrlEncoded("magnet=magnet:?xt=urn:btih:abc%ZZ&title_hint=100%25+Ready%2")
        assertEquals("magnet:?xt=urn:btih:abc%ZZ", parsed["magnet"])
        assertEquals("100%25+Ready%2", parsed["title_hint"])

        val receivedMagnet = CopyOnWriteArrayList<String>()
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = FakeCredentialStore(),
            port = 0,
            onOrderMagnet = { magnet, _ ->
                receivedMagnet += magnet
                Result.success("Queued")
            }
        )
        server.start()
        try {
            val url = URL("http://127.0.0.1:${server.boundPort}/order")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            conn.outputStream.use { os ->
                os.write("magnet=magnet:?xt=urn:btih:deadbeef%ZZ".toByteArray(StandardCharsets.UTF_8))
            }
            assertEquals(200, conn.responseCode)
            assertEquals("magnet:?xt=urn:btih:deadbeef%ZZ", receivedMagnet.single())
            conn.disconnect()

            // Malformed request line should return HTTP 400 rather than resetting socket silently
            Socket("127.0.0.1", server.boundPort).use { sock ->
                sock.soTimeout = 3000
                sock.getOutputStream().write("BADREQUEST\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                sock.getOutputStream().flush()
                val respText = sock.getInputStream().bufferedReader().readLine()
                assertNotNull(respText)
                assertTrue(respText.contains("400"))
            }
        } finally {
            server.stop()
        }
    }

    // -------------------------------------------------------------------------
    // 6. TMDB Cast/Director, Trailer Key & Person Credits
    // -------------------------------------------------------------------------

    @Test
    fun tmdbClient_parsesCreditsVideosAndPersonCredits() = runBlocking {
        LocalMockServer { _, path, _ ->
            when {
                path.startsWith("/movie/693134") -> MockResponse(
                    200,
                    """
                    {
                      "id": 693134,
                      "title": "Dune: Part Two",
                      "release_date": "2024-02-27",
                      "runtime": 166,
                      "vote_average": 8.3,
                      "external_ids": {"imdb_id": "tt15239678"},
                      "credits": {
                        "cast": [
                          {"id": 2, "name": "Zendaya", "character": "Chani", "order": 1, "profile_path": "/zendaya.jpg"},
                          {"id": 1, "name": "Timothee Chalamet", "character": "Paul Atreides", "order": 0, "profile_path": "/tim.jpg"}
                        ],
                        "crew": [
                          {"id": 137427, "name": "Denis Villeneuve", "job": "Director"},
                          {"id": 999, "name": "Hans Zimmer", "job": "Original Music Composer"}
                        ]
                      },
                      "videos": {
                        "results": [
                          {"site": "YouTube", "type": "Teaser", "official": true, "key": "teaserKey"},
                          {"site": "YouTube", "type": "Trailer", "official": false, "key": "fanTrailer"},
                          {"site": "YouTube", "type": "Trailer", "official": true, "key": "Way9Dexny3w"}
                        ]
                      }
                    }
                    """.trimIndent()
                )
                path.startsWith("/person/1/combined_credits") -> MockResponse(
                    200,
                    """
                    {
                      "cast": [
                        {"id": 693134, "media_type": "movie", "title": "Dune: Part Two", "release_date": "2024-02-27", "popularity": 95.0, "vote_count": 4000, "vote_average": 8.3},
                        {"id": 438631, "media_type": "movie", "title": "Dune", "release_date": "2021-09-15", "popularity": 75.0, "vote_count": 9000, "vote_average": 7.8}
                      ],
                      "crew": [
                        {"id": 693134, "media_type": "movie", "title": "Dune: Part Two", "job": "Director", "popularity": 95.0, "vote_count": 4000},
                        {"id": 500, "media_type": "movie", "title": "Producer Only", "job": "Producer", "popularity": 999.0, "vote_count": 100}
                      ]
                    }
                    """.trimIndent()
                )
                else -> MockResponse(404, "{}")
            }
        }.use { server ->
            val tmdb = TmdbClient(apiKeyProvider = { "test_tmdb_key" }, baseUrl = server.baseUrl)
            val details = tmdb.movieDetails(693134)
            assertEquals("Denis Villeneuve", details.director)
            assertEquals("Way9Dexny3w", details.trailerYoutubeKey)
            assertEquals(2, details.cast.size)
            assertEquals("Timothee Chalamet", details.cast[0].name)
            assertEquals("https://image.tmdb.org/t/p/w185/tim.jpg", details.cast[0].profileUrl())
            assertEquals("Zendaya", details.cast[1].name)

            val credits = tmdb.getPersonCredits(1)
            assertEquals(2, credits.size)
            assertEquals("Dune: Part Two", credits[0].title)
            assertEquals("Dune", credits[1].title)
        }
    }

    // -------------------------------------------------------------------------
    // 7. SubtitleDownloadClient: searchSubtitlesList & per-candidate cache key
    // -------------------------------------------------------------------------

    @Test
    fun subtitleDownloadClient_searchListAndUniqueCandidateCacheFiles() = runBlocking {
        val tempDir = Files.createTempDirectory("sub_v32").toFile()
        try {
            fun makeZip(srtContent: String): ByteArray {
                val bos = ByteArrayOutputStream()
                ZipOutputStream(bos).use { zos ->
                    zos.putNextEntry(ZipEntry("sub.srt"))
                    zos.write(srtContent.toByteArray(StandardCharsets.UTF_8))
                    zos.closeEntry()
                }
                return bos.toByteArray()
            }

            val zipA = makeZip("1\n00:00:01,000 --> 00:00:04,000\nSubtitle candidate A with plenty of text to exceed sixty four bytes!\n")
            val zipB = makeZip("1\n00:00:01,000 --> 00:00:04,000\nSubtitle candidate B with completely different dialogue exceeding sixty four bytes!\n")

            LocalMockServer { _, path, _ ->
                when {
                    path.startsWith("/subdl?") -> MockResponse(
                        200,
                        """
                        {
                          "status": true,
                          "subtitles": [
                            {"sd_id": "101", "lang": "EN", "release_name": "Release.HI", "url": "/dl/a.zip", "hi": true, "rating": 9.5},
                            {"sd_id": "102", "lang": "EN", "release_name": "Release.Clean", "url": "/dl/b.zip", "hi": false, "rating": 8.0}
                          ]
                        }
                        """.trimIndent()
                    )
                    path == "/dl/a.zip" -> MockResponse(200, "application/zip", zipA)
                    path == "/dl/b.zip" -> MockResponse(200, "application/zip", zipB)
                    path.startsWith("/os/subtitles?") -> MockResponse(
                        200,
                        """
                        {
                          "data": [
                            {
                              "attributes": {
                                "language": "en",
                                "release": "OS.Backup.Release",
                                "hearing_impaired": false,
                                "ratings": 7.5,
                                "files": [{"file_id": 555, "file_name": "backup.srt"}]
                              }
                            }
                          ]
                        }
                        """.trimIndent()
                    )
                    else -> MockResponse(404, "{}")
                }
            }.use { server ->
                val client = SubtitleDownloadClient(
                    cacheDir = tempDir,
                    subdlApiKeyProvider = { "subdl_key" },
                    openSubtitlesApiKeyProvider = { "os_key" },
                    subdlApiBaseUrl = "${server.baseUrl}/subdl",
                    subdlDlBaseUrl = server.baseUrl,
                    osApiBaseUrl = "${server.baseUrl}/os"
                )

                val list = client.searchSubtitlesList(
                    imdbId = "tt15239678",
                    title = "Dune: Part Two",
                    year = 2024,
                    limit = 5
                )
                assertEquals(3, list.size)
                // Non-HI SubDL ranked first, then HI SubDL, topped up with OpenSubtitles
                assertEquals("102", list[0].id)
                assertFalse(list[0].isHearingImpaired)
                assertEquals("101", list[1].id)
                assertTrue(list[1].isHearingImpaired)
                assertEquals("OpenSubtitles", list[2].source)

                // Downloading two candidates of the SAME language must produce distinct files
                val file1 = client.downloadCandidate(list[0], cacheKey = "tt15239678")
                val file2 = client.downloadCandidate(list[1], cacheKey = "tt15239678")
                assertNotNull(file1)
                assertNotNull(file2)
                assertNotEquals(file1!!.name, file2!!.name)
                assertTrue(file1.readText().contains("candidate B"))
                assertTrue(file2.readText().contains("candidate A"))
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 8. HubHttpClient double-init guard
    // -------------------------------------------------------------------------

    @Test
    fun hubHttpClient_doubleInitIsIdempotent() {
        val dir = Files.createTempDirectory("hub_http_cache_test").toFile()
        try {
            val first = HubHttpClient.init(dir)
            val second = HubHttpClient.init(dir)
            assertNotNull(first.cache)
            assertTrue(first === second)
        } finally {
            dir.deleteRecursively()
        }
    }
}
