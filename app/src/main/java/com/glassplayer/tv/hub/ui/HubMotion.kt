package com.glassplayer.tv.hub.ui

import android.animation.ValueAnimator
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween

/**
 * The one motion token for focus, scale, fade and screen transitions: one duration, one decelerate easing.
 * With the system "Remove animations" setting on (ANIMATOR_DURATION_SCALE == 0) it collapses to a snap,
 * including image crossfades, which Compose's own motion scale does not reach.
 * Ambient motion (backdrop colour glow, screensaver, paused frame, voice waveform) is deliberately separate.
 */
object HubMotion {
    const val DurationMs = 180
    val Easing: Easing = LinearOutSlowInEasing

    private val animationsEnabled: Boolean get() = ValueAnimator.areAnimatorsEnabled()

    internal fun durationFor(enabled: Boolean): Int = if (enabled) DurationMs else 0

    internal fun <T> specFor(enabled: Boolean): FiniteAnimationSpec<T> =
        if (enabled) tween(DurationMs, easing = Easing) else snap()

    /** For APIs that take milliseconds (image crossfade). */
    fun durationMs(): Int = durationFor(animationsEnabled)
    fun <T> spec(): FiniteAnimationSpec<T> = specFor(animationsEnabled)
    fun fadeIn(): EnterTransition = androidx.compose.animation.fadeIn(spec())
    fun fadeOut(): ExitTransition = androidx.compose.animation.fadeOut(spec())
}
