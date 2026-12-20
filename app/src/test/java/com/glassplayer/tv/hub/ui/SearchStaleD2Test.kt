package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Search stale-state MAJORs:
 * 1. A new search entry point must invalidate the previous query's pagination session (job, source, paging flags),
 *    or its late page appends to the new screen.
 * 2. The typed-results reveal must not take the focus (or hide the IME) behind an open overlay.
 */
class SearchStaleD2Test {

    private fun source(rel: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/$rel"), File("app/src/main/java/com/glassplayer/tv/hub/$rel"))
            .first { it.isFile }.readText()

    private fun body(src: String, header: String): String {
        val start = src.indexOf(header)
        assertTrue("missing $header", start >= 0)
        val open = src.indexOf('{', start)
        var depth = 0
        for (i in open until src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return src.substring(open, i + 1)
            }
        }
        error("unbalanced braces after $header")
    }

    @Test
    fun awaitingResetsPaginationFlags() {
        val paged = HubSearchUiState(query = "dune", page = 3, hasMore = true, isLoadingMore = true)
        val next = paged.awaiting("alien")
        assertEquals("alien", next.query)
        assertEquals(1, next.page)
        assertFalse(next.hasMore)
        assertFalse(next.isLoadingMore)
        assertTrue(next.isSearching)
    }

    @Test
    fun awaitingBlankQueryAlsoResetsPaginationFlags() {
        val next = HubSearchUiState(page = 2, hasMore = true, isLoadingMore = true).awaiting("")
        assertEquals(1, next.page)
        assertFalse(next.hasMore)
        assertFalse(next.isLoadingMore)
        assertFalse(next.isSearching)
    }

    @Test
    fun blockedRevealDropsTheWatchAndNeverReveals() {
        val watch = RevealWatch("dune", explicit = false)
        assertNull(SearchReveal.watchWhileBlocked(watch, blocked = true))
        assertEquals(watch, SearchReveal.watchWhileBlocked(watch, blocked = false))
        assertFalse(SearchReveal.mayReveal(blocked = true))
        assertTrue(SearchReveal.mayReveal(blocked = false))
    }

    @Test
    fun rememberSearchRevealTakesBlockedAndRechecksItBeforeRevealing() {
        val src = source("ui/SearchReveal.kt")
        val header = src.substring(src.indexOf("fun rememberSearchReveal("), src.indexOf("): SearchRevealState"))
        assertTrue("rememberSearchReveal needs a blocked parameter", header.contains("blocked: Boolean"))
        val fn = body(src, "fun rememberSearchReveal(")
        val gate = fn.indexOf("mayReveal(")
        val reveal = fn.indexOf("latestReveal()")
        assertTrue("reveal must be gated on mayReveal", gate >= 0 && reveal > gate)
        assertTrue("blocked must be read fresh after the delay", fn.contains("rememberUpdatedState(blocked)"))
    }

    @Test
    fun searchScreenBlocksRevealWhileFiltersOrVoiceOverlayOpen() {
        val src = source("ui/HubSearchScreen.kt")
        assertTrue(src.contains("voiceOverlayVisible: Boolean = false"))
        assertTrue(src.contains("blocked = filtersOpen || voiceOverlayVisible"))
        assertTrue(source("ui/SearchRouteHost.kt").contains("voiceOverlayVisible ="))
    }

    @Test
    fun awaitingSourceResetsPaginationFlags() {
        val src = source("ui/HubViewModelSearch.kt")
        val start = src.indexOf("internal fun HubSearchUiState.awaiting(")
        val end = src.indexOf("internal sealed interface SearchPaginationSource")
        assertTrue(start >= 0 && end > start)
        val fn = src.substring(start, end)
        assertTrue(fn.contains("page = 1") && fn.contains("hasMore = false") && fn.contains("isLoadingMore = false"))
    }

    @Test
    fun submitSearchInvalidatesPaginationBeforeAnyStateUpdate() {
        val fn = body(source("ui/HubViewModel.kt"), "fun submitSearch(")
        val reset = fn.indexOf("resetSearchPagination()")
        assertTrue("submitSearch must reset pagination", reset >= 0)
        assertTrue("reset must precede state updates", reset < fn.indexOf("_searchState.update"))
        assertTrue("reset must precede the blank check", reset < fn.indexOf("isEmpty()"))
        val blank = fn.substring(fn.indexOf("isEmpty()"), fn.indexOf("recentSearchStore.add"))
        assertTrue("blank submit clears the stale query", blank.contains("resultsQuery = \"\""))
        assertTrue("blank submit clears chip and person", blank.contains("activeChip = null") && blank.contains("personSummary = null"))
        assertTrue("blank submit clears paging", blank.contains("hasMore = false") && blank.contains("isLoadingMore = false"))
    }

    @Test
    fun searchQuickChipInvalidatesPaginationBeforeAnyStateUpdate() {
        val fn = body(source("ui/HubViewModel.kt"), "fun searchQuickChip(")
        val reset = fn.indexOf("resetSearchPagination()")
        assertTrue("searchQuickChip must reset pagination", reset >= 0)
        assertTrue("reset must precede state updates", reset < fn.indexOf("_searchState.update"))
    }

    @Test
    fun resetSearchPaginationCancelsJobAndClearsSource() {
        val fn = body(source("ui/HubViewModel.kt"), "fun resetSearchPagination(")
        assertTrue(fn.contains("searchMoreJob?.cancel()"))
        assertTrue(fn.contains("searchPaginationSource = null"))
    }

    @Test
    fun voicePlayTitleInvalidatesPaginationBeforeAnyStateUpdate() {
        val fn = body(source("ui/HubViewModelVoiceAndAi.kt"), "fun HubViewModel.executeVoicePlayTitle(")
        val reset = fn.indexOf("resetSearchPagination()")
        assertTrue("executeVoicePlayTitle must reset pagination", reset >= 0)
        assertTrue("reset must precede state updates", reset < fn.indexOf("_searchState.update"))
    }

    @Test
    fun voicePlayTitleWritesFreshPaginationStateInsteadOfPreservingStalePaging() {
        val fn = body(source("ui/HubViewModelVoiceAndAi.kt"), "fun HubViewModel.executeVoicePlayTitle(")
        val firstUpdate = fn.substring(fn.indexOf("_searchState.update"), fn.indexOf("showToast("))
        assertTrue("must reuse awaiting() so page/hasMore/isLoadingMore reset", firstUpdate.contains(".awaiting(trimmed)"))
        assertFalse("must not copy() over stale paging state", firstUpdate.contains(".copy("))
        // The awaiting() contract the voice path relies on: a stuck spinner/page from the cancelled job is cleared.
        val stale = HubSearchUiState(query = "old", page = 4, hasMore = true, isLoadingMore = true)
        val next = stale.awaiting("dune")
        assertEquals(1, next.page)
        assertFalse(next.hasMore)
        assertFalse(next.isLoadingMore)
        assertTrue(next.isSearching)
    }

    @Test
    fun resetSearchPaginationClearsLoadingMoreSinceCancelledJobNeverDoes() {
        val fn = body(source("ui/HubViewModel.kt"), "fun resetSearchPagination(")
        assertTrue(fn.contains("_searchState.update"))
        assertTrue(fn.contains("isLoadingMore = false"))
    }
}
