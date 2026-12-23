package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.MediaItemMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilePinPolicyTest {

    private val verifyCorrect: (String) -> Boolean = { it == "1234" }

    @Test fun relockWhenNewActiveHasPinAndIsNotAuthenticated() {
        assertTrue(ProfilePinPolicy.mustRelockAfterActiveChange(true, false))
        assertFalse(ProfilePinPolicy.mustRelockAfterActiveChange(true, true))
        assertFalse(ProfilePinPolicy.mustRelockAfterActiveChange(false, false))
        assertFalse(ProfilePinPolicy.mustRelockAfterActiveChange(false, true))
        // deleteProfile derives the flag via initialLaunchAuthenticated: a PIN profile is always relocked
        assertTrue(
            ProfilePinPolicy.mustRelockAfterActiveChange(true, ProfilePinPolicy.initialLaunchAuthenticated(true))
        )
    }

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

    @Test fun deepLinkDeferredWhenProtectedProfileNotAuthenticated() {
        assertEquals(
            ProfilePinPolicy.DeepLinkDecision.DEFER_UNTIL_PROFILE_UNLOCKED,
            ProfilePinPolicy.deepLinkDecision(launchAuthenticated = false, activeProfileHasPin = true)
        )
    }

    @Test fun deepLinkStillDeferredAfterPickerDismissal_noPickerStateInput() {
        // Picker visibility is not an input: dismissing it leaves launchAuthenticated=false.
        val authenticated = ProfilePinPolicy.initialLaunchAuthenticated(activeProfileHasPin = true)
        assertFalse(authenticated)
        assertEquals(
            ProfilePinPolicy.DeepLinkDecision.DEFER_UNTIL_PROFILE_UNLOCKED,
            ProfilePinPolicy.deepLinkDecision(authenticated, activeProfileHasPin = true)
        )
        assertFalse(ProfilePinPolicy.shouldQueueDeferred(pickerShowing = false))
        assertTrue(ProfilePinPolicy.shouldQueueDeferred(pickerShowing = true))
    }

    @Test fun deepLinkOpensNowOtherwise() {
        val open = ProfilePinPolicy.DeepLinkDecision.OPEN_NOW
        assertEquals(open, ProfilePinPolicy.deepLinkDecision(true, false))
        assertEquals(open, ProfilePinPolicy.deepLinkDecision(true, true))
        assertEquals(open, ProfilePinPolicy.deepLinkDecision(false, false))
        assertTrue(ProfilePinPolicy.initialLaunchAuthenticated(activeProfileHasPin = false))
    }

    @Test fun pendingLinkDroppedWhenPickerClosedWithoutUnlockingProtectedProfile() {
        assertFalse(ProfilePinPolicy.applyPendingAfterPickerClose(switchedViaPicker = false, activeProfileHasPin = true))
        assertTrue(ProfilePinPolicy.isUnlockOfActive(pickedProfileId = "a", activeProfileId = "a")) // same profile opens
        assertFalse(ProfilePinPolicy.isUnlockOfActive(pickedProfileId = "b", activeProfileId = "a")) // different one drops
        assertTrue(ProfilePinPolicy.applyPendingAfterPickerClose(switchedViaPicker = false, activeProfileHasPin = false))
    }

    @Test fun continueRequiresPinOnlyForLockedPinProfile() {
        assertTrue(ProfilePinPolicy.continueRequiresPin(activeProfileHasPin = true, launchAuthenticated = false))
        assertFalse(ProfilePinPolicy.continueRequiresPin(activeProfileHasPin = true, launchAuthenticated = true))
        // Kids / no-PIN profiles continue directly.
        assertFalse(ProfilePinPolicy.continueRequiresPin(activeProfileHasPin = false, launchAuthenticated = false))
        assertFalse(ProfilePinPolicy.continueRequiresPin(activeProfileHasPin = false, launchAuthenticated = true))
    }

    @Test fun backIsBlockedWhileLockedPinProfileIsActive() {
        assertFalse(ProfilePinPolicy.canDismissPicker(activeProfileHasPin = true, launchAuthenticated = false))
        // Picker reopened later from Settings (already authenticated) may close.
        assertTrue(ProfilePinPolicy.canDismissPicker(activeProfileHasPin = true, launchAuthenticated = true))
        assertTrue(ProfilePinPolicy.canDismissPicker(activeProfileHasPin = false, launchAuthenticated = false))
        assertTrue(ProfilePinPolicy.canDismissPicker(activeProfileHasPin = false, launchAuthenticated = true))
    }

    @Test fun singlePinProfileStillShowsPickerAtLaunch() {
        assertTrue(ProfilePinPolicy.shouldShowPickerAtLaunch(profileCount = 1, activeProfileHasPin = true))
        assertFalse(ProfilePinPolicy.shouldShowPickerAtLaunch(profileCount = 1, activeProfileHasPin = false))
        assertTrue(ProfilePinPolicy.shouldShowPickerAtLaunch(profileCount = 2, activeProfileHasPin = false))
        assertTrue(ProfilePinPolicy.shouldShowPickerAtLaunch(profileCount = 3, activeProfileHasPin = true))
    }

    private val sampleMeta = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "T")

    /** Every HubRoute variant; the exhaustive `when` below fails to compile when a route is added. */
    private val allRoutes: List<HubRoute> = listOf(
        HubRoute.Home,
        HubRoute.Library,
        HubRoute.Search,
        HubRoute.Detail(sampleMeta),
        HubRoute.PosterGrid(title = "G", subtitle = "S", items = listOf(sampleMeta)),
        HubRoute.Cloud,
        HubRoute.Settings,
        HubRoute.Profiles,
        HubRoute.Player(HubPlaybackSession(request = MediaRequest(url = "http://x/v.mkv", title = "T"))),
        BrowseRoute.Main // the other Browse routes share its `is BrowseRoute` branch
    )

    @Suppress("unused")
    private fun routeKindExhaustive(r: HubRoute): Int = when (r) {
        HubRoute.Home -> 0
        HubRoute.Library -> 1
        HubRoute.Search -> 2
        is HubRoute.Detail -> 3
        is HubRoute.PosterGrid -> 4
        HubRoute.Cloud -> 5
        HubRoute.Settings -> 6
        HubRoute.Profiles -> 7
        is HubRoute.Player -> 8
        is BrowseRoute -> 9
    }

    @Test fun lockedPinProfile_allowsOnlyProfilesRoute() {
        assertEquals(10, allRoutes.map(::routeKindExhaustive).toSet().size)
        for (r in allRoutes) {
            assertEquals(
                "route $r",
                r == HubRoute.Profiles,
                ProfilePinPolicy.isRouteAllowed(r, activeProfileHasPin = true, launchAuthenticated = false)
            )
        }
    }

    @Test fun unlockedOrPinlessProfile_allowsEveryRoute() {
        for (r in allRoutes) {
            assertTrue(ProfilePinPolicy.isRouteAllowed(r, activeProfileHasPin = true, launchAuthenticated = true))
            assertTrue(ProfilePinPolicy.isRouteAllowed(r, activeProfileHasPin = false, launchAuthenticated = false))
            assertTrue(ProfilePinPolicy.isRouteAllowed(r, activeProfileHasPin = false, launchAuthenticated = true))
        }
    }
}
