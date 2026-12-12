package com.glassplayer.tv.hub

import com.glassplayer.tv.MediaTrack
import com.glassplayer.tv.hub.data.AllDebridClient
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.MultiDebridRouter
import com.glassplayer.tv.hub.data.PremiumizeClient
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.SubtitleCandidate
import com.glassplayer.tv.hub.data.SubtitleDownloadClient
import com.glassplayer.tv.hub.data.TorBoxClient
import com.glassplayer.tv.isSuspectedDebridPlaceholderClip
import com.glassplayer.tv.matchSubtitleTrackForLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class V80MultiDebridAndElfHostedTest {

    private fun sampleRanked(
        hash: String = "0123456789abcdef0123456789abcdef01234567",
        title: String = "Burnt.2015.2160p.UHD.BluRay.x265.mkv",
        source: String = "Torrentio [RD+]",
        resolution: String? = "2160p",
        sizeBytes: Long? = 18_000_000_000L,
        directUrl: String? = null
    ): RankedStream = StreamRanker.scoreStream(
        ScraperStream(
            title = title,
            infoHash = hash,
            source = source,
            resolution = resolution,
            sizeBytes = sizeBytes,
            filename = title,
            directUrl = directUrl
        )
    )

    private fun mockOkHttpClient(handler: (Request) -> Pair<Int, String>): OkHttpClient {
        val jsonType = "application/json; charset=utf-8".toMediaType()
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val (code, body) = handler(req)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(body.toResponseBody(jsonType))
                    .build()
            })
            .build()
    }

    private open class StubDebridProvider(
        private val onResolve: suspend () -> ResolvedStreamResult
    ) : DebridProvider {
        val resolveCalls = AtomicInteger(0)

        override suspend fun resolveBestCachedStream(
            rankedStreams: List<RankedStream>,
            maxAttempts: Int,
            season: Int?,
            episode: Int?,
            onProgress: ((String) -> Unit)?
        ): ResolvedStreamResult {
            resolveCalls.incrementAndGet()
            return onResolve()
        }

        override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> =
            Result.failure(UnsupportedOperationException())

        override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = emptyList()

        override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> =
            Result.failure(UnsupportedOperationException())

        override suspend fun unrestrictDirectLink(link: String): Result<String> =
            Result.failure(UnsupportedOperationException())

        override suspend fun deleteTorrent(torrentId: String) = Unit

        override fun clearAllCaches() = Unit
    }

    // ── 1. MultiDebridRouter ────────────────────────────────────────────────

    @Test
    fun multiDebridRouter_skipsUnconfiguredInZeroMs_andFailsOverToNextCachedProvider() = runBlocking {
        val ranked = sampleRanked()
        val unconfiguredProvider = StubDebridProvider {
            throw AssertionError("Unconfigured provider must never be called")
        }
        val failingProvider1 = StubDebridProvider {
            throw DebridException(404, false, "Uncached on Real-Debrid")
        }
        val cachedHit = ResolvedStreamResult(
            rankedStream = ranked,
            unrestrictedLink = RdUnrestrictedLink(
                id = "tb_hit",
                filename = "Burnt.2015.2160p.mkv",
                fileSize = 18_000_000_000L,
                downloadUrl = "https://cdn.torbox.app/stream/burnt.mkv"
            ),
            torrentId = "42"
        )
        val succeedingProvider2 = StubDebridProvider { cachedHit }

        val router = MultiDebridRouter(
            entries = listOf(
                MultiDebridRouter.ProviderEntry("Skipped", unconfiguredProvider) { false },
                MultiDebridRouter.ProviderEntry("Real-Debrid", failingProvider1) { true },
                MultiDebridRouter.ProviderEntry("TorBox", succeedingProvider2) { true }
            )
        )

        assertEquals(listOf("Real-Debrid", "TorBox"), router.activeProviderNames())

        val progressLog = mutableListOf<String>()
        val result = router.resolveBestCachedStream(
            rankedStreams = listOf(ranked),
            onProgress = { progressLog += it }
        )

        assertEquals(0, unconfiguredProvider.resolveCalls.get())
        assertEquals(1, failingProvider1.resolveCalls.get())
        assertEquals(1, succeedingProvider2.resolveCalls.get())
        assertEquals("https://cdn.torbox.app/stream/burnt.mkv", result.unrestrictedLink.downloadUrl)
        assertTrue(progressLog.any { it.contains("TorBox") })
    }

    @Test
    fun multiDebridRouter_propagatesCancellationExceptionWithoutFailover() = runBlocking {
        val ranked = sampleRanked()
        val cancellingProvider = StubDebridProvider {
            throw CancellationException("User backed out")
        }
        val backupProvider = StubDebridProvider {
            throw AssertionError("Backup provider must not run after CancellationException")
        }

        val router = MultiDebridRouter(
            entries = listOf(
                MultiDebridRouter.ProviderEntry("Real-Debrid", cancellingProvider) { true },
                MultiDebridRouter.ProviderEntry("TorBox", backupProvider) { true }
            )
        )

        try {
            router.resolveBestCachedStream(listOf(ranked))
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // Expected
        }
        assertEquals(1, cancellingProvider.resolveCalls.get())
        assertEquals(0, backupProvider.resolveCalls.get())
    }

    @Test
    fun hubCredentials_hasAnyDebridAuth_supportsStandaloneAlternativeProviders() {
        assertFalse(HubCredentials().hasAnyDebridAuth)
        assertTrue(HubCredentials(rdAccessToken = "rd_key").hasAnyDebridAuth)
        assertTrue(HubCredentials(torBoxApiKey = "tb_key").hasAnyDebridAuth)
        assertTrue(HubCredentials(allDebridApiKey = "ad_key").hasAnyDebridAuth)
        assertTrue(HubCredentials(premiumizeApiKey = "pm_key").hasAnyDebridAuth)
    }

    // ── 2. TorBoxClient, AllDebridClient, PremiumizeClient Mock-HTTP ────────

    @Test
    fun torBoxClient_resolvesCachedStreamViaCheckCachedCreateTorrentRequestDl() = runBlocking {
        val hash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val calls = mutableListOf<String>()
        val mockHttp = mockOkHttpClient { req ->
            val path = req.url.encodedPath
            calls += "${req.method} $path"
            assertEquals("Bearer tb_secret_key", req.header("Authorization"))
            when {
                path.endsWith("/torrents/checkcached") -> 200 to """
                    {
                      "success": true,
                      "data": [
                        {
                          "hash": "$hash",
                          "files": [
                            {"id": 0, "name": "Sample/sample.mkv", "size": 50000000},
                            {"id": 7, "name": "Burnt.2015.2160p.UHD.BluRay.x265.mkv", "size": 18000000000}
                          ]
                        }
                      ]
                    }
                """.trimIndent()

                path.endsWith("/torrents/createtorrent") -> 200 to """
                    {
                      "success": true,
                      "detail": "Found Cached Torrent. Using Cached Torrent.",
                      "data": {"torrent_id": 9001, "hash": "$hash"}
                    }
                """.trimIndent()

                path.endsWith("/torrents/requestdl") -> {
                    assertEquals("9001", req.url.queryParameter("torrent_id"))
                    assertEquals("7", req.url.queryParameter("file_id"))
                    200 to """{"success": true, "data": "https://cdn.torbox.app/dl/9001/burnt.mkv"}"""
                }

                else -> 404 to """{"success": false, "detail": "Unexpected path $path"}"""
            }
        }

        val client = TorBoxClient(
            apiKeyProvider = { "tb_secret_key" },
            baseUrl = "https://mock.torbox.local/v1/api",
            httpClient = mockHttp
        )

        val resolved = client.resolveBestCachedStream(listOf(sampleRanked(hash = hash)))
        assertEquals("https://cdn.torbox.app/dl/9001/burnt.mkv", resolved.unrestrictedLink.downloadUrl)
        assertEquals("9001", resolved.torrentId)
        assertEquals(
            listOf(
                "GET /v1/api/torrents/checkcached",
                "POST /v1/api/torrents/createtorrent",
                "GET /v1/api/torrents/requestdl"
            ),
            calls
        )
    }

    @Test
    fun allDebridClient_resolvesCachedStreamViaUploadStatusUnlock_andDeletesUncached() = runBlocking {
        val uncachedHash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val cachedHash = "cccccccccccccccccccccccccccccccccccccccc"
        val calls = mutableListOf<String>()
        var uploadCounter = 0

        val mockHttp = mockOkHttpClient { req ->
            val path = req.url.encodedPath
            calls += "${req.method} $path"
            assertEquals("Bearer ad_secret_key", req.header("Authorization"))
            assertEquals("GlassPlayer", req.url.queryParameter("agent"))
            when {
                path.endsWith("/magnet/upload") -> {
                    uploadCounter += 1
                    val id = if (uploadCounter == 1) 101 else 202
                    val hash = if (uploadCounter == 1) uncachedHash else cachedHash
                    200 to """
                        {
                          "status": "success",
                          "data": {
                            "magnets": [
                              {"id": $id, "name": "Movie", "hash": "$hash", "ready": ${id == 202}}
                            ]
                          }
                        }
                    """.trimIndent()
                }

                path.endsWith("/magnet/status") -> {
                    val id = req.url.queryParameter("id")
                    if (id == "101") {
                        200 to """
                            {
                              "status": "success",
                              "data": {
                                "magnets": {"id": 101, "statusCode": 1, "links": []}
                              }
                            }
                        """.trimIndent()
                    } else {
                        200 to """
                            {
                              "status": "success",
                              "data": {
                                "magnets": {
                                  "id": 202,
                                  "statusCode": 4,
                                  "links": [
                                    {"filename": "Burnt.2015.2160p.UHD.BluRay.x265.mkv", "size": 18000000000, "link": "https://alldebrid.com/f/abc123"}
                                  ]
                                }
                              }
                            }
                        """.trimIndent()
                    }
                }

                path.endsWith("/magnet/delete") -> {
                    assertEquals("101", req.url.queryParameter("id"))
                    200 to """{"status": "success", "data": {"message": "Magnet was successfully deleted"}}"""
                }

                path.endsWith("/link/unlock") -> {
                    assertEquals("https://alldebrid.com/f/abc123", req.url.queryParameter("link"))
                    200 to """
                        {
                          "status": "success",
                          "data": {
                            "id": "unlock_202",
                            "filename": "Burnt.2015.2160p.UHD.BluRay.x265.mkv",
                            "filesize": 18000000000,
                            "link": "https://cdn.alldebrid.com/dl/burnt.mkv"
                          }
                        }
                    """.trimIndent()
                }

                else -> 404 to """{"status": "error", "error": {"code": "NOT_FOUND", "message": "Unexpected $path"}}"""
            }
        }

        val client = AllDebridClient(
            apiKeyProvider = { "ad_secret_key" },
            baseUrl = "https://mock.alldebrid.local/v4",
            httpClient = mockHttp
        )

        val resolved = client.resolveBestCachedStream(
            listOf(sampleRanked(hash = uncachedHash), sampleRanked(hash = cachedHash))
        )
        assertEquals("https://cdn.alldebrid.com/dl/burnt.mkv", resolved.unrestrictedLink.downloadUrl)
        assertEquals("202", resolved.torrentId)
        assertTrue(calls.contains("GET /v4/magnet/delete"))
        assertTrue(calls.contains("GET /v4/link/unlock"))
    }

    @Test
    fun premiumizeClient_resolvesCachedStreamViaCacheCheckAndTransferDirectDl() = runBlocking {
        val uncachedHash = "dddddddddddddddddddddddddddddddddddddddd"
        val cachedHash = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
        val calls = mutableListOf<String>()

        val mockHttp = mockOkHttpClient { req ->
            val path = req.url.encodedPath
            calls += "${req.method} $path"
            when {
                path.endsWith("/cache/check") -> {
                    assertEquals("pm_secret_key", req.url.queryParameter("apikey"))
                    200 to """{"status": "success", "response": [false, true]}"""
                }

                path.endsWith("/transfer/directdl") -> 200 to """
                    {
                      "status": "success",
                      "content": [
                        {"path": "Burnt.2015/sample.mkv", "size": 45000000, "link": "https://cdn.premiumize.me/sample.mkv"},
                        {"path": "Burnt.2015/Burnt.2015.2160p.UHD.BluRay.x265.mkv", "size": 18000000000, "link": "https://cdn.premiumize.me/burnt.mkv"}
                      ]
                    }
                """.trimIndent()

                else -> 404 to """{"status": "error", "message": "Unexpected $path"}"""
            }
        }

        val client = PremiumizeClient(
            apiKeyProvider = { "pm_secret_key" },
            baseUrl = "https://mock.premiumize.local/api",
            httpClient = mockHttp
        )

        val resolved = client.resolveBestCachedStream(
            listOf(sampleRanked(hash = uncachedHash), sampleRanked(hash = cachedHash))
        )
        assertEquals("https://cdn.premiumize.me/burnt.mkv", resolved.unrestrictedLink.downloadUrl)
        assertEquals(
            listOf(
                "GET /api/cache/check",
                "POST /api/transfer/directdl"
            ),
            calls
        )
    }

    // ── 3. ElfHosted Uncached Proxy Detection & Ranking ─────────────────────

    @Test
    fun streamRanker_flagsUncachedElfHostedProxies_andRanksCachedStreamsAboveThem() {
        val uncachedHourglass = ScraperStream(
            title = "⏳ Burnt.2015.2160p.REMUX.HDR.mkv",
            infoHash = "",
            source = "MediaFusion ElfHosted",
            resolution = "2160p",
            sizeBytes = 55_000_000_000L,
            directUrl = "https://mediafusion.elfhosted.com/playback/rd/123"
        )
        val uncachedArrow = ScraperStream(
            title = "⬇️ Burnt 2015 4K",
            infoHash = "",
            source = "Comet",
            resolution = "2160p",
            directUrl = "https://comet.elfhosted.com/playback/456"
        )
        val uncachedRdDownload = ScraperStream(
            title = "Burnt.2015.2160p.mkv",
            infoHash = "",
            source = "[RD download] Torrentio",
            resolution = "2160p",
            directUrl = "https://torrentio.strem.fun/resolve/789"
        )
        val uncachedWord = ScraperStream(
            title = "Burnt 2015 (uncached)",
            infoHash = "",
            source = "ElfHosted",
            resolution = "2160p",
            directUrl = "https://elfhosted.com/stream/uncached"
        )
        val cachedBolt = ScraperStream(
            title = "⚡ Burnt.2015.1080p.BluRay.x264.mkv",
            infoHash = "",
            source = "MediaFusion ElfHosted",
            resolution = "1080p",
            sizeBytes = 8_000_000_000L,
            directUrl = "https://mediafusion.elfhosted.com/playback/rd/cached"
        )
        val cachedRdPlus = ScraperStream(
            title = "Burnt.2015.1080p.BluRay.mkv",
            infoHash = "1111111111111111111111111111111111111111",
            source = "[RD+] Torrentio",
            resolution = "1080p",
            sizeBytes = 9_000_000_000L
        )

        assertTrue(StreamRanker.isExplicitlyUncachedProxy(uncachedHourglass))
        assertTrue(StreamRanker.isExplicitlyUncachedProxy(uncachedArrow))
        assertTrue(StreamRanker.isExplicitlyUncachedProxy(uncachedRdDownload))
        assertTrue(StreamRanker.isExplicitlyUncachedProxy(uncachedWord))
        assertFalse(StreamRanker.isExplicitlyUncachedProxy(cachedBolt))
        assertFalse(StreamRanker.isExplicitlyUncachedProxy(cachedRdPlus))

        val ranked = StreamRanker.rank(listOf(uncachedHourglass, uncachedRdDownload, cachedBolt, cachedRdPlus))
        assertFalse(StreamRanker.isExplicitlyUncachedProxy(ranked[0].stream))
        assertFalse(StreamRanker.isExplicitlyUncachedProxy(ranked[1].stream))
        assertTrue(StreamRanker.isExplicitlyUncachedProxy(ranked[2].stream))
        assertTrue(StreamRanker.isExplicitlyUncachedProxy(ranked[3].stream))
    }

    // ── 4. ElfHosted Placeholder Clip Detector ──────────────────────────────

    @Test
    fun placeholderClipDetector_triggersForShortClipOnFullMovie_andIgnoresValidMedia() {
        // 10s–45s placeholder clip on a 90-min movie
        assertTrue(isSuspectedDebridPlaceholderClip(isMovie = true, expectedRuntimeMin = 90, loadedDurationSec = 10.0, videoWidth = 1920))
        assertTrue(isSuspectedDebridPlaceholderClip(isMovie = true, expectedRuntimeMin = 101, loadedDurationSec = 45.0, videoWidth = 1280))
        assertTrue(isSuspectedDebridPlaceholderClip(isMovie = true, expectedRuntimeMin = null, loadedDurationSec = 12.0, videoWidth = 1920))

        // Normal 90-min movie
        assertFalse(isSuspectedDebridPlaceholderClip(isMovie = true, expectedRuntimeMin = 90, loadedDurationSec = 5400.0, videoWidth = 1920))
        // Short film / trailer (< 40 min expected runtime)
        assertFalse(isSuspectedDebridPlaceholderClip(isMovie = true, expectedRuntimeMin = 15, loadedDurationSec = 25.0, videoWidth = 1920))
        // Short TV clip / mini-episode (< 15 min expected runtime)
        assertFalse(isSuspectedDebridPlaceholderClip(isMovie = false, expectedRuntimeMin = 5, loadedDurationSec = 10.0, videoWidth = 1920))
        // Video not yet decoded / audio-only
        assertFalse(isSuspectedDebridPlaceholderClip(isMovie = true, expectedRuntimeMin = 90, loadedDurationSec = 10.0, videoWidth = 0))
    }

    // ── 5. Forced / Foreign-Parts Subtitle Guard ────────────────────────────

    @Test
    fun autoSubtitles_prefersFullDialogueOverForcedOrForeignParts() {
        val embeddedTracks = listOf(
            MediaTrack(id = 1, type = "sub", title = "French", lang = "fre", codec = "subrip", selected = false, forced = false),
            MediaTrack(id = 2, type = "sub", title = "Forced", lang = "eng", codec = "subrip", selected = false, forced = false),
            MediaTrack(id = 3, type = "sub", title = "English", lang = "eng", codec = "subrip", selected = false, forced = false)
        )
        val picked = matchSubtitleTrackForLanguage(embeddedTracks, "en")
        assertNotNull(picked)
        assertEquals(3, picked?.id)

        // Falls back to forced track only when no full track exists
        val onlyForced = listOf(
            MediaTrack(id = 2, type = "sub", title = "Forced", lang = "eng", codec = "subrip", selected = false, forced = true)
        )
        assertEquals(2, matchSubtitleTrackForLanguage(onlyForced, "en")?.id)

        // Online candidate ranking penalizes Foreign Parts Only / Forced / Signs even with higher rating
        val foreignParts = SubtitleCandidate(
            id = "sub_foreign",
            language = "EN",
            releaseName = "Burnt.2015.1080p.BluRay.Foreign.Parts.Only.srt",
            downloadUrl = "https://dl.subdl.com/1.zip",
            hearingImpaired = false,
            rating = 9.9,
            provider = "SubDL"
        )
        val fullDialogue = SubtitleCandidate(
            id = "sub_full",
            language = "EN",
            releaseName = "Burnt.2015.1080p.BluRay.x264-SPARKS.srt",
            downloadUrl = "https://dl.subdl.com/2.zip",
            hearingImpaired = false,
            rating = 5.0,
            provider = "SubDL"
        )
        assertTrue(SubtitleDownloadClient.isForcedOrPartialReleaseName(foreignParts.releaseName))
        assertFalse(SubtitleDownloadClient.isForcedOrPartialReleaseName(fullDialogue.releaseName))

        val ranked = SubtitleDownloadClient.rankSubtitleCandidates(listOf(foreignParts, fullDialogue))
        assertEquals("sub_full", ranked.first().id)
    }
}
