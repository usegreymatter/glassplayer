package com.glassplayer.tv

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.RdTorrentFile
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.TvSeasonSummary
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.RecommendationFilters
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HubV31BackendTest {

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

    @Test
    fun normalizeMagnetOrHash_handlesMagnetHexBase32AndInvalid() {
        val hex = "A1B2C3D4E5F60718293A4B5C6D7E8F9012345678"
        assertEquals("magnet:?xt=urn:btih:${hex.lowercase()}", RealDebridClient.normalizeMagnetOrHash(hex))

        val base32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        assertEquals("magnet:?xt=urn:btih:${base32.lowercase()}", RealDebridClient.normalizeMagnetOrHash(base32))

        val fullMagnet = "magnet:?xt=urn:btih:${hex.lowercase()}&dn=Test"
        assertEquals(fullMagnet, RealDebridClient.normalizeMagnetOrHash(fullMagnet))

        val failed = runCatching { RealDebridClient.normalizeMagnetOrHash("not-a-hash") }.isFailure
        assertTrue(failed)
    }

    @Test
    fun selectOrderableVideoFileIds_filtersSamplesAndNonVideo() {
        val files = listOf(
            RdTorrentFile(1, "/Show/Show.S01E01.mkv", 2_000_000_000L),
            RdTorrentFile(2, "/Show/Show.S01E02.mkv", 2_100_000_000L),
            RdTorrentFile(3, "/Show/Sample/show.sample.mkv", 50_000_000L),
            RdTorrentFile(4, "/Show/readme.nfo", 2_000L),
            RdTorrentFile(5, "/Show/notes.txt", 1_000L)
        )
        assertEquals(listOf(1, 2), RealDebridClient.selectOrderableVideoFileIds(files))

        val noVideo = listOf(RdTorrentFile(1, "/readme.txt", 100L))
        assertEquals(emptyList<Int>(), RealDebridClient.selectOrderableVideoFileIds(noVideo))
    }

    private class MiniHttpServer(
        private val handler: (method: String, path: String) -> Pair<Int, String>
    ) : AutoCloseable {
        private val serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val port: Int get() = serverSocket.localPort
        @Volatile private var running = true
        private val thread = Thread {
            while (running) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                try {
                    client.use { sock ->
                        sock.soTimeout = 5000
                        val input = BufferedInputStream(sock.getInputStream())
                        val reqLine = readHttpLine(input) ?: return@use
                        val parts = reqLine.split(' ')
                        val method = parts.getOrNull(0) ?: "GET"
                        val path = (parts.getOrNull(1) ?: "/").substringBefore('?')
                        var contentLen = 0
                        while (true) {
                            val line = readHttpLine(input) ?: break
                            if (line.isEmpty()) break
                            if (line.lowercase().startsWith("content-length:")) {
                                contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val drain = ByteArray(contentLen)
                            var r = 0
                            while (r < contentLen) {
                                val n = input.read(drain, r, contentLen - r)
                                if (n <= 0) break
                                r += n
                            }
                        }
                        val (code, body) = handler(method, path)
                        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                        val header = "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        sock.getOutputStream().apply {
                            write(header.toByteArray(StandardCharsets.US_ASCII))
                            write(bodyBytes)
                            flush()
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }.apply { isDaemon = true; start() }

        private fun readHttpLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) {
                    val bytes = buf.toByteArray()
                    val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, StandardCharsets.UTF_8)
                }
                buf.write(b)
                prev = b
            }
        }

        override fun close() {
            running = false
            runCatching { serverSocket.close() }
        }
    }

    @Test
    fun realDebrid_orderMagnetKeepsUncachedAndTorrentDetailsMapsLinkIndices() = runBlocking {
        val deleteCalled = AtomicBoolean(false)
        val infoCalls = AtomicInteger(0)
        MiniHttpServer { method, path ->
            when {
                method == "POST" && path == "/rest/1.0/torrents/addMagnet" ->
                    201 to """{"id":"TOR123","uri":"https://api.real-debrid.com/rest/1.0/torrents/info/TOR123"}"""
                method == "POST" && path == "/rest/1.0/torrents/selectFiles/TOR123" ->
                    204 to ""
                method == "DELETE" && path == "/rest/1.0/torrents/delete/TOR123" -> {
                    deleteCalled.set(true)
                    204 to ""
                }
                method == "GET" && path == "/rest/1.0/torrents/info/TOR123" -> {
                    val call = infoCalls.incrementAndGet()
                    if (call == 1) {
                        200 to """{
                            "id":"TOR123","filename":"SeasonPack","hash":"a1b2c3d4e5f60718293a4b5c6d7e8f9012345678",
                            "bytes":4000000000,"status":"waiting_files_selection","progress":0,
                            "files":[
                              {"id":1,"path":"/S01E01.mkv","bytes":2000000000,"selected":0},
                              {"id":2,"path":"/S01E02.mkv","bytes":2000000000,"selected":0},
                              {"id":3,"path":"/info.nfo","bytes":1000,"selected":0}
                            ],"links":[]
                        }"""
                    } else {
                        200 to """{
                            "id":"TOR123","filename":"SeasonPack","hash":"a1b2c3d4e5f60718293a4b5c6d7e8f9012345678",
                            "bytes":4000000000,"status":"downloading","progress":42,
                            "files":[
                              {"id":1,"path":"/S01E01.mkv","bytes":2000000000,"selected":1},
                              {"id":2,"path":"/S01E02.mkv","bytes":2000000000,"selected":1},
                              {"id":3,"path":"/info.nfo","bytes":1000,"selected":0}
                            ],"links":[]
                        }"""
                    }
                }
                method == "GET" && path == "/rest/1.0/torrents/info/TOR_DONE" ->
                    200 to """{
                        "id":"TOR_DONE","filename":"SeasonPack","hash":"deadbeef",
                        "bytes":4000000000,"status":"downloaded","progress":100,
                        "files":[
                          {"id":1,"path":"/S01E01.mkv","bytes":2000000000,"selected":1},
                          {"id":2,"path":"/S01E02.mkv","bytes":2000000000,"selected":1},
                          {"id":3,"path":"/info.nfo","bytes":1000,"selected":0}
                        ],
                        "links":["https://rd.example/l1","https://rd.example/l2"]
                    }"""
                method == "POST" && path == "/rest/1.0/unrestrict/link" ->
                    200 to """{"id":"u1","filename":"S01E02.mkv","filesize":2000000000,"download":"https://cdn.rd.example/S01E02.mkv","streamable":1}"""
                else -> 404 to "{}"
            }
        }.use { server ->
            val base = "http://127.0.0.1:${server.port}"
            val client = RealDebridClient(
                keyStore = FakeCredentialStore(),
                oauthBaseUrl = "$base/oauth/v2",
                apiBaseUrl = "$base/rest/1.0"
            )

            val orderRes = client.orderMagnet("a1b2c3d4e5f60718293a4b5c6d7e8f9012345678")
            assertTrue(orderRes.isSuccess)
            val ordered = orderRes.getOrThrow()
            assertEquals("downloading", ordered.status)
            assertEquals(42.0, ordered.progress, 0.01)
            assertFalse("Uncached ordered torrent MUST NOT be deleted", deleteCalled.get())

            val detailsRes = client.getTorrentDetails("TOR_DONE")
            assertTrue(detailsRes.isSuccess)
            val details = detailsRes.getOrThrow()
            assertEquals(100, details.progress)
            assertEquals(2, details.files.size)
            assertEquals(0, details.files[0].linkIndex)
            assertEquals(1, details.files[1].linkIndex)

            val directUrl = client.unrestrictDirectLink("https://rd.example/l2").getOrThrow()
            assertEquals("https://cdn.rd.example/S01E02.mkv", directUrl)
        }
    }

    @Test
    fun lanConfigServer_supportsOrderEndpointAndExtendedSettings() {
        val store = FakeCredentialStore()
        var receivedMagnet: String? = null
        var receivedTitle: String? = null
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = store,
            port = 0,
            onOrderMagnet = { magnet, titleHint ->
                receivedMagnet = magnet
                receivedTitle = titleHint
                Result.success("Queued: ${titleHint ?: magnet}")
            }
        )
        server.start()
        try {
            val base = "http://127.0.0.1:${server.boundPort}"

            // 1. GET /order renders form
            val getOrderConn = (URL("$base/order").openConnection() as HttpURLConnection)
            assertEquals(200, getOrderConn.responseCode)
            val orderHtml = getOrderConn.inputStream.bufferedReader().readText()
            assertTrue(orderHtml.contains("Add to Real-Debrid"))
            getOrderConn.disconnect()

            // 2. POST /order invokes callback
            val postOrderConn = (URL("$base/order").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                val form = "magnet=${URLEncoder.encode("magnet:?xt=urn:btih:deadbeef", "UTF-8")}&title_hint=${URLEncoder.encode("Severance S02", "UTF-8")}"
                outputStream.use { it.write(form.toByteArray()) }
            }
            assertEquals(200, postOrderConn.responseCode)
            val postOrderResp = postOrderConn.inputStream.bufferedReader().readText()
            assertTrue(postOrderResp.contains("Queued: Severance S02"))
            assertEquals("magnet:?xt=urn:btih:deadbeef", receivedMagnet)
            assertEquals("Severance S02", receivedTitle)
            postOrderConn.disconnect()

            // 3. POST /save persists Trakt creds, preferred subtitle lang, TV DV flag, and strips /manifest.json
            val postSaveConn = (URL("$base/save").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                val form = listOf(
                    "revision=0",
                    "trakt_client_id=trakt_cid_123",
                    "trakt_client_secret=trakt_sec_456",
                    "preferred_sub_lang=ar",
                    "tv_supports_dv_present=1",
                    "tv_supports_dv=1",
                    "scraper_urls=${URLEncoder.encode("https://torrentio.strem.fun/manifest.json/", "UTF-8")}"
                ).joinToString("&")
                outputStream.use { it.write(form.toByteArray()) }
            }
            assertEquals(200, postSaveConn.responseCode)
            postSaveConn.disconnect()

            val updated = store.getCredentials()
            assertEquals("trakt_cid_123", updated.traktClientId)
            assertEquals("trakt_sec_456", updated.traktClientSecret)
            assertEquals("ar", updated.preferredSubtitleLang)
            assertTrue(updated.tvSupportsDolbyVision)
            assertEquals(listOf("https://torrentio.strem.fun"), updated.scraperBaseUrls)
        } finally {
            server.stop()
        }
    }

    @Test
    fun watchProgressStore_watchlistEpisodeProgressNextUnwatchedAndHomeCache() {
        val tempDir = Files.createTempDirectory("glassplayer_v31_test").toFile()
        try {
            val file = File(tempDir, "hub_watch_progress.json")
            val store = WatchProgressStore(file)

            // Watchlist CRUD + reload
            store.addToWatchlist(WatchlistItem(tmdbId = 157336, mediaType = "movie", title = "Interstellar", year = "2014", addedAt = 1000L))
            store.addToWatchlist(WatchlistItem(tmdbId = 95396, mediaType = "tv", title = "Severance", year = "2022", addedAt = 2000L))
            assertTrue(store.isInWatchlist(157336, "movie"))
            assertEquals(listOf("Severance", "Interstellar"), store.getWatchlist().map { it.title })

            val reloaded = WatchProgressStore(file)
            assertTrue(reloaded.isInWatchlist(95396, "tv"))
            reloaded.removeFromWatchlist(157336, "movie")
            assertFalse(reloaded.isInWatchlist(157336, "movie"))

            // Episode progress map + cross-season next unwatched
            reloaded.upsertProgress(WatchProgressEntry(tmdbId = 95396, mediaType = "tv", title = "Severance", season = 1, episode = 1, positionMs = 95_000L, durationMs = 100_000L))
            reloaded.upsertProgress(WatchProgressEntry(tmdbId = 95396, mediaType = "tv", title = "Severance", season = 1, episode = 2, positionMs = 98_000L, durationMs = 100_000L))
            val epMap = reloaded.getEpisodeProgressMap(95396, 1)
            assertEquals(setOf(1, 2), epMap.keys)

            val seasons = listOf(
                TvSeasonSummary(0, "Specials", 3),
                TvSeasonSummary(1, "Season 1", 2),
                TvSeasonSummary(2, "Season 2", 4)
            )
            // S1 is fully completed -> advances cleanly to S2E1!
            assertEquals(2 to 1, reloaded.getNextUnwatchedEpisode(95396, seasons))

            // removeProgress removes all episodes of the TV show
            reloaded.removeProgress(95396, "tv")
            assertTrue(reloaded.getEpisodeProgressMap(95396, 1).isEmpty())
            assertEquals(1 to 1, reloaded.getNextUnwatchedEpisode(95396, seasons))

            // HomeCache atomic write + read
            assertNull(reloaded.loadHomeCache())
            reloaded.saveHomeCache("""{"trending":[1,2,3]}""")
            assertEquals("""{"trending":[1,2,3]}""", reloaded.loadHomeCache())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun scraperNormalizeAndStreamRankerDolbyVisionToggle() {
        assertEquals(
            "https://torrentio.strem.fun",
            StreamScraperClient.normalizeBaseUrl("  https://torrentio.strem.fun/manifest.json/  ")
        )
        assertEquals(
            "https://comet.elfhosted.com/config123",
            StreamScraperClient.normalizeBaseUrl("https://comet.elfhosted.com/config123/manifest.json")
        )

        val dvOnly = ScraperStream(
            infoHash = "1111",
            title = "Movie.2024.2160p.DV.Atmos.mkv",
            resolution = "2160p",
            hdrTag = "DV",
            audioTag = "Atmos",
            languages = listOf("en")
        )
        val sdr4k = ScraperStream(
            infoHash = "2222",
            title = "Movie.2024.2160p.SDR.mkv",
            resolution = "2160p",
            hdrTag = null,
            languages = listOf("en")
        )

        // Default Samsung TV (tvSupportsDolbyVision = false): DV-only penalized below SDR
        val samsungRanked = StreamRanker.rank(listOf(dvOnly, sdr4k), tvSupportsDolbyVision = false)
        assertEquals("2222", samsungRanked.first().stream.infoHash)
        assertTrue(samsungRanked.last().score < 0)

        // Dolby Vision TV (tvSupportsDolbyVision = true): DV-only rewarded above SDR
        val dvTvRanked = StreamRanker.rank(listOf(dvOnly, sdr4k), tvSupportsDolbyVision = true)
        assertEquals("1111", dvTvRanked.first().stream.infoHash)
        assertTrue(dvTvRanked.first().badges.contains("DV"))
    }

    @Test
    fun tmdbResolveGenresParam_supportsCompoundAndMultiGenres() {
        assertEquals("878,53", TmdbClient.resolveGenresParam("Sci-Fi,Thriller", null, null, "movie"))
        assertEquals("10765,53", TmdbClient.resolveGenresParam(null, null, "sci-fi thriller", "tv"))
        assertEquals("28,878", TmdbClient.resolveGenresParam("28,878", null, null, "movie"))
    }

    @Test
    fun voiceSessionController_handlesRecapAndVibeConstraints() = runBlocking {
        var capturedMaxYear: Int? = null
        var capturedOrigLang: String? = null
        var capturedRecapTitle: String? = null

        val fakeIntentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = when {
                transcript.contains("recap", ignoreCase = true) ->
                    VoiceIntent.Recap(title = null, season = 2, episode = 1)
                else ->
                    VoiceIntent.DiscoverProvider(
                        providerName = "All",
                        genre = "Sci-Fi,Thriller",
                        maxRuntimeMin = 95,
                        minYear = 2010,
                        maxYear = 2019,
                        originalLanguage = "ko",
                        mediaType = MediaKind.MOVIE
                    )
            }
        }

        val fakeDelegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) = emptyList<VoiceMediaCandidate>()
            override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) = emptyList<VoiceMediaCandidate>()
            override suspend fun discoverByProvider(providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind) = emptyList<VoiceMediaCandidate>()

            override suspend fun discoverWithConstraints(
                providerName: String,
                genre: String?,
                maxRuntimeMin: Int?,
                minYear: Int?,
                maxYear: Int?,
                originalLanguage: String?,
                mediaType: MediaKind
            ): List<VoiceMediaCandidate> {
                capturedMaxYear = maxYear
                capturedOrigLang = originalLanguage
                return listOf(VoiceMediaCandidate(tmdbId = 496243, title = "Parasite", year = 2019))
            }

            override suspend fun generateRecap(title: String, mediaType: MediaKind, season: Int?, episode: Int?): List<String> {
                capturedRecapTitle = title
                return listOf(
                    "Mark discovered his wife Gemma is still alive inside Lumon.",
                    "Helly revealed her Eagan identity during the Overtime Contingency.",
                    "The Macrodata Refinement team faces the fallout of their brief escape."
                )
            }
        }

        val controller = VoiceSessionController(fakeIntentClient, fakeDelegate)

        // 1. Vibe discovery with maxYear + originalLanguage
        val vibeState = controller.handleTranscript("90-minute Korean sci-fi thriller from the 2010s")
        assertTrue(vibeState is VoiceSessionState.ResolvedDiscovery)
        val disc = vibeState as VoiceSessionState.ResolvedDiscovery
        assertEquals(2019, capturedMaxYear)
        assertEquals("ko", capturedOrigLang)
        assertEquals(2019, disc.maxYear)
        assertEquals("ko", disc.originalLanguage)
        assertEquals(1, disc.results.size)

        // 2. Recap with active movie/show context
        val recapState = controller.handleTranscript(
            transcript = "Recap this show before season 2",
            activeMovieContext = ActiveMovieContext(title = "Severance", mediaType = MediaKind.TV)
        )
        assertTrue(recapState is VoiceSessionState.ResolvedRecap)
        val recap = recapState as VoiceSessionState.ResolvedRecap
        assertEquals("Severance", capturedRecapTitle)
        assertEquals(3, recap.bullets.size)
        assertEquals(2, recap.season)

        // 3. Recap without title or active context -> Clarifying
        val clarifyState = controller.handleTranscript("Recap this show", activeMovieContext = null)
        assertTrue(clarifyState is VoiceSessionState.Clarifying)
        assertNotNull((clarifyState as VoiceSessionState.Clarifying).message)
    }
}
