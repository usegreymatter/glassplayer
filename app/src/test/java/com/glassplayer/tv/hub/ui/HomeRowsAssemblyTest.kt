package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.home.HomeRowKind
import com.glassplayer.tv.hub.home.HomeRowBuilder
import com.glassplayer.tv.hub.policy.AdmitSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeRowsAssemblyTest {
    private val adult = UserProfile(id = "a", name = "Adult")
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)

    private fun movie(id: Int, vararg genres: String, cert: String? = null) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "M$id", posterPath = "/p.jpg", genres = genres.toList(), certification = cert)

    @Test
    fun resetForViewer_dropsEveryCatalogCacheOfThePreviousViewer() {
        val adultState = HubHomeUiState(
            trendingMovies = listOf(movie(1)),
            providerPicks = listOf(movie(2)),
            spatialDeckItems = mapOf("genre_16" to listOf(movie(3, "Animation"))),
            spatialDeckPages = mapOf("genre_16" to 2),
            spatialDeckHasMore = mapOf("genre_16" to true),
            spatialDeckLoadingKey = "genre_16",
            heroMeta = movie(1)
        )
        val reset = adultState.resetForViewer()
        assertTrue(reset.trendingMovies.isEmpty() && reset.providerPicks.isEmpty())
        assertTrue(reset.spatialDeckItems.isEmpty() && reset.spatialDeckPages.isEmpty() && reset.spatialDeckHasMore.isEmpty())
        assertEquals(null, reset.spatialDeckLoadingKey)
        assertEquals(null, reset.heroMeta)
    }

    @Test
    fun kidsPreloadFixedKidsDecks_adultsPreloadTheirTopHistoryGenres() {
        val comedy = movie(1, "Comedy")
        val home = HubHomeUiState(trendingMovies = listOf(comedy, movie(2, "Comedy"), movie(3, "Drama")))
        val adultInputs = buildHomeInputs(home, emptyList(), setOf("movie:1", "movie:2", "movie:3"), emptySet(), adult)
        assertEquals(listOf("genre_35", "genre_18"), homeDeckKeysToPreload(adultInputs))
        val kidInputs = buildHomeInputs(home, emptyList(), emptySet(), emptySet(), kid)
        assertEquals(listOf("genre_10751", "genre_16", "kidstv_10762"), homeDeckKeysToPreload(kidInputs))
    }

    @Test
    fun kidsNeverPreloadForYou_adultsDo() {
        val home = HubHomeUiState()
        val kidKeys = homePreloadKeys(buildHomeInputs(home, emptyList(), emptySet(), emptySet(), kid))
        assertTrue("for_you" !in kidKeys)
        assertEquals(listOf("genre_10751", "genre_16", "kidstv_10762"), kidKeys)
        assertEquals("for_you", homePreloadKeys(buildHomeInputs(home, emptyList(), emptySet(), emptySet(), adult)).first())
    }

    @Test
    fun kidsKnownMetaExcludesUncappedDecks_adultsKeepThem() {
        val leak = movie(9, "Drama", cert = "R")
        val home = HubHomeUiState(
            spatialDeckItems = mapOf(
                "for_you" to listOf(leak),
                "byw_movie:1" to listOf(leak),
                "nextcol_movie:2" to listOf(leak),
                "nextcolseed_movie:2" to listOf(leak),
                "genre_16" to listOf(movie(4, "Animation", cert = "G"))
            )
        )
        val kidKnown = buildHomeInputs(home, emptyList(), emptySet(), emptySet(), kid).knownMeta
        assertTrue("movie:9" !in kidKnown && "movie:4" in kidKnown)
        assertTrue("movie:9" in buildHomeInputs(home, emptyList(), emptySet(), emptySet(), adult).knownMeta)
    }

    @Test
    fun deckAdmitSource_onlyServerCappedDecksAreTrusted() {
        listOf("genre_16", "kidstv_10762", com.glassplayer.tv.hub.home.ARABIC_PICKS_DECK, "trending_movies", "trending_shows").forEach {
            assertEquals(it, AdmitSource.CAPPED, deckAdmitSource(it))
        }
        listOf("for_you", "byw_movie:1", "nextcol_movie:2", "provider_NETFLIX", null).forEach {
            assertEquals(it, AdmitSource.RAW, deckAdmitSource(it))
        }
    }

    @Test
    fun kidsRowsComeOnlyFromCappedKidsDecks_notFromStaleAdultCacheOfOtherKeys() {
        val home = HubHomeUiState(
            trendingMovies = listOf(movie(1, "Action", cert = "R"), movie(2, "Family", cert = "PG")),
            spatialDeckItems = mapOf(
                "genre_27" to listOf(movie(3, "Horror")),
                "genre_10751" to listOf(movie(4, "Family", cert = "PG"))
            )
        )
        val rows = HomeRowBuilder.build(buildHomeInputs(home, emptyList(), emptySet(), emptySet(), kid), 0L)
        assertEquals(listOf("genre_10751", "trending_movies"), rows.map { it.deckKey })
        assertTrue(rows.none { it.kind == HomeRowKind.GENRE && it.deckKey == "genre_27" })
    }
}
