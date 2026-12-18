package com.glassplayer.tv.hub.ui

import android.content.Context
import com.glassplayer.tv.R

/** Localised [PinAttemptLimiter.message]: same rounding (seconds up, minutes once above 90 s). */
internal fun pinLockoutText(context: Context, remainingMs: Long): String {
    val secs = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
    return if (secs > 90L) context.getString(R.string.profile_pin_locked_minutes, (secs + 59L) / 60L)
    else context.getString(R.string.profile_pin_locked_seconds, secs)
}
