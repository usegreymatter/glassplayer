package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Empty-state copy waits for the answer; results take the focus once, and only for the current query. */
class SearchPendingStateTest {

    private val hit = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Alien")

    private fun HubSearchUiState.view() = SearchEmptyState.resolve(query, isSearching, results.size, errorMessage)

    @Test
    fun typingAndDebouncingAreLoadingNotEmpty() {
        // The state searchManual publishes on a keystroke, before its debounce has elapsed.
        assertEquals(SearchView.LOADING, HubSearchUiState().awaiting("ali").view())
        // In flight again after an earlier query found nothing.
        val nothing = HubSearchUiState().awaiting("zzz").withCatalog(CatalogResults(emptyList(), null, null))
        assertEquals(SearchView.LOADING, nothing.awaiting("zzzq").view())
    }

    @Test
    fun finishedAnswersAreEmptyResultsOrError() {
        val pending = HubSearchUiState().awaiting("ali")
        assertEquals(SearchView.EMPTY, pending.withCatalog(CatalogResults(emptyList(), null, null)).view())
        assertEquals(SearchView.RESULTS, pending.withCatalog(CatalogResults(listOf(hit), null, null)).view())
        assertEquals(SearchView.ERROR, pending.copy(isSearching = false, errorMessage = "offline").view())
        assertEquals(SearchView.IDLE, HubSearchUiState().awaiting("").view())
    }

    @Test
    fun onlyTheCurrentQuerysFinishedAnswerIsRevealed() {
        val watch = SearchReveal.onPending(null, "alien", pending = true)
        assertTrue(SearchReveal.isReady(watch, "alien", "alien", pending = false, resultCount = 3))
        // Stale grid from "ali" while "alien" is pending, or left there by an answer that never searched.
        assertFalse(SearchReveal.isReady(watch, "alien", "ali", pending = true, resultCount = 3))
        assertFalse(SearchReveal.isReady(watch, "alien", "ali", pending = false, resultCount = 3))
        assertFalse(SearchReveal.isReady(watch, "alien", "alien", pending = false, resultCount = 0))
    }

    @Test
    fun aRevealHappensOnceAndNotForSettledScreens() {
        // Null is what is left after a reveal or a D-pad move, and what a return from Detail starts with.
        assertNull(SearchReveal.onPending(null, "alien", pending = false))
        assertFalse(SearchReveal.isReady(null, "alien", "alien", pending = false, resultCount = 3))
        assertNull(SearchReveal.onPending(RevealWatch("alien", false), "", pending = false))
    }

    @Test
    fun typedQueriesWaitForTheTypistSubmittedOnesDoNot() {
        val typed = SearchReveal.onPending(null, "alien", pending = true)!!
        assertEquals(SearchReveal.TYPING_SETTLE_MS, SearchReveal.delayMs(typed))
        val submitted = SearchReveal.onPending(RevealWatch("alien", true), "alien", pending = true)!!
        assertEquals(0L, SearchReveal.delayMs(submitted))
        assertEquals(RevealWatch("aliens", false), SearchReveal.onPending(submitted, "aliens", pending = true))
    }
}
