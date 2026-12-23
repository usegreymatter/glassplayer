package com.glassplayer.tv

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.QualityRadarItem
import com.glassplayer.tv.hub.data.RadarTargetQuality
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.ShowTrackPreference
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.data.formatStreamHeadline
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HubV33FeatureTest {

    private class FakeCredentialStore(
        initial: HubCredentials = HubCredentials()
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
            // no-op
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
    // 1. CAM / Low-Quality Detection, Filtering & Headline Warning
    // -------------------------------------------------------------------------

    @Test
    fun isLowQualityCam_detectsCamVariantsAndAllowsCleanReleases() {
        val camTitles = listOf(
            "Dune.Part.Two.2024.1080p.CAM.x264.mkv",
            "Movie.2025.1080p.HDCAM.AAC.mkv",
            "Movie.2025.CAMRip.720p.mkv",
            "Movie.2025.1080p.TS.x264.mkv",
            "Movie.2025.TeleSync.1080p.mkv",
            "Movie.2025.HDTS.x265.mkv",
            "Movie.2025.TC.1080p.mkv",
            "Movie.2025.Telecine.mkv",
            "Movie.2025.SCREENER.mkv",
            "Movie.2025.DVDScr.x264.mkv",
            "Movie.2025.SCR.720p.mkv",
            "Movie.2025.Workprint.mkv",
            "Movie.2025.R5.XviD.mkv",
            "Movie_2025_HQCAM_1080p.mkv"
        )
        for (title in camTitles) {
            assertTrue("Expected CAM detection for: $title", StreamRanker.isLowQualityCam(title))
        }

        val cleanTitles = listOf(
            "Dune.Part.Two.2024.2160p.UHD.BluRay.REMUX.HDR10+.TrueHD.Atmos.mkv",
            "Severance.S02E05.2160p.ATVP.WEB-DL.DDP5.1.Atmos.H.265.mkv",
            "The.Batman.2022.1080p.BluRay.x264.DTS-HD.MA.mkv",
            "Camera.Obscura.2017.1080p.WEB-DL.mkv",
            "Scrubs.S01E01.720p.WEB-DL.mkv",
            "Interstellar.2014.2160p.IMAX.HDR10.mkv"
        )
        for (title in cleanTitles) {
            assertFalse("Did not expect CAM detection for: $title", StreamRanker.isLowQualityCam(title))
        }
    }

    @Test
    fun streamRanker_penalizesFiltersAndWarnsOnCamStreams() {
        val camStream = ScraperStream(
            infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            title = "Blockbuster.2025.2160p.HDCAM.x264.mkv",
            resolution = "2160p",
            sizeBytes = 4L * 1024L * 1024L * 1024L,
            source = "Torrentio"
        )
        val clean1080 = ScraperStream(
            infoHash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            title = "Blockbuster.2025.1080p.WEB-DL.DDP5.1.mkv",
            resolution = "1080p",
            audioTag = "DDP5.1",
            sizeBytes = 6L * 1024L * 1024L * 1024L,
            source = "Torrentio"
        )

        val allRanked = StreamRanker.rank(listOf(camStream, clean1080), hideCamStreams = false)
        assertEquals(2, allRanked.size)
        assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", allRanked[0].stream.infoHash)
        assertFalse(allRanked[0].isCam)
        assertTrue(allRanked[1].isCam)
        assertTrue(allRanked[1].score <= -150)

        val (camPrimary, _) = formatStreamHeadline(allRanked[1], tvSupportsDv = false)
        assertTrue("Expected CAM warning headline, got: $camPrimary", camPrimary.startsWith("⚠ CAM / Low Quality"))

        val filtered = StreamRanker.rank(listOf(camStream, clean1080), hideCamStreams = true)
        assertEquals(1, filtered.size)
        assertEquals("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", filtered[0].stream.infoHash)
    }

    @Test
    fun meetsTargetQuality_ignoresCamAndMatchesTargetTiers() {
        val fake4kCam = StreamRanker.scoreStream(
            ScraperStream(
                infoHash = "1111",
                title = "Movie.2025.2160p.HDCAM.mkv",
                resolution = "2160p",
                hdrTag = "HDR10+"
            )
        )
        val clean720 = StreamRanker.scoreStream(
            ScraperStream(
                infoHash = "2222",
                title = "Movie.2025.720p.WEB-DL.mkv",
                resolution = "720p"
            )
        )
        val clean1080 = StreamRanker.scoreStream(
            ScraperStream(
                infoHash = "3333",
                title = "Movie.2025.1080p.WEB-DL.mkv",
                resolution = "1080p"
            )
        )
        val clean4kHdr = StreamRanker.scoreStream(
            ScraperStream(
                infoHash = "4444",
                title = "Movie.2025.2160p.UHD.BluRay.HDR10+.mkv",
                resolution = "2160p",
                hdrTag = "HDR10+"
            )
        )
        val clean4kSdr = StreamRanker.scoreStream(
            ScraperStream(
                infoHash = "5555",
                title = "Movie.2025.2160p.WEB-DL.mkv",
                resolution = "2160p"
            )
        )

        // CAM-only 4K should NEVER satisfy any target
        assertNull(StreamRanker.meetsTargetQuality(listOf(fake4kCam), RadarTargetQuality.FOUR_K))
        assertNull(StreamRanker.meetsTargetQuality(listOf(fake4kCam), RadarTargetQuality.HD_1080P))
        assertNull(StreamRanker.meetsTargetQuality(listOf(fake4kCam), RadarTargetQuality.ANY_CLEAN_HD))

        // 720p clean satisfies ANY_CLEAN_HD only
        assertNull(StreamRanker.meetsTargetQuality(listOf(fake4kCam, clean720), RadarTargetQuality.FOUR_K))
        assertNull(StreamRanker.meetsTargetQuality(listOf(fake4kCam, clean720), RadarTargetQuality.HD_1080P))
        assertEquals("720p", StreamRanker.meetsTargetQuality(listOf(fake4kCam, clean720), RadarTargetQuality.ANY_CLEAN_HD))

        // 1080p clean satisfies HD_1080P and ANY_CLEAN_HD, not FOUR_K
        assertNull(StreamRanker.meetsTargetQuality(listOf(clean720, clean1080), RadarTargetQuality.FOUR_K))
        assertEquals("1080p", StreamRanker.meetsTargetQuality(listOf(clean720, clean1080), RadarTargetQuality.HD_1080P))
        assertEquals("1080p", StreamRanker.meetsTargetQuality(listOf(clean720, clean1080), RadarTargetQuality.ANY_CLEAN_HD))

        // 4K HDR10+ satisfies all targets with 4K HDR10+ badge
        assertEquals("4K HDR10+", StreamRanker.meetsTargetQuality(listOf(clean1080, clean4kHdr), RadarTargetQuality.FOUR_K))
        assertEquals("4K", StreamRanker.meetsTargetQuality(listOf(clean1080, clean4kSdr), RadarTargetQuality.FOUR_K))
    }

    @Test
    fun streamScraperClient_fetchAndRankHonorsHideCamStreams() = runBlocking {
        val mockJson = """
            {
              "streams": [
                {"infoHash": "1111111111111111111111111111111111111111", "title": "Movie.2025.2160p.HDCAM.mkv"},
                {"infoHash": "2222222222222222222222222222222222222222", "title": "Movie.2025.1080p.WEB-DL.mkv"}
              ]
            }
        """.trimIndent()
        LocalMockServer { _, _, _ -> MockResponse(200, mockJson) }.use { server ->
            val scraper = StreamScraperClient(baseUrlsProvider = { listOf(server.baseUrl) })
            val withCam = scraper.fetchAndRankMovieStreams("tt9999999", hideCamStreams = false)
            assertEquals(2, withCam.size)

            val withoutCam = scraper.fetchAndRankMovieStreams("tt9999999", hideCamStreams = true)
            assertEquals(1, withoutCam.size)
            assertEquals("2222222222222222222222222222222222222222", withoutCam[0].stream.infoHash)
        }
    }

    // -------------------------------------------------------------------------
    // 2. WatchProgressStore: Quality Radar & Show Track Preference Persistence
    // -------------------------------------------------------------------------

    @Test
    fun watchProgressStore_persistsQualityRadarAndShowTrackPreferences() {
        val tempDir = Files.createTempDirectory("gp_v33_store").toFile()
        try {
            val storageFile = File(tempDir, "hub_watch_progress.json")
            val store1 = WatchProgressStore(storageFile)

            val radarItem = QualityRadarItem(
                tmdbId = 693134,
                mediaType = "movie",
                title = "Dune: Part Two",
                posterPath = "/dune2.jpg",
                year = 2024,
                imdbId = "tt15239678",
                targetQuality = RadarTargetQuality.FOUR_K,
                addedAt = 1000L
            )
            store1.addRadarItem(radarItem)
            assertTrue(store1.isOnRadar(693134, "movie"))
            assertFalse(store1.isOnRadar(693134, "tv"))

            store1.updateRadarStatus(
                tmdbId = 693134,
                mediaType = "movie",
                isReady = true,
                foundBadge = "4K HDR10+",
                checkedAt = 5000L
            )

            store1.saveShowTrackPreference(
                ShowTrackPreference(
                    tmdbId = 95396,
                    audioLang = "ja",
                    subtitleLang = "en",
                    subtitlesOff = false
                )
            )
            store1.saveShowTrackPreference(
                ShowTrackPreference(
                    tmdbId = 1396,
                    audioLang = "en",
                    subtitleLang = null,
                    subtitlesOff = true
                )
            )

            // Reload from disk using a fresh instance
            val store2 = WatchProgressStore(storageFile)
            val loadedRadar = store2.getRadarItems()
            assertEquals(1, loadedRadar.size)
            assertEquals("Dune: Part Two", loadedRadar[0].title)
            assertEquals(RadarTargetQuality.FOUR_K, loadedRadar[0].targetQuality)
            assertTrue(loadedRadar[0].isReady)
            assertEquals("4K HDR10+", loadedRadar[0].foundQualityBadge)
            assertEquals(5000L, loadedRadar[0].lastCheckedAt)
            assertEquals("tt15239678", loadedRadar[0].imdbId)

            val animePref = store2.getShowTrackPreference(95396)
            assertNotNull(animePref)
            assertEquals("ja", animePref?.audioLang)
            assertEquals("en", animePref?.subtitleLang)
            assertFalse(animePref!!.subtitlesOff)

            val dramaPref = store2.getShowTrackPreference(1396)
            assertNotNull(dramaPref)
            assertEquals("en", dramaPref?.audioLang)
            assertNull(dramaPref?.subtitleLang)
            assertTrue(dramaPref!!.subtitlesOff)
            assertNull(store2.getShowTrackPreference(999999))

            // Remove from radar and confirm persistence
            store2.removeRadarItem(693134, "movie")
            assertFalse(store2.isOnRadar(693134, "movie"))
            val store3 = WatchProgressStore(storageFile)
            assertTrue(store3.getRadarItems().isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 3. TMDB Collections (Chronological Sort) & Latest Aired Episode
    // -------------------------------------------------------------------------

    @Test
    fun tmdbClient_parsesCollectionsAndLatestAiredEpisodeWithZeroExtraCalls() = runBlocking {
        val hitCount = AtomicInteger(0)
        LocalMockServer { _, path, _ ->
            if (!path.startsWith("/genre/")) hitCount.incrementAndGet() // once-per-language genre names
            when {
                path.startsWith("/movie/693134") -> MockResponse(
                    200,
                    """
                    {
                      "id": 693134,
                      "title": "Dune: Part Two", "similar": {"results": [{"id": 438631, "title": "Dune", "release_date": "2021-09-15"}]},
                      "release_date": "2024-02-27",
                      "belongs_to_collection": {
                        "id": 726871,
                        "name": "Dune Collection"
                      }
                    }
                    """.trimIndent()
                )
                path.startsWith("/collection/726871") -> MockResponse(
                    200,
                    """
                    {
                      "id": 726871,
                      "name": "Dune Collection",
                      "parts": [
                        {"id": 693134, "title": "Dune: Part Two", "release_date": "2024-02-27"},
                        {"id": 999999, "title": "Dune: Messiah", "release_date": ""},
                        {"id": 438631, "title": "Dune", "release_date": "2021-09-15"}
                      ]
                    }
                    """.trimIndent()
                )
                path.startsWith("/tv/95396") -> MockResponse(
                    200,
                    """
                    {
                      "id": 95396,
                      "name": "Severance",
                      "first_air_date": "2022-02-18", "similar": {"results": [{"id": 438631, "name": "Dune", "first_air_date": "2021-09-15"}]},
                      "number_of_seasons": 2,
                      "last_episode_to_air": {
                        "season_number": 2,
                        "episode_number": 10
                      }
                    }
                    """.trimIndent()
                )
                else -> MockResponse(404, """{"status_message":"Not Found"}""")
            }
        }.use { server ->
            val tmdb = TmdbClient(apiKeyProvider = { "test_tmdb_key" }, baseUrl = server.baseUrl)

            // Movie details parses belongs_to_collection in 1 HTTP call
            val movie = tmdb.movieDetails(693134)
            assertEquals(726871, movie.collectionId)
            assertEquals("Dune Collection", movie.collectionName)
            assertEquals(1, hitCount.get())

            // Collection parts sorted chronologically by year (null year last)
            val collection = tmdb.getCollection(726871)
            assertNotNull(collection)
            assertEquals("Dune Collection", collection!!.name)
            assertEquals(listOf(438631, 693134, 999999), collection.parts.map { it.tmdbId })
            assertEquals(2, hitCount.get())

            // Cached second call uses 0 extra HTTP calls
            val collectionCached = tmdb.getCollection(726871)
            assertEquals(collection, collectionCached)
            assertEquals(2, hitCount.get())

            // TV details parses last_episode_to_air in 1 HTTP call
            val tv = tmdb.tvDetails(95396)
            assertEquals(2, tv.latestAiredSeason)
            assertEquals(10, tv.latestAiredEpisode)
            assertEquals(3, hitCount.get())

            // getLatestAiredEpisode reuses cached tvDetails -> 0 extra HTTP calls
            val latest = tmdb.getLatestAiredEpisode(95396)
            assertEquals(2 to 10, latest)
            assertEquals(3, hitCount.get())
        }
    }

    // -------------------------------------------------------------------------
    // 4. LanConfigServer: Smart /order?title=...&year=... Pre-fill
    // -------------------------------------------------------------------------

    @Test
    fun lanConfigServer_orderPagePrefillsTitleAndQuickCopySearchQuery() {
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = FakeCredentialStore(),
            port = 0
        )
        server.start()
        try {
            val conn = URL("http://127.0.0.1:${server.boundPort}/order?title=Dune&year=2024")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            assertEquals(200, conn.responseCode)
            val html = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
            assertTrue("Expected pre-filled title_hint", html.contains("""value="Dune (2024)""""))
            assertTrue("Expected quick search query", html.contains("""value="Dune 2024 2160p""""))
            assertTrue("Expected Copy button", html.contains(">Copy</button>"))

            // Malformed percent-encoding should never crash the server
            val badConn = URL("http://127.0.0.1:${server.boundPort}/order?title=100%ZZ&year=2024")
                .openConnection() as HttpURLConnection
            badConn.requestMethod = "GET"
            assertEquals(200, badConn.responseCode)
        } finally {
            server.stop()
        }
    }

    // -------------------------------------------------------------------------
    // 5. OpenAiVoiceClient: Spoiler-Gated explainEnding()
    // -------------------------------------------------------------------------

    @Test
    fun openAiVoiceClient_explainEndingReturnsThreeSpoilerBullets() = runBlocking {
        val responseJson = JSONObject().put(
            "choices",
            org.json.JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject().put(
                        "content",
                        JSONObject().put(
                            "bullets",
                            org.json.JSONArray()
                                .put("Cobb returns home to his children and walks away from the spinning top before it falls.")
                                .put("Walking away shows Cobb no longer cares whether it is a dream because he chooses his kids.")
                                .put("The slight wobble of the top leaves reality intentionally ambiguous as a final thematic note.")
                        ).toString()
                    )
                )
            )
        ).toString()

        LocalMockServer { _, _, body ->
            assertTrue(body.contains("explain_ending"))
            MockResponse(200, responseJson)
        }.use { server ->
            val client = OpenAiVoiceClient(
                apiKeyProvider = { "sk-test-key" },
                baseUrl = server.baseUrl
            )
            val result = client.explainEnding(
                title = "Inception",
                mediaType = "movie",
                overview = "A thief enters dreams to plant an idea."
            )
            assertTrue(result.isSuccess)
            val bullets = result.getOrThrow()
            assertEquals(3, bullets.size)
            assertTrue(bullets[0].contains("Cobb"))

            // Empty API key fails cleanly
            val noKeyClient = OpenAiVoiceClient(apiKeyProvider = { "" }, baseUrl = server.baseUrl)
            assertTrue(noKeyClient.explainEnding(title = "Inception").isFailure)
        }
    }
}
