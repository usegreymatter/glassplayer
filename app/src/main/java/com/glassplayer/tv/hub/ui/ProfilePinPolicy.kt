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
     * A deep link must not skip the launch profile picker when the profile it would open under
     * is PIN-protected. In that case it is deferred until a profile is unlocked via the picker.
     */
    fun deepLinkDecision(pickerShowing: Boolean, activeProfileHasPin: Boolean): DeepLinkDecision =
        if (pickerShowing && activeProfileHasPin) DeepLinkDecision.DEFER_UNTIL_PROFILE_UNLOCKED
        else DeepLinkDecision.OPEN_NOW

    /**
     * Whether a deferred deep link may be applied once the picker closes. Closing the picker
     * without choosing keeps the (PIN-protected) active profile, which was never unlocked,
     * so the link is dropped; a successful switch (PIN verified by switchProfile) applies it.
     */
    fun applyPendingAfterPickerClose(switchedViaPicker: Boolean, activeProfileHasPin: Boolean): Boolean =
        switchedViaPicker || !activeProfileHasPin
}
