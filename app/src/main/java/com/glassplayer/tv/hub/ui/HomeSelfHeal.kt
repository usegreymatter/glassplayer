package com.glassplayer.tv.hub.ui

val HOME_HEAL_BACKOFF_MS = longArrayOf(2000, 5000, 15000, 60000)
const val HOME_HEAL_EXHAUSTED_AFTER = 4

fun homeHealDelayMs(failures: Int): Long =
    HOME_HEAL_BACKOFF_MS[(failures - 1).coerceIn(0, HOME_HEAL_BACKOFF_MS.lastIndex)]

/** A single pending timer: [postDelayed] replaces any earlier task, [cancel] drops it. */
interface HealScheduler {
    fun postDelayed(delayMs: Long, task: () -> Unit)
    fun cancel()
}

/**
 * Retries a failed Home catalog load until it succeeds: on any [trigger] (network, resume, screen on)
 * and on a backoff timer. Single-flight, and idle while the screen is off.
 */
class HomeSelfHeal(
    private val needsHeal: () -> Boolean,
    private val refresh: () -> Unit,
    private val scheduler: HealScheduler,
    private val onExhaustedChanged: (Boolean) -> Unit = {}
) {
    private var inFlight = false
    private var failures = 0
    private var screenOn = true
    private var exhausted = false

    @Synchronized
    fun trigger() {
        if (!screenOn || inFlight || !needsHeal()) return
        fire()
    }

    @Synchronized
    fun onScreen(on: Boolean) {
        screenOn = on
        if (on) trigger() else scheduler.cancel()
    }

    @Synchronized
    fun onRefreshStarted() {
        inFlight = true
        scheduler.cancel()
    }

    @Synchronized
    fun onRefreshResult(failed: Boolean) {
        inFlight = false
        if (!failed) {
            failures = 0
            scheduler.cancel()
            setExhausted(false)
            return
        }
        failures++
        setExhausted(failures >= HOME_HEAL_EXHAUSTED_AFTER)
        if (screenOn) scheduler.postDelayed(homeHealDelayMs(failures)) { onTimer() }
    }

    @Synchronized
    private fun onTimer() {
        if (screenOn && !inFlight && needsHeal()) fire()
    }

    @Synchronized
    private fun fire() {
        inFlight = true
        scheduler.cancel()
        refresh()
    }

    @Synchronized
    private fun setExhausted(value: Boolean) {
        if (exhausted == value) return
        exhausted = value
        onExhaustedChanged(value)
    }
}
