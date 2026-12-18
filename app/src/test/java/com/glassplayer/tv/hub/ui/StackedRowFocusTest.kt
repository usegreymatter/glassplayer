package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StackedRowFocusTest {
    @Test fun requesterIndexIsClampedWhenCardsShrink() {
        assertEquals(2, rowTargetIndex(RowContent.CARDS, focusedIdx = 7, cardCount = 3))
        assertEquals(1, rowTargetIndex(RowContent.CARDS, focusedIdx = 1, cardCount = 3))
        assertEquals(0, rowTargetIndex(RowContent.SKELETON, focusedIdx = 7, cardCount = 0))
        assertEquals(0, rowTargetIndex(RowContent.RETRY, focusedIdx = 7, cardCount = 0))
    }

    @Test fun contentKind_queuedLazyRowIsSkeleton_failedIsRetry() {
        assertEquals(RowContent.SKELETON, rowContent(false, false, false, true, false))
        assertEquals(RowContent.RETRY, rowContent(false, false, false, true, true))
        assertEquals(RowContent.SKELETON, rowContent(false, false, true, true, true))
        assertEquals(RowContent.CARDS, rowContent(false, true, true, true, false))
        assertEquals(RowContent.EXPLORE, rowContent(true, false, false, false, false))
    }

    @Test fun capsuleDownTargetsTheRowsContainerOrNothing() {
        assertEquals("anchor", capsuleDownTarget(3, "anchor", "default"))
        assertEquals("default", capsuleDownTarget(0, "anchor", "default"))
    }

    @Test fun removedFocusedPlaceholderHandsFocusOn() {
        val skeleton = RowContent.SKELETON
        var held = heldAfterFocusEvent(null, skeleton, skeleton, wasFocused = false, isFocused = true)
        held = heldAfterFocusEvent(held, skeleton, RowContent.CARDS, wasFocused = true, isFocused = false)
        assertTrue(reclaimsFocus(held, RowContent.CARDS))
    }

    @Test fun userLeavingAPlaceholderIsNotPulledBack() {
        val skeleton = RowContent.SKELETON
        val held = heldAfterFocusEvent(skeleton, skeleton, skeleton, wasFocused = true, isFocused = false)
        assertNull(held)
        assertFalse(reclaimsFocus(held, RowContent.CARDS))
        // Another slot attaching unfocused does not drop the hold.
        assertEquals(skeleton, heldAfterFocusEvent(skeleton, skeleton, skeleton, wasFocused = false, isFocused = false))
    }
}
