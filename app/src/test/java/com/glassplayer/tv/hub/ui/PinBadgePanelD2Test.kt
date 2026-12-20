package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.panelScrollTarget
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
    fun panelScrollKeepsTwoRowsOfLeadAboveFocus() {
        assertEquals(10, panelScrollTarget(12))
        assertEquals(0, panelScrollTarget(1))
        assertEquals(0, panelScrollTarget(0))
        assertEquals(1, panelScrollTarget(3))
    }
}
