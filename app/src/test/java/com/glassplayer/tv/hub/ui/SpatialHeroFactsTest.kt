package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpatialHeroFactsTest {
    private fun meta(
        year: Int? = 2024,
        runtime: Int? = 166,
        genres: List<String> = listOf("Sci-Fi", "Adventure", "Drama"),
        rating: Double = 8.1,
        type: String = "movie"
    ) = MediaItemMeta(tmdbId = 1, mediaType = type, title = "Dune", year = year, runtimeMin = runtime, genres = genres, rating = rating)

    @Test
    fun runtimeSplitsIntoHoursAndMinutes() {
        assertEquals(2 to 46, runtimeHoursMinutes(166))
        assertEquals(0 to 45, runtimeHoursMinutes(45))
        assertEquals(1 to 0, runtimeHoursMinutes(60))
        assertNull(runtimeHoursMinutes(0))
        assertNull(runtimeHoursMinutes(null))
        assertNull(runtimeHoursMinutes(-5))
    }

    @Test
    fun factsKeepOnlyWhatTheModelHas() {
        val f = heroFacts(meta())
        assertEquals(2024, f.year)
        assertEquals(166, f.runtimeMin)
        assertEquals(listOf("Sci-Fi", "Adventure"), f.genres)
        assertEquals(8.1, f.rating!!, 0.0)
        assertEquals(false, f.isTv)
    }

    @Test
    fun missingOrZeroValuesAreDropped() {
        val f = heroFacts(meta(year = null, runtime = 0, genres = listOf(" ", ""), rating = 0.0, type = "tv"))
        assertNull(f.year)
        assertNull(f.runtimeMin)
        assertEquals(emptyList<String>(), f.genres)
        assertNull(f.rating)
        assertEquals(true, f.isTv)
    }
}
