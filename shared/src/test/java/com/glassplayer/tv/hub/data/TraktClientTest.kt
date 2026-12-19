package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.TimeUnit

class TraktClientTest {
    private val auth = MockWebServer()
    private val api = MockWebServer()
    private lateinit var client: TraktClient

    @Before
    fun setUp() {
        auth.start()
        api.start()
        client = TraktClient(
            baseUrl = api.url("/").toString().trimEnd('/'),
            authBaseUrl = auth.url("/").toString().trimEnd('/')
        )
    }

    @After
    fun tearDown() {
        auth.shutdown()
        api.shutdown()
    }

    private fun MockWebServer.reply(body: String = "{}", code: Int = 200) =
        enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun MockWebServer.next(): RecordedRequest =
        takeRequest(5, TimeUnit.SECONDS) ?: throw AssertionError("no request reached the server")

    private fun RecordedRequest.json() = JSONObject(body.readUtf8())

    private val tokens = """{"access_token":"a2","refresh_token":"r2","expires_in":100}"""

    @Test
    fun deviceCodeUsesAuthHostAndResponseUrl() = runBlocking {
        auth.reply("""{"device_code":"d","user_code":"U","verification_url":"https://example.test/go"}""")
        val code = client.requestDeviceCode("cid")
        assertEquals("https://example.test/go", code.verificationUrl)
        assertEquals("/oauth/device/code", auth.next().path)
        assertEquals(0, api.requestCount)
    }

    @Test
    fun deviceCodeFallsBackToAuthActivatePage() = runBlocking {
        auth.reply("""{"device_code":"d","user_code":"U"}""")
        assertEquals("https://auth.trakt.tv/activate", client.requestDeviceCode("cid").verificationUrl)
    }

    @Test
    fun pollSendsSecretOnlyWhenSet() = runBlocking {
        for (secret in listOf(null, "", "  ")) {
            auth.reply(tokens)
            assertEquals("a2", client.pollDeviceToken("cid", secret, "dev")?.accessToken)
            val request = auth.next()
            assertEquals("/oauth/device/token", request.path)
            assertFalse(request.json().has("client_secret"))
        }
        auth.reply(tokens)
        client.pollDeviceToken("cid", "sec", "dev")
        assertEquals("sec", auth.next().json().getString("client_secret"))
    }

    @Test
    fun pollPendingIsNull() = runBlocking {
        auth.reply(code = 400)
        assertNull(client.pollDeviceToken("cid", null, "dev"))
    }

    @Test
    fun refreshWithAndWithoutSecret() = runBlocking {
        auth.reply(tokens)
        assertEquals("r2", client.refreshToken("cid", null, "r1").refreshToken)
        val bare = auth.next()
        assertEquals("/oauth/token", bare.path)
        val bareBody = bare.json()
        assertFalse(bareBody.has("client_secret"))
        assertEquals("refresh_token", bareBody.getString("grant_type"))

        auth.reply(tokens)
        client.refreshToken("cid", "sec", "r1")
        assertEquals("sec", auth.next().json().getString("client_secret"))
    }

    @Test
    fun refreshFailureThrowsWithHttpCode() = runBlocking {
        auth.reply(code = 401)
        try {
            client.refreshToken("cid", null, "r1")
            fail("expected TraktException")
        } catch (e: TraktException) {
            assertEquals(401, e.httpCode)
        }
    }

    @Test
    fun revokeWithAndWithoutSecret() = runBlocking {
        auth.reply()
        client.revoke("cid", "tok")
        val bare = auth.next()
        assertEquals("/oauth/revoke", bare.path)
        val bareBody = bare.json()
        assertEquals("tok", bareBody.getString("token"))
        assertFalse(bareBody.has("client_secret"))

        auth.reply()
        client.revoke("cid", "tok", "sec")
        assertEquals("sec", auth.next().json().getString("client_secret"))
    }

    @Test
    fun watchlistAddAndRemoveBodies() = runBlocking {
        api.reply(code = 201)
        client.addToWatchlist("cid", "at", 7, "movie")
        val add = api.next()
        assertEquals("/sync/watchlist", add.path)
        assertEquals("Bearer at", add.getHeader("Authorization"))
        assertEquals(7, add.json().getJSONArray("movies").getJSONObject(0).getJSONObject("ids").getInt("tmdb"))

        api.reply()
        client.removeFromWatchlist("cid", "at", 9, "tv")
        val remove = api.next()
        assertEquals("/sync/watchlist/remove", remove.path)
        assertEquals(9, remove.json().getJSONArray("shows").getJSONObject(0).getJSONObject("ids").getInt("tmdb"))
        assertEquals(0, auth.requestCount)
    }

