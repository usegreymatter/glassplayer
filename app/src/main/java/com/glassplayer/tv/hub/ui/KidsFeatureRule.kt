package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import com.glassplayer.tv.hub.data.FlightRecorder

/** Every feature the Kids rule decides. */
internal enum class KidsFeature {
    PHONE_ORDER,
    PHONE_REMOTE_PLAY,
    PHONE_ASK_AI,
    PHONE_PLAYER_CONTROLS, // play/pause, seek, "what did they say", night mode
    MOVIE_NIGHT, // catalog, votes, pick
    WATCH_PARTY, // host, join, every room event
    TASTE_DNA,
    CLOUD, // screen, list, files, play, delete, order poller, Library matching
    CLOUD_PLAYBACK_FALLBACK,
    CLOUD_VOICE_MATCH,
    RADAR, // row, add, check, toasts
    DIAGNOSTICS, // details and logs
    HOME_CACHE, // auto-play and preload
    PHONE_SETUP_SAVE,
    PHONE_KEY_EXPORT, // asking the TV to release keys to a phone
    TV_ORDER_ADMITTED, // ordering an admitted title with the TV remote
    RECENT_SEARCHES, // show and record them
    DEVICE_SETTINGS // app update and install, connecting or disconnecting Real-Debrid and Trakt
}

/** The one Kids rule. No `else`: a new feature does not compile until it is decided here. */
internal fun kidsAllows(feature: KidsFeature): Boolean = when (feature) {
    KidsFeature.PHONE_ORDER,
    KidsFeature.PHONE_REMOTE_PLAY,
    KidsFeature.PHONE_ASK_AI,
    KidsFeature.MOVIE_NIGHT,
    KidsFeature.WATCH_PARTY,
    KidsFeature.TASTE_DNA,
    KidsFeature.CLOUD,
    KidsFeature.CLOUD_PLAYBACK_FALLBACK,
    KidsFeature.CLOUD_VOICE_MATCH,
    KidsFeature.RADAR,
    KidsFeature.DIAGNOSTICS,
    KidsFeature.PHONE_KEY_EXPORT,
    KidsFeature.RECENT_SEARCHES,
    KidsFeature.HOME_CACHE,
    KidsFeature.PHONE_SETUP_SAVE,
    KidsFeature.TV_ORDER_ADMITTED,
    KidsFeature.DEVICE_SETTINGS -> false
    KidsFeature.PHONE_PLAYER_CONTROLS -> true
}

/**
 * [kidsAllows] for the ACTIVE profile; adults may use everything. Main only: ask before any effect, and again after
 * each suspension together with the viewer stamp.
 */
internal fun HubViewModel.viewerAllows(feature: KidsFeature): Boolean =
    !activeProfile.value.isKids || kidsAllows(feature)

/** A Cloud request started for [owner] may still act: same viewer, who may use the Cloud. */
internal fun HubViewModel.cloudStillOwned(owner: Any): Boolean =
    owner === cloudOwner && viewerAllows(KidsFeature.CLOUD)

/**
 * What Settings may show of the flight recorder. [hidden] (Kids) keeps the numeric health counters and drops the
 * last-error text, which can name a title. The history itself is untouched.
 */
internal fun viewerFlightSummary(hidden: Boolean): FlightRecorder.Summary =
    FlightRecorder.summary().let { if (hidden) it.copy(lastError = null) else it }

/** Provided once by the hub nav host from the active profile. */
internal val LocalKidsViewer = compositionLocalOf { false }

/** True when the control for [feature] must not be shown. */
@Composable
@ReadOnlyComposable
internal fun kidsHides(feature: KidsFeature): Boolean = LocalKidsViewer.current && !kidsAllows(feature)
