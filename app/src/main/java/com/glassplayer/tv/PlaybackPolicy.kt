package com.glassplayer.tv

/**
 * The screen is held awake only while video is actually advancing. Paused, finished and failed
 * sessions release it so Google TV's ambient mode can protect an OLED panel from static frames.
 * Buffering counts as playing, so a network stall never drops into the screensaver.
 */
internal fun shouldKeepScreenOn(isPaused: Boolean, hasEnded: Boolean, errorMessage: String?): Boolean =
    !isPaused && !hasEnded && errorMessage.isNullOrBlank()
