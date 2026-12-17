package com.glassplayer.tv

/**
 * Pure sleep-timer deadline math, owned by the long-lived HubViewModel so a running timer survives
 * player-session hand-offs (Next Episode / Change Source rebuild the player composable).
 *
 * All instants are `SystemClock.elapsedRealtime()` values passed in by the caller (no Android deps).
 * Time spent paused does not count down: the caller reports it via [extendForPause].
 */
class SleepTimerClock {
    @Volatile var mode: SleepTimerMode = SleepTimerMode.OFF
        private set
    @Volatile private var deadlineMs: Long? = null

    /** Selects [newMode]; timed modes get a fresh deadline, OFF/END_OF_EPISODE have none. */
    fun set(newMode: SleepTimerMode, nowMs: Long) {
        mode = newMode
        deadlineMs = newMode.durationMs?.let { nowMs + it }
    }

    fun cancel() = set(SleepTimerMode.OFF, 0L)

    /** Remaining ms of a timed mode, or null when no countdown is armed. */
    fun remainingMs(nowMs: Long): Long? = deadlineMs?.let { (it - nowMs).coerceAtLeast(0L) }

    fun isExpired(nowMs: Long): Boolean = remainingMs(nowMs) == 0L

    /** Pushes the deadline out by [pausedMs] so paused time is not charged to the timer. */
    fun extendForPause(pausedMs: Long) {
        val d = deadlineMs ?: return
        if (pausedMs > 0L) deadlineMs = d + pausedMs
    }

    /**
     * Called when a player attaches. A countdown that already elapsed while no player was attached
     * is stale (the user left on their own) and is dropped rather than instantly killing playback.
     */
    fun dropIfStale(nowMs: Long) {
        if (isExpired(nowMs)) cancel()
    }
}
