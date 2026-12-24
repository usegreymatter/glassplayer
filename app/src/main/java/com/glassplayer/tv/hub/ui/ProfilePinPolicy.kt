package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.UserProfile

private const val HOUR_MS = 60L * 60L * 1000L

/** "Ask for PIN again after". [windowMs] 0 = every time; null = no time limit (ends at TV restart). */
internal enum class PinGraceWindow(val key: String, val windowMs: Long?) {
    EVERY_TIME("every_time", 0L),
    ONE_HOUR("1h", HOUR_MS),
    THREE_HOURS("3h", 3 * HOUR_MS),
    EIGHT_HOURS("8h", 8 * HOUR_MS),
    UNTIL_RESTART("until_restart", null);

    companion object {
        val DEFAULT = THREE_HOURS
        fun fromKey(key: String?): PinGraceWindow = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/** The last successful PIN entry. Never holds the PIN or anything derived from it. */
internal data class PinUnlock(val profileId: String, val atMs: Long, val bootCount: Int)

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

    /** Initial value of the launch-authenticated flag: an unprotected profile, or one still in its grace window. */
    fun initialLaunchAuthenticated(activeProfileHasPin: Boolean, withinGrace: Boolean = false): Boolean =
        !activeProfileHasPin || withinGrace

    /**
     * Whether [unlock] still covers [profileId]. Fails closed on an unknown boot count, a reboot, or a
     * clock that is now earlier than the unlock.
     */
    fun isUnlockValid(unlock: PinUnlock, profileId: String, window: PinGraceWindow, nowMs: Long, bootCount: Int?): Boolean {
        if (bootCount == null || unlock.bootCount != bootCount || unlock.profileId != profileId) return false
        val age = nowMs - unlock.atMs
        if (age < 0) return false
        return window.windowMs == null || age < window.windowMs
    }

    /**
     * Whose PIN protects the grace setting (it covers the whole TV): the active grown-up profile,
     * else any grown-up profile with a PIN, so a Kids profile cannot lengthen the window.
     * Null = no PIN exists anywhere.
     */
    fun graceSettingPinHolder(profiles: List<UserProfile>, activeId: String): UserProfile? =
        adultPinHolder(profiles, activeId) ?: profiles.firstOrNull { it.hasPin }

    private fun adultPinHolder(profiles: List<UserProfile>, activeId: String): UserProfile? {
        val adults = profiles.filter { it.hasPin && !it.isKids }
        return adults.firstOrNull { it.id == activeId } ?: adults.firstOrNull()
    }

    /**
     * Whose PIN a creation needs: only a non-Kids profile created while a Kids profile is active, and only when an
     * adult profile has a PIN. A Kids profile's PIN never counts. Null = no PIN needed.
     */
    fun profileCreationPinHolder(profiles: List<UserProfile>, activeId: String, newIsKids: Boolean): UserProfile? {
        if (newIsKids || profiles.firstOrNull { it.id == activeId }?.isKids != true) return null
        return adultPinHolder(profiles, activeId)
    }

    /**
     * Whose PIN a way out of Kids mode needs: an adult profile's, while the active profile is Kids (as published, or
     * as stored). Null = the viewer is not Kids, or no adult profile has a PIN.
     */
    fun kidsExitPinHolder(profiles: List<UserProfile>, activeId: String, viewerIsKids: Boolean = false): UserProfile? {
        val kids = viewerIsKids || profiles.firstOrNull { it.id == activeId }?.isKids == true
        return if (kids) adultPinHolder(profiles, activeId) else null
    }

    /** Turning Kids mode off on a protected profile collects its current PIN first; turning it on does not. */
    fun kidsOffNeedsPin(profile: UserProfile): Boolean = profile.isKids && profile.hasPin

    /** "Continue as <active>" must collect the PIN while a PIN-protected active profile is still locked. */
    fun continueRequiresPin(activeProfileHasPin: Boolean, launchAuthenticated: Boolean): Boolean =
        activeProfileHasPin && !launchAuthenticated

    /**
     * Back / dismiss of the profile picker may close it only when it does not expose a locked,
     * PIN-protected active profile. A picker opened later (Settings) is authenticated, so it closes.
     */
    fun canDismissPicker(activeProfileHasPin: Boolean, launchAuthenticated: Boolean): Boolean =
        !continueRequiresPin(activeProfileHasPin, launchAuthenticated)

    /**
     * Show the picker at launch with several profiles, or with one PIN-protected profile (ask the PIN).
     * Within the grace window the launch goes straight to the last profile's Home instead.
     */
    fun shouldShowPickerAtLaunch(profileCount: Int, activeProfileHasPin: Boolean, withinGrace: Boolean = false): Boolean =
        !withinGrace && (profileCount > 1 || activeProfileHasPin)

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
            is HubRoute.Player,
            is BrowseRoute -> !locked
        }
    }

    /** A deferred link is kept only while the picker can still unlock it; otherwise it is dropped. */
    fun shouldQueueDeferred(pickerShowing: Boolean): Boolean = pickerShowing

    /**
     * Picking the already-active profile is an unlock, so a deferred link survives it. Picking a different profile is
     * a viewer change, which drops the link.
     */
    fun isUnlockOfActive(pickedProfileId: String, activeProfileId: String): Boolean = pickedProfileId == activeProfileId

    /**
     * Whether a deferred deep link may be applied once the picker closes. Closing the picker
     * without choosing keeps the (PIN-protected) active profile, which was never unlocked,
     * so the link is dropped; unlocking that same profile applies it.
     */
    fun applyPendingAfterPickerClose(switchedViaPicker: Boolean, activeProfileHasPin: Boolean): Boolean =
        switchedViaPicker || !activeProfileHasPin
}
