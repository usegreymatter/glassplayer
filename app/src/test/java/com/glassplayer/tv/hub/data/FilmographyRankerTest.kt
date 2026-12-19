package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** Modelled on John Goodman: one-off spots on very popular shows must not outrank the roles they are known for. */
class FilmographyRankerTest {

    private fun tv(id: Int, title: String, popularity: Double, episodes: Int?) =
        FilmCredit(MediaItemMeta(tmdbId = id, mediaType = "tv", title = title), popularity, 100, episodeCount = episodes)

    private fun film(id: Int, title: String, popularity: Double, order: Int?) =
        FilmCredit(MediaItemMeta(tmdbId = id, mediaType = "movie", title = title), popularity, 100, castOrder = order)

    private val goodman = listOf(
        tv(1, "The Simpsons", 600.0, 1),
        tv(2, "The West Wing", 150.0, 2),
        tv(3, "King of the Hill", 140.0, 2),
        tv(4, "Futurama", 300.0, 1),
        tv(5, "Roseanne", 60.0, 222),
        film(6, "The Big Lebowski", 40.0, 3),
        film(7, "Monsters, Inc.", 90.0, 2)
    )

    @Test
    fun mainRolesComeFirstAndOneOffSpotsAfterThem() {
        assertEquals(
            listOf(
                "Monsters, Inc.", "Roseanne", "The Big Lebowski",
                "The Simpsons", "Futurama", "The West Wing", "King of the Hill"
            ),
            FilmographyRanker.rank(goodman).map { it.title }
        )
    }

    @Test
    fun minorFilmRolesAndShortRunsAreWeightedDown() {
        val ranked = FilmographyRanker.rank(
            listOf(
                film(1, "Cameo film", 100.0, 20), // 50
                tv(2, "Arc", 100.0, 4), // 40
                film(3, "Lead film", 60.0, 5), // 60
                tv(4, "Regular", 55.0, 5), // 55
                tv(5, "Unknown count", 45.0, null) // 45
            )
        )
        assertEquals(listOf("Lead film", "Regular", "Cameo film", "Unknown count", "Arc"), ranked.map { it.title })
    }

    @Test
    fun aShowListedOncePerCharacterAddsUpItsEpisodes() {
        val ranked = FilmographyRanker.rank(
            listOf(tv(1, "Two voices", 10.0, 2), tv(1, "Two voices", 10.0, 3), tv(2, "Guest", 500.0, 1))
        )
        assertEquals(listOf("Two voices", "Guest"), ranked.map { it.title })
    }

    @Test
    fun theRankingReadsEpisodeCountAndCastOrderFromTmdb() {
        val json = org.json.JSONObject(
            """{"cast":[
                {"id":1,"media_type":"tv","episode_count":1,"popularity":600.0,"character":"Sid (voice)"},
                {"id":2,"media_type":"tv","episode_count":222,"popularity":60.0,"character":"Dan"},
                {"id":3,"media_type":"movie","order":30,"popularity":100.0,"character":"Cop"},
                {"id":4,"media_type":"movie","order":3,"popularity":55.0,"character":"Walter"}
            ]}"""
        )
        val result = rankPersonCredits(
            creditsJson = json,
            kidsMode = false,
            directorIntent = false,
            includeDirectorCrew = false,
            today = LocalDate.of(2026, 12, 1),
            limit = 120,
            mediaTypeFilter = null,
            minYear = null,
            maxYear = null,
            parse = { obj, type -> MediaItemMeta(tmdbId = obj.getInt("id"), mediaType = type, title = "t") }
        )
        assertEquals(listOf(2, 4, 3, 1), result.credits.map { it.tmdbId })
        assertEquals(2, result.showCount)
        assertEquals(2, result.filmCount)
    }
}
