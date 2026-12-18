package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Test

/** T7 item 5: the Handler (uptime) timer can fire 1 ms before the elapsedRealtime-based played time reaches 10 min. */
class HdrSwitchProofEdgeTest {
    private class Sched : SwitchScheduler {
        var now = 0L
        var proven = 0
        var task: (() -> Unit)? = null
        var lastDelay = -1L
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            this.task = task; lastDelay = delayMs
            return { this.task = null }
        }
        fun fire() { val t = task; task = null; t?.invoke() }
    }

    private fun tracker(s: Sched) = HdrSwitchProofTracker(SwitchClock { s.now }, s) { s.proven++ }
    private val switched = SwitchOutcome.Switched(900)

    @Test
    fun timerFiringOneMsEarly_stillProves() {
        val s = Sched(); val t = tracker(s)
        t.setPlaying(true)
        t.onOutcome(switched, true, TitleFrameRateOverride.ON, "d")
        s.now = HdrSwitchProofTracker.KEEP_MS - 1L // timer fires, clock reads 1 ms short
        s.fire()
        assertEquals(1, s.proven)
    }

    @Test
    fun timerFiringFarTooEarly_rearmsForTheRemainder_thenProves() {
        val s = Sched(); val t = tracker(s)
        t.setPlaying(true)
        t.onOutcome(switched, true, TitleFrameRateOverride.ON, "d")
        s.now = HdrSwitchProofTracker.KEEP_MS - 5_000L
        s.fire()
        assertEquals(0, s.proven)
        assertEquals(5_000L, s.lastDelay)
        s.now = HdrSwitchProofTracker.KEEP_MS
        s.fire()
        assertEquals(1, s.proven)
    }

    @Test
    fun manualCheck_stillRejectsAMinuteShort() {
        val s = Sched(); val t = tracker(s)
        t.setPlaying(true)
        t.onOutcome(switched, true, TitleFrameRateOverride.ON, "d")
        s.now = HdrSwitchProofTracker.KEEP_MS - 60_000L
        t.check()
        assertEquals(0, s.proven)
    }
}
