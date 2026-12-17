package com.glassplayer.tv

/**
 * "Still watching?" policy: counts consecutive Up Next countdowns that fired with no remote input.
 * Lives in the HubViewModel because the player overlay is recreated for every episode.
 * Pure logic, no Android types.
 */
object StillWatchingSelection {
    /** Explicit (non-toggling) D-pad mapping: Left = "Keep watching" focused, Right = "Stop" focused. */
    fun keepFocusedAfterHorizontal(isLeft: Boolean): Boolean = isLeft
}

class BingeGuard {
    var autoAdvances: Int = 0
        private set

    /** Any remote key, LAN-remote command or voice command: the viewer is clearly there. */
    fun onUserInput() {
        autoAdvances = 0
    }

    /** Leaving the player or choosing "Keep watching". */
    fun reset() {
        autoAdvances = 0
    }

    /**
     * The Up Next countdown ran out unattended. Returns true to start the next episode (and counts it),
     * false when the viewer must confirm first. [threshold] <= 0 or [suppressed] (Watch Party, End-of-Episode
     * sleep timer) means the guard is off: always advance, never count.
     */
    fun onAutoAdvanceDue(threshold: Int, suppressed: Boolean): Boolean {
        if (threshold <= 0 || suppressed) return true
        if (autoAdvances >= threshold) return false
        autoAdvances++
        return true
    }
}
