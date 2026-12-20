package com.glassplayer.tv.hub.ui

/** PIN error text to render: the caller's message, hidden only while the user types a new attempt. */
internal fun pinErrorToShow(errorMessage: String?, typingNewAttempt: Boolean): String? =
    if (typingNewAttempt) null else errorMessage?.takeIf { it.isNotBlank() }

/**
 * The launch picker (unauthenticated, PIN-locked) must not offer "Add profile": the new PIN-less profile would be
 * switched to with launchAuthenticated = true and unlock Home. Authenticated pickers (Settings) and PIN-less setups keep it.
 */
internal fun canAddProfileAtLaunch(launchAuthenticated: Boolean, anyProfileHasPin: Boolean): Boolean =
    launchAuthenticated || !anyProfileHasPin
