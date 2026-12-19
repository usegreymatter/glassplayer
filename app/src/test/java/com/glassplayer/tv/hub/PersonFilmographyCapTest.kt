package com.glassplayer.tv.hub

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
import java.time.LocalDate

/** Type and timeframe filters run before any size limit, so popular TV credits cannot crowd out films. */
class PersonFilmographyCapTest {

    private fun tv(id: Int, popularity: Double, character: String = "Lead", year: Int = 2020) =
        """{"id":$id,"media_type":"tv","name":"Show $id","first_air_date":"$year-01-01",""" +
            """"popularity":$popularity,"character":"$character","genre_ids":[18]}"""

    private fun film(id: Int, popularity: Double, year: Int = 2015, adult: Boolean = false) =
        """{"id":$id,"media_type":"movie","title":"Film $id","release_date":"$year-01-01",""" +
            """"popularity":$popularity,"character":"Lead","genre_ids":[18],"adult":$adult}"""

    private fun client(cast: List<String>): TmdbClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val json = when {
                url.contains("/search/person") ->
                    """{"results":[{"id":7,"name":"Jane Doe","known_for_department":"Acting","profile_path":"/jane.jpg"}]}"""
                url.contains("/person/7/combined_credits") -> """{"cast":[${cast.joinToString(",")}],"crew":[]}"""
                else -> """{"results":[]}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return TmdbClient(
            apiKeyProvider = { "test-key" },
            baseUrl = "https://mock.tmdb.local/3",
            httpClient = http,
            todayProvider = { LocalDate.of(2026, 12, 1) }
        )
    }

    /** 60 TV credits, every one more popular than any of the 30 films. */
    private val tvHeavy = (1..60).map { tv(it, 1000.0 - it) } + (101..130).map { film(it, 200.0 - it) }

    @Test
    fun moviesQueryReturnsEveryFilmBehindSixtyMorePopularShows() = runBlocking {
        val result = client(tvHeavy).searchPersonFilmography("movies with Jane Doe", mediaTypeFilter = "movie")!!
        assertEquals((101..130).toList(), result.credits.map { it.tmdbId })
        assertEquals(30, result.filmCount)
        assertEquals(60, result.showCount)
        assertEquals("/jane.jpg", result.profilePath)
    }

    @Test
    fun typeFilterRunsBeforeASmallLimit() = runBlocking {
        val result = client(tvHeavy)
            .searchPersonFilmography("movies with Jane Doe", limit = 40, mediaTypeFilter = "movie")!!
        assertEquals(30, result.credits.size)
    }

    @Test
    fun unfilteredAnswerKeepsBothTypesForTheTabs() = runBlocking {
        val result = client(tvHeavy).searchPersonFilmography("Jane Doe")!!
        assertEquals(30, result.credits.count { !it.isTv })
        assertEquals(60, result.credits.count { it.isTv })
    }

    @Test
    fun limitCountsEachTypeSeparatelyAndCountsIgnoreIt() = runBlocking {
        val cast = (1..130).map { tv(it, 5000.0 - it) } + (1001..1125).map { film(it, 2000.0 - it) }
        val result = client(cast).searchPersonFilmography("Jane Doe")!!
        assertEquals(120, result.credits.count { it.isTv })
        assertEquals(120, result.credits.count { !it.isTv })
        assertEquals(130, result.showCount)
        assertEquals(125, result.filmCount)
    }

    @Test
    fun timeframeRunsBeforeTheLimit() = runBlocking {
        val cast = (1..50).map { film(it, 900.0 - it, year = 1999) } + (101..105).map { film(it, 10.0, year = 2024) }
        val result = client(cast).searchPersonFilmography("Jane Doe", limit = 10, minYear = 2020, maxYear = 2026)!!
        assertEquals((101..105).toSet(), result.credits.map { it.tmdbId }.toSet())
        // The header counts describe the same timeframe as the list under them.
        assertEquals(5, result.filmCount)
        assertEquals(0, result.showCount)
    }

    @Test
    fun selfAppearancesAndKidsAdultTitlesStayOut() = runBlocking {
        val cast = listOf(tv(1, 90.0, character = "Self"), tv(2, 80.0), film(3, 70.0, adult = true), film(4, 60.0))
        val result = client(cast).searchPersonFilmography("Jane Doe", kidsMode = true)!!
        assertEquals(listOf(2, 4), result.credits.map { it.tmdbId })
        assertEquals(1, result.filmCount)
        assertEquals(1, result.showCount)
        assertTrue(result.credits.none { it.tmdbId == 3 })
    }
}
