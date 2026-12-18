package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.glassplayer.tv.hub.data.PlaybackWatchClock
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Title/episode identity for [PlaybackWatchClock]; null for sessions that never write progress. */
internal fun HubPlaybackSession.watchSessionKey(): String? =
    meta?.let { "${it.mediaType.lowercase()}:${it.tmdbId}:$season:$episode" }

/** Real playback: the engine is neither paused, buffering/seeking, errored nor ended, and a video frame size is known. */
internal fun PlayerUiState.isActuallyPlaying(): Boolean =
    !isPaused && !isBuffering && !hasEnded && errorMessage == null && videoWidth > 0

/** Feeds [clock] once a second with whether the player is really playing; the clock is reset by the player-exit / profile lifecycle, not here. */
@Composable
internal fun PlaybackWatchSampler(clock: PlaybackWatchClock?, session: HubPlaybackSession?, playing: Boolean) {
    val isPlaying by rememberUpdatedState(playing)
    val key = session?.watchSessionKey()
    LaunchedEffect(clock, key) {
        if (clock == null || key == null) return@LaunchedEffect
        clock.beginSession(key)
        while (isActive) {
            clock.sample(android.os.SystemClock.elapsedRealtime(), isPlaying)
            delay(1_000L)
        }
    }
}
