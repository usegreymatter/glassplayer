package com.glassplayer.tv

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy

// Position ticks ~4x/s. Splitting it from the rest of PlayerUiState keeps the player screen and
// overlay from recomposing on every tick; only scopes that read PlaybackPosition do.

data class PlaybackPosition(val positionSec: Double = 0.0, val bufferedAheadSec: Double = 0.0)

// positionSec / bufferedAheadSec are zeroed here: read them from PlaybackPosition instead.
internal fun PlayerUiState.withoutPlaybackPosition(): PlayerUiState =
    copy(positionSec = 0.0, bufferedAheadSec = 0.0)

internal fun playbackChromeState(source: State<PlayerUiState>): State<PlayerUiState> =
    derivedStateOf(structuralEqualityPolicy()) { source.value.withoutPlaybackPosition() }

internal fun playbackPositionState(source: State<PlayerUiState>): State<PlaybackPosition> =
    derivedStateOf(structuralEqualityPolicy()) {
        PlaybackPosition(source.value.positionSec, source.value.bufferedAheadSec)
    }

// True inside the final [triggerRemainingSec] of the video or past the start of its end credits.
internal fun isInUpNextWindow(
    positionSec: Double,
    durationSec: Double,
    creditsStartSec: Double?,
    triggerRemainingSec: Double
): Boolean {
    val inFinalStretch = durationSec > triggerRemainingSec &&
        (durationSec - positionSec).coerceAtLeast(0.0) <= triggerRemainingSec
    return inFinalStretch || (creditsStartSec != null && positionSec >= creditsStartSec)
}
