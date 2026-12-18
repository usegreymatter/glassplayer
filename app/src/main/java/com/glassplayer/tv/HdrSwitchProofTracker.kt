package com.glassplayer.tv

/**
 * Learns that a display switches PQ content cleanly: the owner forced Match frame rate On for a PQ title, the
 * switch really happened, and the title then PLAYED for [KEEP_MS] (paused / buffering / errored time does not
 * count) without the owner backing out or leaving. Then [onProven] runs once with the display key bound at
 * switch time. Main-thread only; pure (clock/scheduler injected). The engine drives [setPlaying].
 */
class HdrSwitchProofTracker(
    private val clock: SwitchClock,
    private val scheduler: SwitchScheduler,
    private val onProven: (displayKey: String) -> Unit
) {
    private var armed = false
    private var displayKey = ""
    private var accumulatedMs = 0L
    private var playingSinceMs = -1L
    private var playing = false
    private var cancelTimer: () -> Unit = {}

    /** A matcher outcome. Only a real [SwitchOutcome.Switched] of a PQ title under override ON starts counting. */
    fun onOutcome(outcome: SwitchOutcome, pqEvidence: Boolean, override: TitleFrameRateOverride, displayKey: String = "") {
        if (outcome !is SwitchOutcome.Switched || !pqEvidence || override != TitleFrameRateOverride.ON) return
        cancel()
        armed = true
        this.displayKey = displayKey
        accumulatedMs = 0L
        if (playing) startRun()
    }

    /** True while a proof window is counting (armed), whether or not playback is currently running. */
    fun isArmed(): Boolean = armed

    /** Engine playback state: true only while frames are really advancing. Remembered even when not armed. */
    fun setPlaying(isPlaying: Boolean) {
        if (isPlaying == playing) return
        playing = isPlaying
        if (!armed) return
        if (isPlaying) startRun() else stopRun()
    }

    /** Off/Auto (anything but On) cancels. */
    fun onOverrideChanged(next: TitleFrameRateOverride) {
        if (next != TitleFrameRateOverride.ON) cancel()
    }

    /** Release / stop / error / end / surface loss / lost conditions before the window ends. Keeps [playing]. */
    fun cancel() {
        cancelTimer()
        cancelTimer = {}
        armed = false
        accumulatedMs = 0L
        playingSinceMs = -1L
    }

    /** Proves once enough playing time has accumulated. */
    fun check() {
        if (!armed || KEEP_MS - playedMs() > TOLERANCE_MS) return
        val key = displayKey
        cancel()
        onProven(key)
    }

    /**
     * The scheduled timer. A Handler delay (uptime clock) can fire a hair before the elapsedRealtime-based
     * [playedMs] reaches [KEEP_MS]; a plain `played < KEEP_MS` check then dropped the proof for good because
     * nothing re-armed the timer. Within [TOLERANCE_MS] it proves; otherwise, while still playing, it re-arms.
     */
    private fun onTimer() {
        if (!armed) return
        val remaining = KEEP_MS - playedMs()
        if (remaining <= TOLERANCE_MS) {
            check()
        } else if (playingSinceMs >= 0L) {
            cancelTimer = scheduler.schedule(remaining) { onTimer() }
        }
    }

    private fun playedMs(): Long =
        accumulatedMs + if (playingSinceMs >= 0L) clock.nowMs() - playingSinceMs else 0L

    private fun startRun() {
        playingSinceMs = clock.nowMs()
        cancelTimer()
        cancelTimer = scheduler.schedule((KEEP_MS - accumulatedMs).coerceAtLeast(0L)) { onTimer() }
    }

    private fun stopRun() {
        cancelTimer()
        cancelTimer = {}
        if (playingSinceMs >= 0L) accumulatedMs += clock.nowMs() - playingSinceMs
        playingSinceMs = -1L
    }

    companion object {
        const val KEEP_MS = 10L * 60_000L
        const val TOLERANCE_MS = 50L
    }
}