    @Test
    fun historyBodyForMovieHasUtcWatchedAt() = runBlocking {
        val before = Instant.now().minusSeconds(2)
        api.reply(code = 201)
        client.markWatched("cid", "at", 7, "movie")
        val request = api.next()
        assertEquals("/sync/history", request.path)
        val movie = request.json().getJSONArray("movies").getJSONObject(0)
        assertEquals(7, movie.getJSONObject("ids").getInt("tmdb"))
        val watchedAt = movie.getString("watched_at")
        assertTrue(watchedAt.endsWith("Z"))
        val at = Instant.parse(watchedAt)
        assertTrue(!at.isBefore(before) && !at.isAfter(Instant.now().plusSeconds(2)))
    }

    @Test
    fun historyBodyForOneEpisodeDoesNotMarkTheWholeShow() = runBlocking {
        api.reply(code = 201)
        client.markWatched("cid", "at", 9, "tv", season = 2, episode = 3)
        val show = api.next().json().getJSONArray("shows").getJSONObject(0)
        assertFalse(show.has("watched_at"))
        val season = show.getJSONArray("seasons").getJSONObject(0)
        assertEquals(2, season.getInt("number"))
        val episode = season.getJSONArray("episodes").getJSONObject(0)
        assertEquals(3, episode.getInt("number"))
        assertTrue(episode.has("watched_at"))
    }

    @Test
    fun playbackProgressKeepsPercentMapping() = runBlocking {
        api.reply(
            """[
              {"type":"movie","progress":40.0,"paused_at":"2023-11-14T22:13:20.000Z",
               "movie":{"title":"M","ids":{"tmdb":7,"imdb":"tt7"}}},
              {"type":"episode","progress":12.5,
               "show":{"title":"S","ids":{"tmdb":9}},"episode":{"season":2,"number":3,"title":"E"}}
            ]"""
        )
        val (movie, episode) = client.pullPlaybackProgress("cid", "at")
        assertEquals("/sync/playback", api.next().path)
        assertEquals(40_000L, movie.positionMs)
        assertEquals(TRAKT_PERCENT_ONLY_DURATION_MS, movie.durationMs)
        assertEquals(1_700_000_000_000L, movie.updatedAtMs)
        assertEquals(true, movie.percentOnly)
        assertEquals("tt7", movie.imdbId)
        assertEquals("tv", episode.mediaType)
        assertEquals(12_500L, episode.positionMs)
        assertEquals(0L, episode.updatedAtMs)
        assertEquals(2, episode.season)
        assertEquals(3, episode.episode)
    }

    @Test
    fun removePlaybackDeletesOnlyTheItemsOfThatTitle() = runBlocking {
        api.reply(
            """[
              {"id":1,"type":"episode","show":{"ids":{"tmdb":9}}},
              {"id":2,"type":"movie","movie":{"ids":{"tmdb":9}}},
              {"id":3,"type":"episode","show":{"ids":{"tmdb":9}}},
              {"id":4,"type":"episode","show":{"ids":{"tmdb":8}}}
            ]"""
        )
        api.reply(code = 204, body = "")
        api.reply(code = 204, body = "")
        assertEquals(2, client.removePlayback("cid", "at", 9, "tv"))
        assertEquals("/sync/playback", api.next().path)
        for (id in listOf(1, 3)) {
            val request = api.next()
            assertEquals("DELETE", request.method)
            assertEquals("/sync/playback/$id", request.path)
        }
        assertEquals(3, api.requestCount)
    }

    @Test
    fun watchlistPullSkipsFailuresUnlessAskedToThrow() = runBlocking {
        api.reply(code = 401)
        api.reply("[]")
        assertTrue(client.pullWatchlist("cid", "at").isEmpty())

        api.reply(code = 401)
        try {
            client.pullWatchlist("cid", "at", failOnError = true)
            fail("expected TraktException")
        } catch (e: TraktException) {
            assertEquals(401, e.httpCode)
        }
    }

    @Test
    fun watchlistPullReadsMoviesAndShows() = runBlocking {
        api.reply("""[{"movie":{"title":"M","year":2001,"ids":{"tmdb":7}}}]""")
        api.reply("""[{"show":{"title":"S","ids":{"tmdb":9}}}]""")
        val items = client.pullWatchlist("cid", "at")
        assertEquals(listOf("movie" to 7, "tv" to 9), items.map { it.mediaType to it.tmdbId })
        assertEquals("/sync/watchlist/movies", api.next().path)
        assertEquals("/sync/watchlist/shows", api.next().path)
    }
}
