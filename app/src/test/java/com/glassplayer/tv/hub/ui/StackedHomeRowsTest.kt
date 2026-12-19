package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.home.HomeRow
import com.glassplayer.tv.hub.home.HomeRowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StackedHomeRowsTest {
    @Test fun rowFocusRestore_defaultsToFirstAndClampsToSize() {
        assertEquals(0, rowFocusRestoreIndex(null, 10))
        assertEquals(4, rowFocusRestoreIndex(4, 10))
        assertEquals(2, rowFocusRestoreIndex(7, 3)) // row shrank
        assertEquals(0, rowFocusRestoreIndex(5, 0)) // empty row
        assertEquals(0, rowFocusRestoreIndex(-3, 5))
    }

    @Test fun entryRow_isSavedDeckElseFirst() {
        val keys = listOf("continue_watching", "trending_movies", "genre_28")
        assertEquals(1, entryRowIndex(keys, "trending_movies"))
        assertEquals(0, entryRowIndex(keys, "gone"))
        assertEquals(0, entryRowIndex(keys, null))
        assertEquals(0, entryRowIndex(emptyList(), "x"))
    }

    @Test fun lazyLoad_onlyIdleEmptyRemoteRows() {
        assertTrue(shouldLazyLoadRow(isLazyRemote = true, hasItems = false, isLoading = false))
        assertFalse(shouldLazyLoadRow(true, true, false))
        assertFalse(shouldLazyLoadRow(true, false, true))
        assertFalse(shouldLazyLoadRow(false, false, false))
    }

    @Test fun buildRowCards_metaDeck_usesBuilderRowThenFallback() {
        val a = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "A", year = 2020)
        val b = MediaItemMeta(tmdbId = 2, mediaType = "tv", title = "B")
        val row = HomeRow(HomeRowKind.TRENDING_MOVIES, "trending_movies", metas = listOf(a))
        val deck = SpatialDeckKind.TRENDING_MOVIES
        val fromRow = buildRowCards(deck, row, listOf(b), emptyMap(), emptyMap()) { "" }
        assertEquals(listOf("spatial_trending_movies_movie_1"), fromRow.map { it.key })
        assertEquals("2020", fromRow[0].subtitle)
        val fromFallback = buildRowCards(deck, null, listOf(b), emptyMap(), emptyMap()) { "" }
        assertEquals(listOf(2), fromFallback.map { it.meta.tmdbId })
        assertTrue(fromFallback.all { it.progress == null && it.resume == null })
    }

    @Test fun buildRowCards_tvBadge_onlyInMixedRows_newEpisodeBadgeStays() {
        val movie = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "A")
        val show = MediaItemMeta(tmdbId = 2, mediaType = "tv", title = "B")
        val deck = SpatialDeckKind.TRENDING_SHOWS
        fun badges(items: List<MediaItemMeta>) = buildRowCards(deck, null, items, emptyMap(), emptyMap()) { "" }.map { it.badge }
        assertEquals(listOf(null, "TV"), badges(listOf(movie, show)))
        assertEquals(listOf(null, null), badges(listOf(show, show.copy(tmdbId = 3))))
        val row = HomeRow(HomeRowKind.MY_LIST, "my_library", watchlist = listOf(WatchlistItem(2, "tv", "B"), WatchlistItem(3, "tv", "C")))
        val cards = buildRowCards(SpatialDeckKind.MY_LIBRARY, row, emptyList(), emptyMap(), mapOf(2 to "NEW S1E2")) { "" }
        assertEquals(listOf("NEW S1E2", null), cards.map { it.badge })
    }

    @Test fun buildRowCards_missingRow_isEmpty() {
        assertTrue(buildRowCards(SpatialDeckKind.CONTINUE_WATCHING, null, emptyList(), emptyMap(), emptyMap()) { "" }.isEmpty())
        assertTrue(buildRowCards(SpatialDeckKind.MY_LIBRARY, null, emptyList(), emptyMap(), emptyMap()) { "" }.isEmpty())
    }
}
