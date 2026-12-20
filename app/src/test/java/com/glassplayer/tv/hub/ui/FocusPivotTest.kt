package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.versions.VersionsNav
import com.glassplayer.tv.hub.versions.VersionsRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure halves of the D18 F1 rules; focus and scrolling themselves need a composed UI, which this does not cover. */
class FocusPivotTest {
    private val container = 540f
    private val inset = 27f

    /** Where the item's leading edge sits after the list scrolls by the answer. */
    private fun restsAt(offset: Float, size: Float) = offset - pivotScrollDistance(offset, size, container, inset)

    @Test
    fun aFocusedItemRestsOnTheSamePivotFromEitherDirection() {
        val pivot = container * FOCUS_PIVOT_FRACTION
        assertEquals(pivot, restsAt(400f, 50f), 0.01f)
        assertEquals(pivot, restsAt(-80f, 50f), 0.01f)
    }

    @Test
    fun anItemBelowThePivotNeverScrollsBackwards() {
        var offset = container * FOCUS_PIVOT_FRACTION
        while (offset <= container) {
            assertTrue("offset $offset", pivotScrollDistance(offset, 50f, container, inset) >= -0.01f)
            offset += 10f
        }
    }

    @Test
    fun aLargeItemStaysInsideTheSafeArea() {
        // Fits, but not from the pivot: bottom edge on the bottom inset.
        assertEquals(container - inset - 400f, restsAt(300f, 400f), 0.01f)
        // Does not fit at all: show its start.
        assertEquals(inset, restsAt(300f, 600f), 0.01f)
    }

    @Test
    fun upAndDownStepOneRowAndSkipTheEmptyNotice() {
        val rows = listOf(VersionsRow.Chips, VersionsRow.NoMatch, VersionsRow.SeeAll(5))
        assertEquals(2, VersionsNav.stepTarget(rows, 0, 1))
        assertEquals(0, VersionsNav.stepTarget(rows, 2, -1))
        assertNull(VersionsNav.stepTarget(rows, 0, -1))
        assertNull(VersionsNav.stepTarget(rows, 2, 1))
    }
}
