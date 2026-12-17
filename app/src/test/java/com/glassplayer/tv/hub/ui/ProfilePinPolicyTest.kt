package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePinPolicyTest {

    private val verifyCorrect: (String) -> Boolean = { it == "1234" }

    @Test fun noPinProfileNeedsNoPin() {
        assertTrue(ProfilePinPolicy.authorize(false, null, verifyCorrect))
    }

    @Test fun pinProfileWithNullPinIsDenied_nonKidsBypassClosed() {
        assertFalse(ProfilePinPolicy.authorize(true, null, verifyCorrect))
    }

    @Test fun pinProfileWithBlankOrMalformedPinIsDeniedWithoutVerify() {
        var calls = 0
        val counting: (String) -> Boolean = { calls++; true }
        assertFalse(ProfilePinPolicy.authorize(true, "", counting))
        assertFalse(ProfilePinPolicy.authorize(true, "12", counting))
        assertFalse(ProfilePinPolicy.authorize(true, "12345", counting))
        assertFalse(ProfilePinPolicy.authorize(true, "12a4", counting))
        assertEquals(0, calls)
    }

    @Test fun wrongPinDenied_correctPinAllowed() {
        assertFalse(ProfilePinPolicy.authorize(true, "0000", verifyCorrect))
        assertTrue(ProfilePinPolicy.authorize(true, " 1234 ", verifyCorrect))
    }

    @Test fun deepLinkDeferredWhenPickerShowingAndProfileProtected() {
        assertEquals(
            ProfilePinPolicy.DeepLinkDecision.DEFER_UNTIL_PROFILE_UNLOCKED,
            ProfilePinPolicy.deepLinkDecision(pickerShowing = true, activeProfileHasPin = true)
        )
    }

    @Test fun deepLinkOpensNowOtherwise() {
        val open = ProfilePinPolicy.DeepLinkDecision.OPEN_NOW
        assertEquals(open, ProfilePinPolicy.deepLinkDecision(true, false))
        assertEquals(open, ProfilePinPolicy.deepLinkDecision(false, true))
        assertEquals(open, ProfilePinPolicy.deepLinkDecision(false, false))
    }

    @Test fun pendingLinkDroppedWhenPickerClosedWithoutUnlockingProtectedProfile() {
        assertFalse(ProfilePinPolicy.applyPendingAfterPickerClose(switchedViaPicker = false, activeProfileHasPin = true))
        assertTrue(ProfilePinPolicy.applyPendingAfterPickerClose(switchedViaPicker = true, activeProfileHasPin = true))
        assertTrue(ProfilePinPolicy.applyPendingAfterPickerClose(switchedViaPicker = false, activeProfileHasPin = false))
    }
}
