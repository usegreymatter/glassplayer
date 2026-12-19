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

/**
 * Which surface a restore goes to. A surface [captured] at exit wins over the [attached] one, because the
 * player may have let go of it before a deferred restore runs. Once captured there is no fallback: an invalid
 * surface took its vote with it, and whatever is attached by then is a NEW surface. Used up by [take].
 */
internal class RestoreTarget<S : Any>(private val attached: () -> S?, private val isValid: (S) -> Boolean) {
    var captured: S? = null

    fun take(): S? {
        val target = captured ?: attached()
        captured = null
        return target?.takeIf(isValid)
    }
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

    private class Pending(val startMs: Long, val fps: Float, var onDone: (SwitchOutcome) -> Unit) {
        var cancelTimer: () -> Unit = {}
        var unregister: () -> Unit = {}
        var finished = false
        /** A [restore] arrived mid-switch: issue it once the switch settles, never back to back with it. */
        var restoreAfter = false
        val afterSettle = mutableListOf<() -> Unit>()
    }

    /** Wait window for this display: 3 s until a switch has been measured, shorter afterwards. */
    fun waitBudgetMs(): Long = waitBudgetFor(store.getSwitchMs(host.displayKey))

    /**
     * Requests an ALWAYS switch to [fps] and calls [onDone] exactly once (immediately with
     * [SwitchOutcome.Skipped] if the display already matches). A new call supersedes a pending one,
     * including its deferred restore.
     */
    fun switchTo(fps: Float, onWait: () -> Unit = {}, onDone: (SwitchOutcome) -> Unit) {
        cancelPending()
        if (host.currentRateMatches(fps)) {
            active = true
            host.requestAlwaysSwitch(fps) // pins the surface hint; no mode change expected
            onDone(SwitchOutcome.Skipped)
            return
        }
        val p = Pending(clock.nowMs(), fps, onDone)
        pending = p
        onWait()
        // Unrelated onDisplayChanged callbacks (HDR dataspace, ALLM...) must not end the wait: only a
        // callback after which the active mode really matches [fps] is the switch we are waiting for.
        p.unregister = host.listenForDisplayChange {
            if (host.currentRateMatches(p.fps)) finish(p, switched = true)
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
        if (switched && elapsed >= MIN_PLAUSIBLE_SWITCH_MS) {
            store.putSwitchMs(host.displayKey, elapsed.coerceAtMost(MAX_WAIT_MS))
        }
        if (p.restoreAfter) { // the caller already got Skipped from restore()
            active = false
            host.restoreDefault()
            p.afterSettle.forEach { it() }
            return
        }
        p.onDone(if (switched) SwitchOutcome.Switched(elapsed) else SwitchOutcome.TimedOut(elapsed))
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
     * Exit/stop: give the display back (setFrameRate(0f)). Idempotent. While a switch is still pending the
     * restore is deferred until it settles, so the display is not renegotiated twice back to back.
     * Returns true when a restore was issued or is covered (the caller must then NOT vote again).
     */
    fun restore(): Boolean {
        val p = pending
        if (p != null && !p.finished) {
            if (!p.restoreAfter) {
                p.restoreAfter = true
                val done = p.onDone
                p.onDone = {}
                done(SwitchOutcome.Skipped)
            }
            return true
        }
        if (active) {
            active = false
            host.restoreDefault()
            return true
        }
        return false
    }

    /**
     * A newer vote replaces the pending switch: stop waiting and forget it. No onDone, no restore, and any
     * deferred restore is dropped together with its [afterSettled] blocks. [restore] still works afterwards.
     */
    fun abandonPending() {
        val p = pending ?: return
        pending = null
        p.finished = true
        p.cancelTimer()
        p.unregister()
    }

    /** Runs [block] once a deferred restore has been issued; immediately when none is outstanding. */
    fun afterSettled(block: () -> Unit) {
        val p = pending
        if (p != null && !p.finished && p.restoreAfter) p.afterSettle += block else block()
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
