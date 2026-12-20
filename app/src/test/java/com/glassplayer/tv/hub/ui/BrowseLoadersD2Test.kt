package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.browse.PickTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseLoadersD2Test {

    // MAJOR 1: a failed runtime lookup is not an out-of-bounds runtime.

    @Test
    fun foundInBoundsRuntimeIsAdmitted() {
        assertTrue(admitPick(PickTime.UNDER_90, RuntimeLookup.Found(80)))
        assertTrue(admitPick(PickTime.ABOUT_2H, RuntimeLookup.Found(120)))
    }

    @Test
    fun foundOutOfBoundsRuntimeIsDropped() {
        assertFalse(admitPick(PickTime.UNDER_90, RuntimeLookup.Found(120)))
        assertFalse(admitPick(PickTime.ABOUT_2H, RuntimeLookup.Found(60)))
        assertFalse(admitPick(PickTime.UNDER_90, RuntimeLookup.Found(null)))
    }

    @Test
    fun failedLookupKeepsTheCandidate() {
        assertTrue(admitPick(PickTime.UNDER_90, RuntimeLookup.Failed))
        assertTrue(admitPick(PickTime.ABOUT_2H, RuntimeLookup.Failed))
        assertTrue(admitPick(PickTime.ANY, RuntimeLookup.Failed))
    }

    @Test
    fun emptyPicksWithFailedLookupsIsAnError() {
        assertTrue(shouldFailPicks(picksEmpty = true, failures = 1))
        assertTrue(shouldFailPicks(picksEmpty = true, failures = 80))
    }

    @Test
    fun emptyPicksWithoutFailuresIsGenuinelyEmpty() {
        assertFalse(shouldFailPicks(picksEmpty = true, failures = 0))
    }

    @Test
    fun picksFoundIsNeverAnError() {
        assertFalse(shouldFailPicks(picksEmpty = false, failures = 3))
        assertFalse(shouldFailPicks(picksEmpty = false, failures = 0))
    }

    // MAJOR 2: an all-filtered grid gets an explicit Load more, and focus no longer storms /discover.

    @Test
    fun emptyGridWithMorePagesShowsLoadMore() {
        assertTrue(showBrowseRetry(failed = false, itemsEmpty = true, hasMore = true, loading = false))
    }

    @Test
    fun failedGridStillShowsRetry() {
        assertTrue(showBrowseRetry(failed = true, itemsEmpty = true, hasMore = false, loading = false))
    }

    @Test
    fun noRetryWhileLoadingOrWhenReallyExhausted() {
        assertFalse(showBrowseRetry(failed = false, itemsEmpty = true, hasMore = true, loading = true))
        assertFalse(showBrowseRetry(failed = false, itemsEmpty = true, hasMore = false, loading = false))
        assertFalse(showBrowseRetry(failed = false, itemsEmpty = false, hasMore = true, loading = false))
    }

    @Test
    fun autoLoadFiresNearTheEndOnce() {
        // 40 cards, 5 columns: the last two rows start at index 30.
        assertFalse(shouldAutoLoadMore(index = 29, itemCount = 40, columns = 5, lastAutoLoadedAtCount = -1))
        assertTrue(shouldAutoLoadMore(index = 30, itemCount = 40, columns = 5, lastAutoLoadedAtCount = -1))
        assertFalse(shouldAutoLoadMore(index = 31, itemCount = 40, columns = 5, lastAutoLoadedAtCount = 40))
        // New cards arrived: the next end-of-grid focus may load again.
        assertTrue(shouldAutoLoadMore(index = 50, itemCount = 60, columns = 5, lastAutoLoadedAtCount = 40))
    }

    @Test
    fun smallGridFiresOnceNotOnEveryFocusMove() {
        // After 3 filtered-away pages a grid with few cards is "near the end" on every card.
        val items = 4
        val columns = 5
        var lastAt = -1
        var fired = 0
        for (index in listOf(0, 1, 2, 3, 2, 1, 0, 1, 2, 3)) {
            if (shouldAutoLoadMore(index, items, columns, lastAt)) {
                lastAt = items
                fired++
            }
        }
        assertTrue(fired == 1)
    }
}
