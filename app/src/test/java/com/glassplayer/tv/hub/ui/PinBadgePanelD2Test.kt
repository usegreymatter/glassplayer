package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.panelScrollDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** D2 review fixes: PIN error repeat, launch-picker add-profile gate, RTL badge tracking, settings panel scroll lead. */
class PinBadgePanelD2Test {

    @Test
    fun repeatedIdenticalWrongPinMessageIsShownAfterEveryFailedSubmit() {
        val msg = "Incorrect PIN"
        // attempt 1: caller sets the error after the first submit
        assertEquals(msg, pinErrorToShow(msg, typingNewAttempt = false))
        // attempts 2..4: typing hides it, the finished submit re-emits the SAME string and it must show again
        repeat(3) {
            assertNull(pinErrorToShow(msg, typingNewAttempt = true))
            assertEquals(msg, pinErrorToShow(msg, typingNewAttempt = false))
        }
    }

    @Test
    fun noErrorOrBlankErrorShowsNothing() {
        assertNull(pinErrorToShow(null, typingNewAttempt = false))
        assertNull(pinErrorToShow("  ", typingNewAttempt = false))
    }

    @Test
    fun launchPickerCannotAddProfileWhileLockedByPin() {
        assertFalse(canAddProfileAtLaunch(launchAuthenticated = false, anyProfileHasPin = true))
        assertTrue(canAddProfileAtLaunch(launchAuthenticated = true, anyProfileHasPin = true))
        assertTrue(canAddProfileAtLaunch(launchAuthenticated = false, anyProfileHasPin = false))
        assertTrue(canAddProfileAtLaunch(launchAuthenticated = true, anyProfileHasPin = false))
    }

    @Test
    fun badgeIsNotLetterSpacedInRtl() {
        assertEquals(0f, badgeLetterSpacingSp(isRtl = true), 0f)
        assertEquals(0.6f, badgeLetterSpacingSp(isRtl = false), 0f)
    }

    @Test
    fun panelScrollDeltaIsZeroWhenFullyVisible() {
        assertEquals(0, panelScrollDelta(itemOffset = 100, itemSize = 80, viewportStart = 0, viewportEnd = 600))
        // Exactly touching both edges still counts as visible.
        assertEquals(0, panelScrollDelta(itemOffset = 0, itemSize = 600, viewportStart = 0, viewportEnd = 600))
        assertEquals(0, panelScrollDelta(itemOffset = 520, itemSize = 80, viewportStart = 0, viewportEnd = 600))
    }

    @Test
    fun panelScrollDeltaRevealsItemBelowViewport() {
        // Tall (2-line + helper) row sticks out 60px below the viewport end.
        assertEquals(60, panelScrollDelta(itemOffset = 500, itemSize = 160, viewportStart = 0, viewportEnd = 600))
        // Fully below.
        assertEquals(380, panelScrollDelta(itemOffset = 700, itemSize = 280, viewportStart = 0, viewportEnd = 600))
    }

    @Test
    fun panelScrollDeltaRevealsItemAboveViewport() {
        assertEquals(-40, panelScrollDelta(itemOffset = -40, itemSize = 100, viewportStart = 0, viewportEnd = 600))
        assertEquals(-400, panelScrollDelta(itemOffset = -400, itemSize = 100, viewportStart = 0, viewportEnd = 600))
    }

    @Test
    fun panelScrollDeltaHandlesPartiallyClippedWithViewportPadding() {
        // Viewport starts at -8 (content padding); item top at -20 is clipped by 12px.
        assertEquals(-12, panelScrollDelta(itemOffset = -20, itemSize = 120, viewportStart = -8, viewportEnd = 592))
    }

    @Test
    fun panelScrollDeltaAlignsItemTallerThanViewportToItsStart() {
        assertEquals(0, panelScrollDelta(itemOffset = 0, itemSize = 900, viewportStart = 0, viewportEnd = 600))
        assertEquals(50, panelScrollDelta(itemOffset = 50, itemSize = 900, viewportStart = 0, viewportEnd = 600))
        assertEquals(-30, panelScrollDelta(itemOffset = -30, itemSize = 900, viewportStart = 0, viewportEnd = 600))
    }
}
