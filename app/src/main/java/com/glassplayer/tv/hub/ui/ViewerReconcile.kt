package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.isActive

/*
 * A view model's viewer is a copy of the device-wide active profile. Another activity's view model can change the
 * stored one, so this one follows: as the change is made, and again when it comes to the front.
 */

/** Once per view model, after its state exists. */
internal fun HubViewModel.followStoredViewer() = profileStore.follow { reconcileStoredViewer() }

/**
 * Main only, before answering a phone request: a change can reach the store unannounced, so follow it first. False
 * when this instance may still be looser than the stored viewer, or the store cannot be read. A request never
 * takes an instance out of Kids.
 */
internal fun HubViewModel.confirmStoredViewer(): Boolean {
    if (!profileStore.reload()) return false
    if (!behindStoredViewer()) return true
    reconcileStoredViewer()
    return !behindStoredViewer()
}

/**
 * Main only, changes nothing on screen: for setup requests, whose caller holds the settings lock. True when the
 * stored viewer is another profile whose PIN this instance never asked for, or cannot be read.
 */
internal fun HubViewModel.storedViewerIsLocked(): Boolean {
    if (!profileStore.reload()) return true
    if (!behindStoredViewer()) return false
    val stored = profileStore.activeEntry()
    return stored.id != activeProfile.value.id && profileStore.requiresPin(stored.id)
}

/** The stored viewer is someone else, or became Kids. A Kids copy of a now adult viewer is only stricter. */
private fun HubViewModel.behindStoredViewer(): Boolean {
    val held = activeProfile.value
    val stored = profileStore.activeEntry()
    if (held.isKids && !stored.isKids) return false
    return stored.id != held.id || stored.isKids != held.isKids
}

/**
 * Main only. Moves to the stored active profile through the viewer boundary. It never makes this instance less
 * restricted without a PIN: a Kids viewer stays Kids while an adult has a PIN, and another profile with a PIN
 * arrives locked.
 */
internal fun HubViewModel.reconcileStoredViewer() {
    if (!scope.isActive || !profileStore.reload()) return
    val current = activeProfile.value
    val profiles = profileStore.getProfiles()
    val next = profileStore.getActiveProfile()
    _profiles.value = profiles
    if (next.id == current.id && next.isKids == current.isKids) {
        _activeProfile.value = next
        return
    }
    if (current.isKids && !next.isKids && !mayPublishViewer(next, profiles)) return // KidsPinRules.kt

    val locked = next.hasPin && next.id != current.id
    playbackWatchClock.reset() // the previous viewer's watched time is never credited to this one
    moveProgressTo(next.id)
    launchAuthenticated = !locked // locked before published
    _activeProfile.value = next
    crossViewerBoundary(clearWatched = true, keepPlayer = false)
    _rdAccountInfo.value = null
    _showProfilePickerOnLaunch.value = locked
    if (locked) {
        backStack.clear() // Back must not reach the locked profile's screens
        backStack.add(HubRoute.Profiles)
        showRoute(HubRoute.Profiles)
    } else {
        navigateTo(HubRoute.Home)
    }
    refreshHome()
    refreshCredentials()
    refreshContinueWatchingAndCreds()
}
