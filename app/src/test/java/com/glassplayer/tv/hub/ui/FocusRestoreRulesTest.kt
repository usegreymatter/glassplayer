package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.autoSubtitlePick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FocusRestoreRulesTest {

    @Test
    fun removingTheLastLibraryCardMovesTheAnchorToTheNewLastCard() {
        assertEquals(4, libraryAnchorIndex(menuIdx = 5, returnIdx = -1, lastIndex = 4))
        assertEquals(2, libraryAnchorIndex(menuIdx = 2, returnIdx = -1, lastIndex = 4))
        assertEquals(3, libraryAnchorIndex(menuIdx = -1, returnIdx = 3, lastIndex = 4))
        assertEquals(0, libraryAnchorIndex(menuIdx = -1, returnIdx = -1, lastIndex = 4))
    }

    @Test
    fun aReorderedRowFollowsThePlayedCardUnlessTheViewerMoved() {
        assertEquals(0, playedSyncTarget(playedIdx = 0, focusedIdx = 3, syncedIdx = 3))
        assertNull(playedSyncTarget(playedIdx = 0, focusedIdx = 4, syncedIdx = 3))
        assertNull(playedSyncTarget(playedIdx = 3, focusedIdx = 3, syncedIdx = 3))
        assertNull(playedSyncTarget(playedIdx = null, focusedIdx = 3, syncedIdx = 3))
    }

    @Test
    fun aSubtitleIsAutoPickedOnlyOnce() {
        assertEquals("ar", autoSubtitlePick("ar", alreadyPicked = false))
        assertNull(autoSubtitlePick("ar", alreadyPicked = true))
        assertNull(autoSubtitlePick<String>(null, alreadyPicked = false))
    }
}
