package com.glassplayer.tv.hub.data

import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * movieDetails falls back to TMDB's /similar only when the inline data gives nothing to rank. Served by
 * a canned HTTP interceptor (the client's own seam), so nothing leaves the test.
 */
class TmdbSimilarFallbackTest {

    private val base = "https://tmdb.test/3"
    private val similarPath = "/3/movie/1/similar"

    /** Canned bodies by request path; any other path gets an empty object. Every request path is recorded. */
    private class Canned(private val bodies: Map<String, String>) {
        val requested = CopyOnWriteArrayList<String>()
        val client: OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
            requested += chain.request().url.encodedPath
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body((bodies[chain.request().url.encodedPath] ?: "{}").toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
    }

    private fun tmdbWith(canned: Canned) = TmdbClient(
        apiKeyProvider = { "test-key" },
        baseUrl = base,
        httpClient = canned.client,
        cinemetaBaseUrl = "https://cinemeta.test",
        todayProvider = { LocalDate.of(2026, 12, 23) },
        diskCache = null,
        languageProvider = { "en-US" }
    )

    private val movie = """{"id":1,"title":"Source","release_date":"2001-06-01","overview":"o","vote_average":7.1,"vote_count":50,"genres":[]}"""

    private fun similarItem(id: Int, title: String) =
        """{"id":$id,"title":"$title","release_date":"2003-01-01","vote_average":7.0,"vote_count":40,"genre_ids":[]}"""

    @Test
    fun asksTmdbForSimilarTitlesWhenTheDetailsCarryNoRecommendationsObject() = runBlocking {
        val canned = Canned(
            mapOf(
                "/3/movie/1" to movie, // no "recommendations" object and no inline "similar"
                similarPath to """{"results":[${similarItem(11, "Alpha")},${similarItem(12, "Beta")}]}"""
            )
        )
        val result = tmdbWith(canned).movieDetails(1)
        assertTrue("the similar fallback must run", similarPath in canned.requested)
        assertEquals(setOf(11, 12), result.recommendations.map { it.tmdbId }.toSet())
    }

    @Test
    fun doesNotRequestSimilarTitlesWhenTheInlineSimilarAlreadyHasResults() = runBlocking {
        val canned = Canned(
            mapOf(
                "/3/movie/1" to movie.replace("\"genres\":[]", "\"genres\":[],\"similar\":{\"results\":[${similarItem(21, "Inline")}]}")
            )
        )
        val result = tmdbWith(canned).movieDetails(1)
        assertFalse("inline similar titles are used without another request", similarPath in canned.requested)
        assertTrue(result.recommendations.isNotEmpty())
    }
}
