package com.glassplayer.tv

import android.app.Activity
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational

/**
 * Pure policy & Android Picture-in-Picture parameter helpers for phone/tablet playback:
 * - Split-screen / foldable multi-window `onPause()` keeps visible video playing (`onStop()` pauses on true hide).
 * - Clamps video aspect ratios to Android's valid PiP window bounds `[0.418410, 2.390000]` so 2.40:1 rips never throw
 *   `IllegalArgumentException` and 2.39:1 cinema releases avoid 16:9 double-letterboxing.
 * - Enables API 31+ seamless gesture-nav `setAutoEnterEnabled` + `setSeamlessResizeEnabled` only while actively playing.
 */
internal fun shouldPauseOnActivityPause(inPip: Boolean, inMultiWindowMode: Boolean): Boolean =
    !inPip && !inMultiWindowMode

internal fun isEligibleForPip(state: PlayerUiState?, isTv: Boolean): Boolean =
    state != null &&
        !isTv &&
        !state.isPaused &&
        !state.hasEnded &&
        state.durationSec > 0.0 &&
        state.errorMessage.isNullOrBlank()

internal fun clampPipAspectRatio(videoWidth: Int, videoHeight: Int): Pair<Int, Int> {
    if (videoWidth <= 0 || videoHeight <= 0) return 16 to 9
    val ratio = videoWidth.toDouble() / videoHeight.toDouble()
    return when {
        !ratio.isFinite() || ratio <= 0.0 -> 16 to 9
        ratio > MAX_PIP_RATIO -> 239 to 100
        ratio < MIN_PIP_RATIO -> 4185 to 10_000
        else -> {
            val divisor = gcd(videoWidth, videoHeight).coerceAtLeast(1)
            (videoWidth / divisor) to (videoHeight / divisor)
        }
    }
}

internal fun buildPipParams(
    state: PlayerUiState?,
    isTv: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT
): PictureInPictureParams? {
    if (isTv || sdkInt < Build.VERSION_CODES.O) return null
    val (num, den) = clampPipAspectRatio(state?.videoWidth ?: 0, state?.videoHeight ?: 0)
    val builder = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(num, den))
    if (sdkInt >= Build.VERSION_CODES.S) {
        builder.setAutoEnterEnabled(isEligibleForPip(state, isTv = false))
        builder.setSeamlessResizeEnabled(true)
    }
    return builder.build()
}

internal fun syncActivityPipParams(
    activity: Activity,
    state: PlayerUiState?,
    isTv: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT
) {
    if (isTv || sdkInt < Build.VERSION_CODES.O) return
    val params = buildPipParams(state, isTv = false, sdkInt = sdkInt) ?: return
    runCatching { activity.setPictureInPictureParams(params) }
}

private const val MIN_PIP_RATIO = 0.4185
private const val MAX_PIP_RATIO = 2.39

private tailrec fun gcd(a: Int, b: Int): Int =
    if (b == 0) kotlin.math.abs(a) else gcd(b, a % b)
