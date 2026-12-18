package com.glassplayer.tv.hub.home

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.data.resolveWatchRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRowExtrasTest {
    private val adult = UserProfile(id = "a", name = "Adult")
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)
    private val now = 1_800_000_000_000L

    private fun movie(id: Int, poster: String? = "/p.jpg", date: String? = null, cert: String? = null, genres: List<String> = emptyList()) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "M$id", posterPath = poster, releaseDate = date,
            certification = cert, genres = genres)

    private fun show(id: Int) = MediaItemMeta(tmdbId = id, mediaType = "tv", title = "S$id", posterPath = "/p.jpg")

    @Test
    fun twoSeeds_makeTwoLabelledRows() {
        val recs = seedRecsFromDecks(
            mapOf("byw_movie:1" to listOf(movie(10)), "byw_tv:2" to listOf(movie(11))),
            titleOf = { mapOf("movie:1" to "One", "tv:2" to "Two")[it] }
        )
        val rows = HomeRowBuilder.build(HomeInputs(profile = adult, becauseYouWatched = recs), now)
        val byw = rows.filter { it.kind == HomeRowKind.BECAUSE_YOU_WATCHED }
        assertEquals(listOf("One", "Two"), byw.map { it.label })
        assertEquals(2, byw.size)
    }

    @Test
    fun seedWithUnknownTitle_isSkipped() {
        assertTrue(seedRecsFromDecks(mapOf("byw_movie:1" to listOf(movie(10))), { null }).isEmpty())
    }

    @Test
    fun showWithBadge_appearsInNewEpisodes() {
        val metas = newEpisodeMetas(mapOf(7 to "NEW S2E3"), emptyList(),
            listOf(WatchlistItem(tmdbId = 7, mediaType = "tv", title = "Seven", posterPath = "/s.jpg")), emptyMap())
        val rows = HomeRowBuilder.build(HomeInputs(profile = adult, newEpisodes = metas), now)
        assertEquals(listOf("tv:7"), rows.single { it.kind == HomeRowKind.NEW_EPISODES }.metas.map { "${it.mediaType}:${it.tmdbId}" })
    }

    @Test
    fun arabicPicks_kidsGated() {
        val picks = listOf(movie(1, cert = "R"), movie(2, cert = "G", genres = listOf("Family")))
        val adultRows = HomeRowBuilder.build(HomeInputs(profile = adult, arabicPicks = picks), now)
        assertEquals(2, adultRows.single { it.kind == HomeRowKind.ARABIC_PICKS }.metas.size)
        val kidRows = HomeRowBuilder.build(HomeInputs(profile = kid, arabicPicks = picks), now)
        assertEquals(listOf(2), kidRows.single { it.kind == HomeRowKind.ARABIC_PICKS }.metas.map { it.tmdbId })
    }

    @Test
    fun watchRegion_storedWins_deviceOnlyWhenUnset_elseUs() {
        assertEquals("GB", resolveWatchRegion("gb", "KW"))
        assertEquals("KW", resolveWatchRegion(null, "KW"))
        assertEquals("US", resolveWatchRegion(null, null))
        assertEquals("US", resolveWatchRegion("  ", ""))
        assertEquals("US", resolveWatchRegion("USA", "K1"))
    }

    @Test
    fun nextInCollection_finishPart1_showsPart2_notPart1() {
        val parts = listOf(movie(3, date = "2005-01-01"), movie(1, date = "1999-01-01"), movie(2, date = "2002-01-01"))
        val next = nextInCollection(parts, setOf("movie:1"))
        assertEquals(2, next?.tmdbId)
        val seeds = seedRecsFromDecks(
            mapOf("nextcol_movie:1" to listOf(next!!)), titleOf = { "M1" }
        )
        val rows = HomeRowBuilder.build(
            HomeInputs(profile = adult, becauseYouWatched = seeds, watchedKeys = setOf("movie:1")), now
        )
        val ids = rows.flatMap { it.metas }.map { it.tmdbId }
        assertTrue(2 in ids)
        assertFalse(1 in ids)
    }

    @Test
    fun derivedAndSinglePageDecks_neverPaginate_realDecksDo() {
        listOf("arabic_picks", "pick_up_again", "new_episodes", "byw_movie:1", "byw_next_movie:1", "nextcol_movie:1")
            .forEach { assertFalse(it, com.glassplayer.tv.hub.ui.homeDeckPaginates(it)) }
        listOf("trending_movies", "trending_shows", "for_you", "genre_28", "kidstv_10762")
            .forEach { assertTrue(it, com.glassplayer.tv.hub.ui.homeDeckPaginates(it)) }
    }

    @Test
    fun nextInCollection_skipsUnreleasedAndUndatedParts() {
        val parts = listOf(movie(1, date = "1999-01-01"), movie(2, date = "2999-01-01"), movie(3, date = null), movie(4, date = "2005-01-01"))
        assertEquals(4, nextInCollection(parts, setOf("movie:1"), todayIso = "2026-12-18")?.tmdbId)
        assertNull(nextInCollection(parts.filter { it.tmdbId != 4 }, setOf("movie:1"), todayIso = "2026-12-18"))
    }

    @Test
    fun nextInCollection_nothingFinishedOrAllFinished_isNull() {
        val parts = listOf(movie(1, date = "1999-01-01"), movie(2, date = "2002-01-01"))
        assertNull(nextInCollection(parts, emptySet()))
        assertNull(nextInCollection(parts, setOf("movie_1", "movie_2")))
        assertEquals(2, nextInCollection(parts, setOf("movie_1"))?.tmdbId)
    }

    @Test
    fun posterlessItems_areDroppedFromRows() {
        val rows = HomeRowBuilder.build(
            HomeInputs(profile = adult, trendingMovies = listOf(movie(1, poster = null), movie(2, poster = " "), movie(3)),
                trendingShows = listOf(show(4))), now
        )
        val ids = rows.flatMap { it.metas }.map { it.tmdbId }
        assertEquals(listOf(3, 4), ids)
    }
}
