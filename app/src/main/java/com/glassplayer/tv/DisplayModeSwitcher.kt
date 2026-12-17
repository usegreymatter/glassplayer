package com.glassplayer.tv

/** Monotonic millisecond clock (injected so switch timing is testable). */
fun interface SwitchClock { fun nowMs(): Long }

/** Cancellable one-shot timer (injected; Android impl posts to the main looper). */
interface SwitchScheduler {
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
}

/** The display + surface side effects of a mode switch (Android impl: AndroidDisplayModeHost). */
interface DisplayModeHost {
    /** Stable key for this display (id + name) used to store its measured switch time. */
    val displayKey: String

    /** Whether the display is already running at a rate that matches [fps] (nothing to wait for). */
    fun currentRateMatches(fps: Float): Boolean

    /** Surface.setFrameRate(fps, FIXED_SOURCE, CHANGE_FRAME_RATE_ALWAYS). */
    fun requestAlwaysSwitch(fps: Float)

    /** Surface.setFrameRate(0f, ...) to hand the mode back to the system. */
    fun restoreDefault()

    /** Registers for DisplayManager onDisplayChanged; returns an unregister handle. */
    fun listenForDisplayChange(onChanged: () -> Unit): () -> Unit
}

/** Persistence of measured per-display switch times. */
interface SwitchTimeStore {
    fun getSwitchMs(displayKey: String): Long?
    fun putSwitchMs(displayKey: String, ms: Long)
}

sealed class SwitchOutcome {
    /** onDisplayChanged arrived after [elapsedMs]. */
    data class Switched(val elapsedMs: Long) : SwitchOutcome()
    /** No display change within [waitedMs]; playback proceeds regardless. */
    data class TimedOut(val waitedMs: Long) : SwitchOutcome()
    /** The display already matched, or the switch was cancelled; nothing was waited for. */
    object Skipped : SwitchOutcome()
}

/**
 * The one place that performs and times an app-driven display mode switch. Both engines call it.
 * Wait is capped at [MAX_WAIT_MS]; once a display's switch time has been measured the cap shrinks to
 * measured x 1.5 + 300 ms (never below [MIN_WAIT_MS], never above [MAX_WAIT_MS]).
 */
class DisplayModeSwitcher(
    private val host: DisplayModeHost,
    private val clock: SwitchClock,
    private val scheduler: SwitchScheduler,
    private val store: SwitchTimeStore
) {
    private var pending: Pending? = null
    private var active = false

    private class Pending(val startMs: Long, val onDone: (SwitchOutcome) -> Unit) {
        var cancelTimer: () -> Unit = {}
        var unregister: () -> Unit = {}
        var finished = false
    }

    /** Wait window for this display: 3 s until a switch has been measured, shorter afterwards. */
    fun waitBudgetMs(): Long = waitBudgetFor(store.getSwitchMs(host.displayKey))

    /**
     * Requests an ALWAYS switch to [fps] and calls [onDone] exactly once (immediately with
     * [SwitchOutcome.Skipped] if the display already matches). A new call supersedes a pending one.
     */
    fun switchTo(fps: Float, onWait: () -> Unit = {}, onDone: (SwitchOutcome) -> Unit) {
        cancelPending()
        if (host.currentRateMatches(fps)) {
            active = true
            host.requestAlwaysSwitch(fps) // pins the surface hint; no mode change expected
            onDone(SwitchOutcome.Skipped)
            return
        }
        val p = Pending(clock.nowMs(), onDone)
        pending = p
        onWait()
        // Unrelated onDisplayChanged callbacks (HDR dataspace, ALLM...) must not end the wait: only a
        // callback after which the active mode really matches [fps] is the switch we are waiting for.
        p.unregister = host.listenForDisplayChange {
            if (host.currentRateMatches(fps)) finish(p, switched = true)
        }
        val budget = waitBudgetMs()
        p.cancelTimer = scheduler.schedule(budget) { finish(p, switched = false) }
        active = true
        host.requestAlwaysSwitch(fps)
    }

    private fun finish(p: Pending, switched: Boolean) {
        if (p.finished) return
        p.finished = true
        p.cancelTimer()
        p.unregister()
        if (pending === p) pending = null
        val elapsed = (clock.nowMs() - p.startMs).coerceAtLeast(0L)
        if (switched) {
            if (elapsed >= MIN_PLAUSIBLE_SWITCH_MS) {
                store.putSwitchMs(host.displayKey, elapsed.coerceAtMost(MAX_WAIT_MS))
            }
            p.onDone(SwitchOutcome.Switched(elapsed))
        } else {
            p.onDone(SwitchOutcome.TimedOut(elapsed))
        }
    }

    private fun cancelPending() {
        val p = pending ?: return
        if (p.finished) return
        p.finished = true
        p.cancelTimer()
        p.unregister()
        pending = null
        p.onDone(SwitchOutcome.Skipped)
    }

    /**
     * Exit/stop: abandon any wait and give the display back (setFrameRate(0f)). Idempotent.
     * Returns true when an explicit restore was issued (the caller must then NOT vote again on the same surface).
     */
    fun restore(): Boolean {
        cancelPending()
        if (active) {
            active = false
            host.restoreDefault()
            return true
        }
        return false
    }

    companion object {
        const val MAX_WAIT_MS = 3_000L
        const val MIN_WAIT_MS = 500L

        /** A real HDMI mode switch never completes faster than this; shorter measurements are noise and are not stored. */
        const val MIN_PLAUSIBLE_SWITCH_MS = 200L

        fun waitBudgetFor(measuredMs: Long?): Long =
            if (measuredMs == null || measuredMs < MIN_PLAUSIBLE_SWITCH_MS) MAX_WAIT_MS
            else (measuredMs * 3 / 2 + 300L).coerceIn(MIN_WAIT_MS, MAX_WAIT_MS)
    }
}
