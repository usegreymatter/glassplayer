package com.glassplayer.tv.hub.home

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home row order, recommendation seeds, the genre rating floor and the "TV" badge rule. */
class HomeFeedRulesTest {
    private val now = 1_800_000_000_000L
    private val adult = UserProfile(id = "a", name = "Adult")
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)

    private fun movie(id: Int, rating: Double = 7.0, votes: Int = 100) = MediaItemMeta(
        tmdbId = id, mediaType = "movie", title = "M$id", posterPath = "/p.jpg", rating = rating, voteCount = votes,
        genres = listOf("Family"), certification = "G"
    )

    private fun entry(id: Int, pct: Int, at: Long = now, type: String = "movie", episode: Int? = null) = WatchProgressEntry(
        tmdbId = id, mediaType = type, title = "E$id", posterPath = "/p.jpg", positionMs = pct.toLong(), durationMs = 100L,
        updatedAtMs = at, season = episode?.let { 1 }, episode = episode
    )

    private val saved = listOf(WatchlistItem(tmdbId = 2, mediaType = "movie", title = "M2", posterPath = "/p.jpg"))

    @Test
    fun order_isContinueWatching_myList_trending_thenAtMostTwoBecauseYouWatched() {
        val rows = HomeRowBuilder.build(
            HomeInputs(
                profile = adult,
                continueWatching = listOf(entry(1, 50)),
                watchlist = saved,
                trendingMovies = listOf(movie(10)),
                trendingShows = listOf(MediaItemMeta(tmdbId = 11, mediaType = "tv", title = "S", posterPath = "/p.jpg")),
                becauseYouWatched = (1..4).map { SeedRecs("s$it", "Seed $it", listOf(movie(100 + it))) }
            ), now
        )
        assertEquals(
            listOf("continue_watching", "my_library", "trending_movies", "trending_shows", "byw_s1", "byw_s2"),
            rows.map { it.deckKey }
        )
    }

    @Test
    fun kidsDecks_followTrending_andSurviveTheRowCap() {
        val decks = listOf("genre_10751", "genre_16", "kidstv_10762").mapIndexed { i, key -> DeckInput(key, key, listOf(movie(20 + i))) }
        val rows = HomeRowBuilder.build(
            HomeInputs(
                profile = kid, continueWatching = listOf(entry(1, 50)), watchlist = saved,
                trendingMovies = listOf(movie(10)), trendingShows = listOf(movie(11)), arabicPicks = listOf(movie(12)),
                kidsDecks = decks, knownMeta = mapOf("movie:1" to movie(1), "movie:2" to movie(2))
            ), now
        )
        assertEquals(
            listOf("continue_watching", "my_library", "trending_movies", "trending_shows", "genre_10751", "genre_16",
                "kidstv_10762", "arabic_picks"),
            rows.map { it.deckKey }
        )
    }

    @Test
    fun genreRows_dropBadlyRatedTitles_butKeepUnratedAndLittleVotedOnes() {
        val items = listOf(
            movie(1, rating = 4.9, votes = 50), movie(2, rating = 4.9, votes = 49), movie(3, rating = 0.0, votes = 0),
            movie(4, rating = 5.0, votes = 5_000), movie(5, rating = 2.0, votes = 900)
        )
        val rows = HomeRowBuilder.build(HomeInputs(profile = adult, genreDecks = listOf(DeckInput("genre_18", "Drama", items))), now)
        assertEquals(listOf(2, 3, 4), rows.single().metas.map { it.tmdbId })
        // Only genre rows are filtered: the same title may still trend.
        val trending = HomeRowBuilder.build(HomeInputs(profile = adult, trendingMovies = items), now)
        assertEquals(5, trending.single().metas.size)
    }

    @Test
    fun seeds_needFivePercent_newestFirst_oneDistinctTitleEach() {
        val history = listOf(
            entry(1, 4, at = now), // sampled only
            entry(2, 5, at = now - 30),
            entry(3, 100, at = now - 10), // finished is a real watch
            entry(4, 60, at = now - 20, type = "tv", episode = 1),
            entry(4, 80, at = now - 5, type = "tv", episode = 2),
            entry(5, 50, at = now - 40)
        )
        assertEquals(listOf(4, 3, 2), recommendationSeeds(history).map { it.tmdbId })
        assertEquals(listOf(4, 3, 2, 5), recommendationSeeds(history, Int.MAX_VALUE).map { it.tmdbId })
        assertTrue(recommendationSeeds(listOf(entry(1, 4))).isEmpty())
    }

    @Test
    fun tvBadge_onlyWhenTheRowIsMixed() {
        assertTrue(showsTvBadge(listOf("tv", "movie")))
        assertFalse(showsTvBadge(listOf("tv", "TV")))
        assertFalse(showsTvBadge(emptyList()))
    }
}
