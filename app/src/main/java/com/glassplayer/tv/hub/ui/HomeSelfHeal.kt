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
 * and on a backoff timer. Single-flight, and idle while the screen is off or the app is in the background.
 * Each attempt has a token; only the latest attempt may report back.
 */
class HomeSelfHeal(
    private val needsHeal: () -> Boolean,
    private val refresh: () -> Unit,
    private val scheduler: HealScheduler,
    private val onExhaustedChanged: (Boolean) -> Unit = {},
    private var screenOn: Boolean = true
) {
    private var inFlight = false
    private var failures = 0
    private var paused = false
    private var exhausted = false
    private var closed = false
    private var latestToken = 0L

    private val active: Boolean get() = screenOn && !paused && !closed

    @Synchronized
    fun trigger() {
        if (!active || inFlight || !needsHeal()) return
        fire()
    }

    @Synchronized
    fun onScreen(on: Boolean) {
        screenOn = on
        if (on) trigger() else scheduler.cancel()
    }

    @Synchronized
    fun onBackground() {
        paused = true
        scheduler.cancel()
    }

    @Synchronized
    fun onForeground() {
        paused = false
        trigger()
    }

    @Synchronized
    fun onRefreshStarted(): Long {
        if (!closed) {
            inFlight = true
            scheduler.cancel()
        }
        return ++latestToken
    }

    @Synchronized
    fun isLatest(token: Long): Boolean = !closed && token == latestToken

    @Synchronized
    fun onRefreshResult(token: Long, failed: Boolean) {
        if (!isLatest(token)) return
        inFlight = false
        if (!failed) {
            clearFailures()
            return
        }
        failures++
        setExhausted(failures >= HOME_HEAL_EXHAUSTED_AFTER)
        if (active) scheduler.postDelayed(homeHealDelayMs(failures)) { trigger() }
    }

    /** The attempt ended without an outcome (superseded, cancelled): not a failure, nothing scheduled. */
    @Synchronized
    fun onRefreshCancelled(token: Long) {
        if (isLatest(token)) inFlight = false
    }

    /** The viewer changed: forget the previous viewer's attempts and failures. */
    @Synchronized
    fun reset() {
        if (closed) return
        latestToken++
        inFlight = false
        clearFailures()
    }

    @Synchronized
    fun close() {
        closed = true
        scheduler.cancel()
    }

    private fun clearFailures() {
        failures = 0
        scheduler.cancel()
        setExhausted(false)
    }

    private fun fire() {
        inFlight = true
        scheduler.cancel()
        refresh()
    }

    private fun setExhausted(value: Boolean) {
        if (exhausted == value) return
        exhausted = value
        onExhaustedChanged(value)
    }
}
