package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CinemetaFallback
import com.glassplayer.tv.hub.data.TmdbClient
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemetaFallbackStressTest {

    @Test
    fun tmdbClient_withNoApiKey_automaticallyLoadsCinemetaCatalogSearchDetailsAndSeasons() = runBlocking {
        val jsonType = "application/json".toMediaType()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val (code, body) = when (path) {
                    "/catalog/movie/top.json" -> 200 to """
                        {
                          "metas": [
                            {
                              "id": "tt15239678",
                              "type": "movie",
                              "name": "Dune: Part Two",
                              "releaseInfo": "2024",
                              "imdbRating": "8.5",
                              "poster": "https://images.metahub.space/poster/medium/tt15239678/img",
                              "background": "https://images.metahub.space/background/medium/tt15239678/img",
                              "logo": "https://images.metahub.space/logo/medium/tt15239678/img",
                              "description": "Paul Atreides unites with Chani and the Fremen."
                            }
                          ]
                        }
                    """.trimIndent()
                    "/catalog/movie/top/search=Severance.json" -> 200 to """{"metas":[]}"""
                    "/catalog/series/top/search=Severance.json" -> 200 to """
                        {
                          "metas": [
                            {
                              "id": "tt11280740",
                              "type": "series",
                              "name": "Severance",
                              "releaseInfo": "2022-",
                              "imdbRating": "8.7",
                              "poster": "https://images.metahub.space/poster/medium/tt11280740/img"
                            }
                          ]
                        }
                    """.trimIndent()
                    "/meta/series/tt11280740.json" -> 200 to """
                        {
                          "meta": {
                            "id": "tt11280740",
                            "type": "series",
                            "name": "Severance",
                            "releaseInfo": "2022-",
                            "imdbRating": "8.7",
                            "director": ["Ben Stiller"],
                            "cast": ["Adam Scott", "Britt Lower"],
                            "videos": [
                              {"season": 1, "episode": 1, "name": "Good News About Hell", "overview": "Mark leads a team.", "released": "2022-02-18T00:00:00.000Z"},
                              {"season": 1, "episode": 2, "name": "Half Loop", "overview": "Helly adjusts.", "released": "2022-02-18T00:00:00.000Z"},
                              {"season": 2, "episode": 1, "name": "Hello, Ms. Cobel", "overview": "Mark returns.", "released": "2025-01-17T00:00:00.000Z"}
                            ]
                          }
                        }
                    """.trimIndent()
                    else -> 404 to "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(jsonType))
                    .build()
            }
            .build()

        val client = TmdbClient(
            apiKeyProvider = { null },
            httpClient = mockHttp,
            cinemetaBaseUrl = "https://cinemeta.test"
        )

        // 1. Trending movies work with zero TMDB key
        val movies = client.trending("movie")
        assertEquals(1, movies.size)
        val dune = movies.first()
        assertEquals("Dune: Part Two", dune.title)
        assertEquals("tt15239678", dune.imdbId)
        assertTrue(dune.tmdbId < 0)
        assertEquals(CinemetaFallback.syntheticTmdbId("tt15239678"), dune.tmdbId)
        assertEquals("https://images.metahub.space/poster/medium/tt15239678/img", dune.posterUrl())
        assertEquals("https://images.metahub.space/logo/medium/tt15239678/img", dune.logoUrl())
        assertEquals("tt15239678", client.getImdbId("movie", dune.tmdbId))

        // 2. Search works with zero TMDB key
        val search = client.searchMulti("Severance")
        assertEquals(1, search.size)
        val sev = search.first()
        assertEquals("tv", sev.mediaType)
        assertEquals("tt11280740", sev.imdbId)

        // 3. TV details + Season episodes work with zero TMDB key
        val details = client.tvDetails(sev.tmdbId)
        assertEquals("Ben Stiller", details.director)
        assertEquals(2, details.seasons.size)
        assertEquals(2, details.cast.size)

        val s1 = client.seasonEpisodes(sev.tmdbId, 1)
        assertEquals(2, s1.size)
        assertEquals("Good News About Hell", s1[0].title)
        assertEquals("Half Loop", s1[1].title)

        val s2 = client.seasonEpisodes(sev.tmdbId, 2)
        assertEquals(1, s2.size)
        assertEquals("Hello, Ms. Cobel", s2[0].title)
    }
}
