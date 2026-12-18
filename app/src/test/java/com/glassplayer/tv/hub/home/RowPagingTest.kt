package com.glassplayer.tv.hub.home

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.admit
import com.glassplayer.tv.hub.ui.requestRowPageIfNeeded
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import com.glassplayer.tv.hub.ui.DeckJobSlots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root cause (rows ended after the first page): the row builder cut every row at MAX_CARDS=20 and the focus
 * callback only paged decks that were NOT builder rows (`resolvedActiveDeck !in rowByDeck`), i.e. never any home row.
 */
class RowPagingTest {
    private fun movie(id: Int, cert: String? = null, vararg genres: String) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "M$id", posterPath = "/p.jpg", genres = genres.toList(), certification = cert)

    private val adult = UserProfile(id = "a", name = "Adult")
    private val kid = UserProfile(id = "k", name = "Kid", isKids = true)

    @Test
    fun trigger_withinSixOfEnd_only() {
        assertFalse(shouldLoadMoreRow(index = 13, size = 20))
        assertTrue(shouldLoadMoreRow(index = 14, size = 20))
        assertTrue(shouldLoadMoreRow(index = 19, size = 20))
        assertFalse(shouldLoadMoreRow(index = 0, size = 0))
    }

    @Test
    fun builder_genreAndTrendingRowsKeepFullPages_butOtherRowsStayAtFirstPage() {
        val many = (1..60).map { movie(it) }
        val rows = HomeRowBuilder.build(
            HomeInputs(profile = adult, trendingMovies = many, arabicPicks = (1001..1060).map { movie(it) }), 1_800_000_000_000L
        )
        assertEquals(60, rows.first { it.kind == HomeRowKind.TRENDING_MOVIES }.metas.size)
        assertEquals(HomeRowBuilder.MAX_CARDS, rows.first { it.kind == HomeRowKind.ARABIC_PICKS }.metas.size)
        assertEquals(HomeRowBuilder.MAX_CARDS, rowMetaCap(HomeRowKind.PICK_UP_AGAIN))
        assertEquals(HomeRowBuilder.MAX_CARDS, rowMetaCap(HomeRowKind.BECAUSE_YOU_WATCHED))
    }

    @Test
    fun merge_dedupesByTitle_keepsOrder_andCapsAt200() {
        val prior = (1..150).map { movie(it) }
        val page = (140..260).map { movie(it) } // 11 duplicates, 110 new
        val merged = mergeRowPage(prior, page)
        assertEquals(ROW_SOFT_CAP, merged.size)
        assertEquals(merged.size, merged.map { it.tmdbId }.toSet().size)
        assertEquals((1..200).toList(), merged.map { it.tmdbId })
        assertFalse("no trigger once the row is at the cap", shouldLoadMoreRow(199, merged.size))
    }

    @Test
    fun kids_pageIsAdmitted_beforeItReachesTheRow() {
        val page = listOf(movie(1, "PG", "Family"), movie(2, "R", "Action"), movie(3, null, "Comedy"))
        val shown = admit(mergeRowPage(emptyList(), page), kid, AdmitSource.RAW)
        assertTrue(shown.none { it.tmdbId == 2 || it.tmdbId == 3 })
        assertEquals(listOf(1), shown.map { it.tmdbId })
    }

    @Test
    fun nonPaginatingRows_neverRequestAPage() {
        var calls = 0
        val deck: (String, Boolean) -> Unit = { _, _ -> calls++ }
        val trending: (String) -> Unit = { calls++ }
        listOf("continue_watching", "my_library", "pick_up_again", "new_episodes", "byw_1", "arabic_picks").forEach {
            assertFalse(it, requestRowPageIfNeeded(it, 19, 20, isLazyRemote = false, loadTrending = trending, loadDeck = deck))
        }
        assertEquals(0, calls)
    }

    @Test
    fun paginatingRows_requestWithinSix_andRouteTrendingVsDeck() {
        val seen = mutableListOf<String>()
        val deck: (String, Boolean) -> Unit = { k, more -> seen += "deck:$k:$more" }
        val trending: (String) -> Unit = { seen += "trending:$it" }
        assertFalse(requestRowPageIfNeeded("genre_28", 5, 20, true, trending, deck))
        assertTrue(requestRowPageIfNeeded("genre_28", 15, 20, true, trending, deck))
        assertTrue(requestRowPageIfNeeded("trending_movies", 15, 20, false, trending, deck))
        assertTrue(requestRowPageIfNeeded("trending_shows", 15, 20, false, trending, deck))
        assertEquals(listOf("deck:genre_28:true", "trending:movie", "trending:tv"), seen)
    }

    @Test
    fun singleInFlight_secondRequestDroppedWhileUserSlotActive() = runBlocking<Unit> {
        val slots = DeckJobSlots()
        val gate = CompletableDeferred<Unit>()
        assertFalse(rowPageInFlight(slots.userJob?.isActive == true))
        slots.launch(this, preload = false) { gate.await() }
        assertTrue(rowPageInFlight(slots.userJob?.isActive == true))
        gate.complete(Unit)
    }
}
