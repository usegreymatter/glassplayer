package com.glassplayer.tv

/**
 * Learns that a display switches PQ content cleanly: the owner forced Match frame rate On for a PQ title, the
 * switch really happened, and playback then kept going for [KEEP_MS] without the owner backing out
 * (setting the title Off/Auto) or leaving. Then [onProven] runs once. Main-thread only; pure (clock/scheduler injected).
 */
class HdrSwitchProofTracker(
    private val clock: SwitchClock,
    private val scheduler: SwitchScheduler,
    private val onProven: () -> Unit
) {
    private var startMs = -1L
    private var cancelTimer: () -> Unit = {}

    /** A matcher outcome. Only a real [SwitchOutcome.Switched] of a PQ title under override ON starts the window. */
    fun onOutcome(outcome: SwitchOutcome, pqEvidence: Boolean, override: TitleFrameRateOverride) {
        if (outcome !is SwitchOutcome.Switched || !pqEvidence || override != TitleFrameRateOverride.ON) return
        cancel()
        startMs = clock.nowMs()
        cancelTimer = scheduler.schedule(KEEP_MS) { check() }
    }

    /** Off/Auto (anything but On) cancels. */
    fun onOverrideChanged(next: TitleFrameRateOverride) {
        if (next != TitleFrameRateOverride.ON) cancel()
    }

    /** Release / stop / surface loss before the window ends. */
    fun cancel() {
        cancelTimer()
        cancelTimer = {}
        startMs = -1L
    }

    /** Proves once the window has fully elapsed. */
    fun check() {
        if (startMs < 0L || clock.nowMs() - startMs < KEEP_MS) return
        cancel()
        onProven()
    }

    companion object { const val KEEP_MS = 10L * 60_000L }
}
