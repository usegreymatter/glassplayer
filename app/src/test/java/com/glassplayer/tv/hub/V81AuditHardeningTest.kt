package com.glassplayer.tv.hub

import com.glassplayer.tv.ENGINE_MEDIA3
import com.glassplayer.tv.ENGINE_MPV
import com.glassplayer.tv.MediaTrack
import com.glassplayer.tv.NIGHT_MODE_SUB_COLOR_HEX
import com.glassplayer.tv.EngineHandoff
import com.glassplayer.tv.PlayerSetting
import com.glassplayer.tv.SUB_BRIGHTNESS
import com.glassplayer.tv.engineLabel
import com.glassplayer.tv.filterTracksByLanguage
import com.glassplayer.tv.hub.data.AllDebridClient
import com.glassplayer.tv.hub.data.PremiumizeClient
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.isSuspectedDebridPlaceholderClip
import com.glassplayer.tv.shouldAutoDownloadSubtitles
import com.glassplayer.tv.shouldDisableSubtitlesOnInit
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V81AuditHardeningTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/$relativePath"),
            File("app/src/main/$relativePath")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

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

    private fun sampleRanked(
        hash: String = "0123456789abcdef0123456789abcdef01234567",
        title: String = "Severance.S02E01.2160p.WEB-DL.mkv",
        source: String = "Torrentio [AD+]",
        directUrl: String? = null
    ): RankedStream = StreamRanker.scoreStream(
        ScraperStream(
            title = title,
            infoHash = hash,
            source = source,
            resolution = "2160p",
            sizeBytes = 6_000_000_000L,
            filename = title,
            directUrl = directUrl
        )
    )

    // ── 1. Expanded ElfHosted / Addon Uncached Proxy Markers ─────────────────

    @Test
    fun streamRanker_isExplicitlyUncachedProxy_catchesAllV81UncachedMarkers() {
        val markers = listOf("📥", "☁️", "❌", "🔴", "🔎")
        markers.forEach { marker ->
            val uncached = ScraperStream(
                title = "$marker Severance.S02E01.2160p.WEB-DL.mkv",
                infoHash = "",
                source = "Comet ElfHosted",
                resolution = "2160p",
                directUrl = "https://comet.elfhosted.com/playback/rd/uncached"
            )
            assertTrue(
                "Expected marker $marker to be detected as explicitly uncached",
                StreamRanker.isExplicitlyUncachedProxy(uncached)
            )
        }

        // Explicit cached badge overrides uncached marker
        val cachedOverride = ScraperStream(
            title = "⚡ ☁️ Severance.S02E01.2160p.WEB-DL.mkv",
            infoHash = "",
            source = "Comet ElfHosted",
            resolution = "2160p",
            directUrl = "https://comet.elfhosted.com/playback/rd/cached"
        )
        assertFalse(StreamRanker.isExplicitlyUncachedProxy(cachedOverride))
    }

    // ── 2. Placeholder Clip Detection on Movies AND TV Episodes ──────────────

    @Test
    fun isSuspectedDebridPlaceholderClip_detectsMoviesAndTvEpisodes_ignoresNormalAndShorts() {
        // 10s placeholder clip on a 105-min movie
        assertTrue(
            isSuspectedDebridPlaceholderClip(
                isMovie = true,
                expectedRuntimeMin = 105,
                loadedDurationSec = 10.0,
                videoWidth = 1920
            )
        )
        // 10s placeholder clip on a 45-min TV episode
        assertTrue(
            isSuspectedDebridPlaceholderClip(
                isMovie = false,
                expectedRuntimeMin = 45,
                loadedDurationSec = 10.0,
                videoWidth = 1920
            )
        )
        // 10s placeholder clip on a 22-min sitcom episode
        assertTrue(
            isSuspectedDebridPlaceholderClip(
                isMovie = false,
                expectedRuntimeMin = 22,
                loadedDurationSec = 10.0,
                videoWidth = 1280
            )
        )
        // Normal 45-min TV episode
        assertFalse(
            isSuspectedDebridPlaceholderClip(
                isMovie = false,
                expectedRuntimeMin = 45,
                loadedDurationSec = 2700.0,
                videoWidth = 1920
            )
        )
        // 5-min short episode / webisode
        assertFalse(
            isSuspectedDebridPlaceholderClip(
                isMovie = false,
                expectedRuntimeMin = 5,
                loadedDurationSec = 10.0,
                videoWidth = 1920
            )
        )
        // 5-min short film
        assertFalse(
            isSuspectedDebridPlaceholderClip(
                isMovie = true,
                expectedRuntimeMin = 5,
                loadedDurationSec = 10.0,
                videoWidth = 1920
            )
        )
    }

    // ── 3. AllDebrid ready=false Short-Circuit ───────────────────────────────

    @Test
    fun allDebridClient_shortCircuitsImmediatelyWhenReadyIsFalse_withoutCallingMagnetStatus() = runBlocking {
        val uncachedHash = "1111111111111111111111111111111111111111"
        val cachedHash = "2222222222222222222222222222222222222222"
        val statusQueriedIds = mutableListOf<String?>()
        val deletedIds = mutableListOf<String?>()
        var uploadCounter = 0

        val mockHttp = mockOkHttpClient { req ->
            val path = req.url.encodedPath
            when {
                path.endsWith("/magnet/upload") -> {
                    uploadCounter += 1
                    val id = if (uploadCounter == 1) 501 else 502
                    val ready = uploadCounter == 2
                    val hash = if (uploadCounter == 1) uncachedHash else cachedHash
                    200 to """
                        {
                          "status": "success",
                          "data": {
                            "magnets": [
                              {"id": $id, "name": "Episode", "hash": "$hash", "ready": $ready}
                            ]
                          }
                        }
                    """.trimIndent()
                }

                path.endsWith("/magnet/status") -> {
                    val form = req.body as okhttp3.FormBody
                    val id = (0 until form.size).firstOrNull { form.name(it) == "id" }?.let(form::value)
                    statusQueriedIds += id
                    200 to """
                        {
                          "status": "success",
                          "data": {
                            "magnets": {
                              "id": 502,
                              "statusCode": 4,
                              "links": [
                                {"filename": "Severance.S02E01.2160p.WEB-DL.mkv", "size": 6000000000, "link": "https://alldebrid.com/f/ep502"}
                              ]
                            }
                          }
                        }
                    """.trimIndent()
                }

                path.endsWith("/magnet/delete") -> {
                    deletedIds += req.url.queryParameter("id")
                    200 to """{"status": "success", "data": {"message": "Deleted"}}"""
                }

                path.endsWith("/link/unlock") -> 200 to """
                    {
                      "status": "success",
                      "data": {
                        "id": "unlock_502",
                        "filename": "Severance.S02E01.2160p.WEB-DL.mkv",
                        "filesize": 6000000000,
                        "link": "https://cdn.alldebrid.com/dl/ep502.mkv"
                      }
                    }
                """.trimIndent()

                else -> 404 to """{"status": "error"}"""
            }
        }

        val client = AllDebridClient(
            apiKeyProvider = { "ad_key" },
            baseUrl = "https://mock.alldebrid.local/v4",
            httpClient = mockHttp
        )

        val resolved = client.resolveBestCachedStream(
            listOf(sampleRanked(hash = uncachedHash), sampleRanked(hash = cachedHash))
        )

        assertEquals("https://cdn.alldebrid.com/dl/ep502.mkv", resolved.unrestrictedLink.downloadUrl)
        assertFalse(
            "AllDebrid must NOT call /magnet/status for id=501 when ready == false",
            statusQueriedIds.contains("501")
        )
        assertEquals(listOf("502"), statusQueriedIds)
        assertEquals(listOf("501"), deletedIds)
    }

    // ── 4. Premiumize Direct-Link Short-Circuit ──────────────────────────────

    @Test
    fun premiumizeClient_unrestrictDirectLink_shortCircuitsDirectHttpsUrls() = runBlocking {
        var httpCalls = 0
        val mockHttp = mockOkHttpClient {
            httpCalls += 1
            500 to """{"status": "error", "message": "Should not be called for direct https URL"}"""
        }

        val client = PremiumizeClient(
            apiKeyProvider = { "pm_key" },
            baseUrl = "https://mock.premiumize.local/api",
            httpClient = mockHttp
        )

        val directUrl = "https://cdn.premiumize.me/dl/Severance.S02E01.mkv"
        val result = client.unrestrictDirectLink(directUrl)
        assertTrue(result.isSuccess)
        assertEquals(directUrl, result.getOrNull())
        assertEquals(0, httpCalls)
    }

    // ── 5. Subtitle Prefs & Language Filter Hardening ────────────────────────

    @Test
    fun subtitleAutoDownloadAndInitOffGuards_behaveAsExpected() {
        val forcedSub = MediaTrack(id = 1, type = "sub", title = "English (Forced)", lang = "eng", codec = "subrip", selected = false, forced = true)
        val fullSub = MediaTrack(id = 2, type = "sub", title = "English", lang = "eng", codec = "subrip", selected = false, forced = false)
        assertTrue(shouldAutoDownloadSubtitles(forcedSub, autoDownloadSubtitles = true))
        assertFalse(shouldAutoDownloadSubtitles(fullSub, autoDownloadSubtitles = true))
        assertFalse(shouldAutoDownloadSubtitles(null, autoDownloadSubtitles = false))

        assertTrue(shouldDisableSubtitlesOnInit(EngineHandoff(), "off"))
        assertFalse(shouldDisableSubtitlesOnInit(EngineHandoff(subLang = "ar"), "off"))
        assertTrue(shouldDisableSubtitlesOnInit(EngineHandoff(subtitlesOff = true), "en"))

        val arabicSub = MediaTrack(id = 3, type = "sub", title = "Arabic", lang = "ara", codec = "subrip", selected = false, forced = false)
        val filtered = filterTracksByLanguage(
            tracks = listOf(fullSub, arabicSub),
            preferredLanguages = setOf("en"),
            extraKeepLang = "ar"
        )
        assertEquals(2, filtered.size)
        assertTrue(filtered.any { it.lang == "ara" })
    }

    // ── 6. Source Invariants ─────────────────────────────────────────────────

    @Test
    fun sourceInvariants_v81QuickFixFontsAndRetryControlsPresent() {
        val overlaySrc = readAppSource("java/com/glassplayer/tv/MinimalGlassOverlay.kt")
        assertTrue(
            "MinimalGlassOverlay.kt must include QuickFixEngine in settingsSheetRows",
            overlaySrc.contains("SettingsSheetRow.QuickFixEngine")
        )

        val mpvSrc = readAppSource("java/com/glassplayer/tv/MpvEngine.kt")
        assertTrue(
            "MpvEngine.kt must include NotoNaskhArabic-VF.ttf for Android 12-15 variable Arabic fonts",
            mpvSrc.contains("NotoNaskhArabic-VF.ttf")
        )

        val detailSrc = readAppSource("java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt")
        assertTrue(
            "HubDetailScreen.kt must render Retry Streams recovery control",
            detailSrc.contains("label = stringResource(R.string.detail_retry_streams)") &&
                readAppSource("res/values/strings_d6_detail.xml")
                    .contains("<string name=\"detail_retry_streams\">Retry Streams</string>")
        )

        assertEquals("Video Mode", PlayerSetting.ENGINE.label)
        assertEquals("Late-Night Audio", PlayerSetting.NIGHT_MODE.label)
        assertEquals("Fast", engineLabel(ENGINE_MEDIA3))
        assertEquals("Compatibility", engineLabel(ENGINE_MPV))
        assertEquals("#F5FFFFFF", SUB_BRIGHTNESS.first().second)
        assertEquals("#EBECE5D8", NIGHT_MODE_SUB_COLOR_HEX)
    }
}
