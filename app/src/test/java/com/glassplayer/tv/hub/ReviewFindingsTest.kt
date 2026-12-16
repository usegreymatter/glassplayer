package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.AllDebridClient
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.ScraperStream
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Regressions for the cross-family review of the v8.9.0 audit fixes. */
class ReviewFindingsTest {

    private fun http(handler: (Request) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val (code, body) = handler(chain.request())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("x")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

    private fun ranked(hashChar: Char = 'a') = RankedStream(
        stream = ScraperStream(title = "Movie.mkv", infoHash = hashChar.toString().repeat(40), source = "test"),
        score = 1
    )

    // ── Real-Debrid cloud lookups must not hide an outage ───────────────────

    private class RdRun(val magnetUploads: Int, val error: Throwable?)

    private fun realDebridRun(handler: (path: String) -> Pair<Int, String>?): RdRun {
        var uploads = 0
        val client = RealDebridClient(
            keyStore = V51DedupAndCreditsTest.FakeRdStore(),
            apiBaseUrl = "https://mock.rd.local",
            httpClient = http { req ->
                val path = req.url.encodedPath
                if (path.endsWith("/torrents/addMagnet")) {
                    uploads++
                    404 to """{"error":"nope","error_code":7}"""
                } else {
                    handler(path) ?: (200 to "[]")
                }
            },
            magnetPollDelayMs = 1L
        )
        val error = runBlocking {
            runCatching { client.resolveBestCachedStream(listOf(ranked('a'), ranked('b'))) }.exceptionOrNull()
        }
        return RdRun(uploads, error)
    }

    private val cloudHit =
        """[{"id":"T1","hash":"${"a".repeat(40)}","status":"downloaded","filename":"Movie.mkv","links":["x"]}]"""

    @Test
    fun realDebrid_cloudListOutageStopsBeforeAnyMagnetUpload() {
        val busy = realDebridRun { 503 to "Service Unavailable" }
        assertEquals(0, busy.magnetUploads)
        assertEquals(503, (busy.error as DebridException).httpCode)

        val offline = realDebridRun { throw IOException("unreachable") }
        assertEquals(0, offline.magnetUploads)
        assertEquals("unreachable", offline.error?.message)
    }

    @Test
    fun realDebrid_cloudInfoOutageStopsBeforeAnyMagnetUpload() {
        val busy = realDebridRun { path ->
            if (path.contains("/torrents/info/")) 503 to "Service Unavailable" else 200 to cloudHit
        }
        assertEquals(0, busy.magnetUploads)

        val offline = realDebridRun { path ->
            if (path.contains("/torrents/info/")) throw IOException("unreachable") else 200 to cloudHit
        }
        assertEquals(0, offline.magnetUploads)
    }

    @Test
    fun realDebrid_missingCloudTorrentStillUploadsTheMagnet() {
        val run = realDebridRun { path ->
            if (path.contains("/torrents/info/")) 404 to """{"error":"gone","error_code":7}""" else 200 to cloudHit
        }
        assertEquals(2, run.magnetUploads)
    }

    // ── AllDebrid file tree keeps folder names ──────────────────────────────

    @Test
    fun allDebrid_picksTheEpisodeByFolderWhenBasenamesCollide() = runBlocking {
        val unlocked = mutableListOf<String>()
        val files = """
            {"status":"success","data":{"magnets":[{"id":7,"files":[{"n":"Show","e":[
              {"n":"S01E01","e":[{"n":"video.mkv","s":1000000000,"l":"https://alldebrid.com/f/one"}]},
              {"n":"S01E02","e":[{"n":"video.mkv","s":2000000000,"l":"https://alldebrid.com/f/two"}]}
            ]}]}]}}
        """.trimIndent()
        val client = AllDebridClient(
            apiKeyProvider = { "ad_key" },
            baseUrl = "https://mock.ad.local/v4",
            httpClient = http { req ->
                200 to when (req.url.encodedPath) {
                    "/v4/magnet/upload" -> """{"status":"success","data":{"magnets":[{"id":7,"ready":true}]}}"""
                    "/v4.1/magnet/status" ->
                        """{"status":"success","data":{"magnets":[{"id":7,"statusCode":4,"filename":"Show"}]}}"""
                    "/v4/magnet/files" -> files
                    "/v4/link/unlock" -> {
                        unlocked += req.url.queryParameter("link").orEmpty()
                        """{"status":"success","data":{"link":"https://cdn.alldebrid.com/dl/ep.mkv"}}"""
                    }
                    else -> """{"status":"success","data":{}}"""
                }
            }
        )

        client.resolveBestCachedStream(listOf(ranked()), season = 1, episode = 1)

        assertEquals(listOf("https://alldebrid.com/f/one"), unlocked)
        assertTrue(client.getTorrentDetails("7").getOrThrow().files.any { it.path == "Show/S01E02/video.mkv" })
    }
}
