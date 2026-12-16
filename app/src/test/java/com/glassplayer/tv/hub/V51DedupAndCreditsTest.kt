package com.glassplayer.tv.hub

import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.findCreditsChapterStartSec
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.ScraperStream
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class V51DedupAndCreditsTest {

    internal class FakeRdStore(
        private var creds: HubCredentials = HubCredentials(rdAccessToken = "test-rd-token")
    ) : CredentialStore {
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
        ) = Unit
    }

    @Test
    fun findCreditsChapterStartSec_detectsEndCreditsAndIgnoresOpeningCredits() {
        val durationSec = 3000.0 // 50 minutes
        val chapters = listOf(
            MediaChapter(index = 0, title = "Opening Credits", timeSec = 60.0),
            MediaChapter(index = 1, title = "Act I", timeSec = 300.0),
            MediaChapter(index = 2, title = "End Credits", timeSec = 2760.0) // 92%
        )
        assertEquals(2760.0, findCreditsChapterStartSec(chapters, durationSec)!!, 0.01)

        val earlyOnly = listOf(
            MediaChapter(index = 0, title = "Opening Credits", timeSec = 60.0),
            MediaChapter(index = 1, title = "Ending Scene", timeSec = 1500.0) // 50%, too early
        )
        assertNull(findCreditsChapterStartSec(earlyOnly, durationSec))

        val outro = listOf(
            MediaChapter(index = 0, title = "Outro", timeSec = 2520.0) // 84%
        )
        assertEquals(2520.0, findCreditsChapterStartSec(outro, durationSec)!!, 0.01)
    }

    @Test
    fun resolveBestCachedStream_reusesExistingDownloadedTorrentWithoutAddMagnet() = runBlocking {
        val addMagnetCalls = AtomicInteger(0)
        val jsonMediaType = "application/json".toMediaType()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val query = req.url.encodedQuery.orEmpty()
                val (code, body) = when {
                    path == "/torrents" && query.startsWith("limit=") -> 200 to
                        """[{"id":"EXISTING_T1","filename":"Movie.2026.2160p.mkv","hash":"abcdef1234567890abcdef1234567890abcdef12","bytes":10000000000,"status":"downloaded","links":["https://rd.example/link1"]}]"""
                    path.startsWith("/torrents/addMagnet") -> {
                        addMagnetCalls.incrementAndGet()
                        500 to """{"error":"should_not_be_called"}"""
                    }
                    path == "/torrents/info/EXISTING_T1" -> 200 to
                        """{
                            "id":"EXISTING_T1",
                            "filename":"Movie.2026.2160p.mkv",
                            "hash":"abcdef1234567890abcdef1234567890abcdef12",
                            "status":"downloaded",
                            "files":[{"id":1,"path":"/Movie.2026.2160p.mkv","bytes":10000000000,"selected":1}],
                            "links":["https://rd.example/link1"]
                        }"""
                    path.startsWith("/unrestrict/link") -> 200 to
                        """{"id":"U1","filename":"Movie.2026.2160p.mkv","download":"https://cdn.rd.example/movie.mkv","filesize":10000000000}"""
                    else -> 404 to "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(body.toResponseBody(jsonMediaType))
                    .build()
            }
            .build()

        val client = RealDebridClient(
            keyStore = FakeRdStore(),
            apiBaseUrl = "https://mock.rd.local",
            httpClient = mockHttp,
            magnetPollDelayMs = 10L
        )
        val candidate = RankedStream(
            stream = ScraperStream(
                infoHash = "ABCDEF1234567890ABCDEF1234567890ABCDEF12",
                title = "Movie.2026.2160p.DV.Atmos",
                source = "Addon"
            ),
            score = 100
        )
        val result = client.resolveBestCachedStream(listOf(candidate), maxAttempts = 2)
        assertEquals("https://cdn.rd.example/movie.mkv", result.unrestrictedLink.downloadUrl)
        assertEquals("Existing downloaded torrent must be reused without addMagnet", 0, addMagnetCalls.get())
        assertTrue(result.unrestrictedLink.filename.contains("Movie.2026"))
    }
}
