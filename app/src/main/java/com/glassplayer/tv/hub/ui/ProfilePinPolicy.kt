package com.glassplayer.tv.hub.ui

/**
 * Pure decision logic for profile-PIN gated actions and launch deep links.
 * No Android / store dependencies so it is JVM unit-testable.
 */
internal object ProfilePinPolicy {

    /** A profile that has a PIN needs it for change, remove and delete — Kids or not. */
    fun requiresCurrentPin(hasPin: Boolean): Boolean = hasPin

    /**
     * True when the action may proceed. [verify] must be a constant-time comparison
     * (ProfileStore.verifyPin uses MessageDigest.isEqual). A missing/malformed PIN never
     * reaches [verify].
     */
    fun authorize(hasPin: Boolean, currentPin: String?, verify: (String) -> Boolean): Boolean {
        if (!requiresCurrentPin(hasPin)) return true
        val attempt = currentPin?.trim().orEmpty()
        if (attempt.length != 4 || !attempt.all { it in '0'..'9' }) return false
        return verify(attempt)
    }

    enum class DeepLinkDecision { OPEN_NOW, DEFER_UNTIL_PROFILE_UNLOCKED }

    /**
     * A deep link must not open under a PIN-protected active profile that was never unlocked this
     * launch. [launchAuthenticated] is independent of picker visibility: it is true only after a
     * successful PIN-verified switch (or when the active profile has no PIN), so dismissing the
     * picker never unlocks the profile.
     */
    fun deepLinkDecision(launchAuthenticated: Boolean, activeProfileHasPin: Boolean): DeepLinkDecision =
        if (activeProfileHasPin && !launchAuthenticated) DeepLinkDecision.DEFER_UNTIL_PROFILE_UNLOCKED
        else DeepLinkDecision.OPEN_NOW

    /** Initial value of the launch-authenticated flag: only an unprotected active profile. */
    fun initialLaunchAuthenticated(activeProfileHasPin: Boolean): Boolean = !activeProfileHasPin

    /** "Continue as <active>" must collect the PIN while a PIN-protected active profile is still locked. */
    fun continueRequiresPin(activeProfileHasPin: Boolean, launchAuthenticated: Boolean): Boolean =
        activeProfileHasPin && !launchAuthenticated

    /**
     * Back / dismiss of the profile picker may close it only when it does not expose a locked,
     * PIN-protected active profile. A picker opened later (Settings) is authenticated, so it closes.
     */
    fun canDismissPicker(activeProfileHasPin: Boolean, launchAuthenticated: Boolean): Boolean =
        !continueRequiresPin(activeProfileHasPin, launchAuthenticated)

    /** Show the picker at launch with several profiles, or with one PIN-protected profile (ask the PIN). */
    fun shouldShowPickerAtLaunch(profileCount: Int, activeProfileHasPin: Boolean): Boolean =
        profileCount > 1 || activeProfileHasPin

    /**
     * After the active profile changes without a PIN check (e.g. deleting the active profile
     * auto-activates another), the picker must re-lock navigation when the new active profile has a
     * PIN that was not verified for it.
     */
    fun mustRelockAfterActiveChange(newActiveHasPin: Boolean, authenticatedForThatProfile: Boolean): Boolean =
        newActiveHasPin && !authenticatedForThatProfile

    /**
     * THE navigation choke point decision: while the active profile has a PIN that was not verified
     * this launch, only the profile picker may be shown. Exhaustive over [HubRoute] on purpose, so
     * adding a route forces an explicit decision here.
     */
    fun isRouteAllowed(route: HubRoute, activeProfileHasPin: Boolean, launchAuthenticated: Boolean): Boolean {
        val locked = activeProfileHasPin && !launchAuthenticated
        return when (route) {
            HubRoute.Profiles -> true
            HubRoute.Home,
            HubRoute.Library,
            HubRoute.Search,
            HubRoute.Cloud,
            HubRoute.Settings,
            is HubRoute.Detail,
            is HubRoute.PosterGrid,
            is HubRoute.Player -> !locked
        }
    }

    /** A deferred link is kept only while the picker can still unlock it; otherwise it is dropped. */
    fun shouldQueueDeferred(pickerShowing: Boolean): Boolean = pickerShowing

    /**
     * Whether a deferred deep link may be applied once the picker closes. Closing the picker
     * without choosing keeps the (PIN-protected) active profile, which was never unlocked,
     * so the link is dropped; a successful switch (PIN verified by switchProfile) applies it.
     */
    fun applyPendingAfterPickerClose(switchedViaPicker: Boolean, activeProfileHasPin: Boolean): Boolean =
        switchedViaPicker || !activeProfileHasPin
}
