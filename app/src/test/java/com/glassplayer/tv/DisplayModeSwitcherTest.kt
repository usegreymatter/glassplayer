package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayModeSwitcherTest {

    private class FakeClock : SwitchClock { var now = 0L; override fun nowMs() = now }

    private class FakeScheduler(private val clock: FakeClock) : SwitchScheduler {
        private class Timer(val at: Long, val task: () -> Unit) { var cancelled = false }
        private val timers = mutableListOf<Timer>()
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val t = Timer(clock.now + delayMs, task); timers += t
            return { t.cancelled = true }
        }
        fun advance(ms: Long) {
            clock.now += ms
            timers.filter { !it.cancelled && it.at <= clock.now }.forEach { it.cancelled = true; it.task() }
        }
        fun pending() = timers.count { !it.cancelled }
    }

    private class FakeHost(var matches: Boolean = false) : DisplayModeHost {
        override val displayKey = "0_FakeTV"
        var requested = mutableListOf<Float>()
        var restores = 0
        var listener: (() -> Unit)? = null
        override fun currentRateMatches(fps: Float) = matches
        override fun requestAlwaysSwitch(fps: Float) { requested += fps }
        override fun restoreDefault() { restores++ }
        override fun listenForDisplayChange(onChanged: () -> Unit): () -> Unit { listener = onChanged; return { listener = null } }
        fun fireChange() { listener?.invoke() }
    }

    private class MapStore : SwitchTimeStore {
        val m = mutableMapOf<String, Long>()
        override fun getSwitchMs(displayKey: String) = m[displayKey]
        override fun putSwitchMs(displayKey: String, ms: Long) { m[displayKey] = ms }
    }

    private val clock = FakeClock()
    private val sched = FakeScheduler(clock)
    private val host = FakeHost()
    private val store = MapStore()
    private val sw = DisplayModeSwitcher(host, clock, sched, store)
    private val outcomes = mutableListOf<SwitchOutcome>()
    private var waits = 0

    private fun start(fps: Float = 23.976f) = sw.switchTo(fps, onWait = { waits++ }) { outcomes += it }

    @Test
    fun displayChangeReleasesAndRecordsMeasuredTime() {
        start()
        assertEquals(listOf(23.976f), host.requested)
        assertEquals(1, waits)
        clock.now = 1_200
        host.matches = true
        host.fireChange()
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.Switched(1_200)), outcomes)
        assertEquals(1_200L, store.m["0_FakeTV"])
        assertEquals(0, sched.pending())
        assertNull(host.listener)
    }

    @Test
    fun noChangeTimesOutAtThreeSecondsAndRecordsNothing() {
        start()
        sched.advance(2_999); assertTrue(outcomes.isEmpty())
        sched.advance(1)
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.TimedOut(3_000)), outcomes)
        assertTrue(store.m.isEmpty())
        assertNull(host.listener)
    }

    @Test
    fun measuredTimeShortensNextWaitButStaysCapped() {
        store.m["0_FakeTV"] = 800
        assertEquals(1_500L, sw.waitBudgetMs())
        start()
        sched.advance(1_499); assertTrue(outcomes.isEmpty())
        sched.advance(1); assertEquals(1, outcomes.size)
        assertEquals(3_000L, DisplayModeSwitcher.waitBudgetFor(null))
        assertEquals(3_000L, DisplayModeSwitcher.waitBudgetFor(9_999))
        assertEquals(675L, DisplayModeSwitcher.waitBudgetFor(250))
        // implausibly short stored times (poisoned data) are ignored -> full wait
        assertEquals(3_000L, DisplayModeSwitcher.waitBudgetFor(10))
        assertEquals(3_000L, DisplayModeSwitcher.waitBudgetFor(199))
    }

    @Test
    fun outcomeDeliveredExactlyOnce() {
        start()
        clock.now = 500
        host.matches = true
        host.fireChange(); host.fireChange(); sched.advance(5_000)
        assertEquals(1, outcomes.size)
    }

    @Test
    fun unrelatedDisplayChangeDoesNotEndWaitOrRecordTime() {
        start()
        clock.now = 50
        host.fireChange() // still 60 Hz: not our switch
        assertTrue(outcomes.isEmpty())
        assertTrue(store.m.isEmpty())
        assertEquals(1, sched.pending())
        clock.now = 1_800
        host.matches = true
        host.fireChange()
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.Switched(1_800)), outcomes)
        assertEquals(1_800L, store.m["0_FakeTV"])
    }

    @Test
    fun implausiblyFastMatchedSwitchIsNotStored() {
        start()
        clock.now = 80
        host.matches = true
        host.fireChange()
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.Switched(80)), outcomes)
        assertTrue(store.m.isEmpty())
    }

    @Test
    fun restoreReportsWhetherItIssuedAnExplicitVote() {
        assertEquals(false, sw.restore())
        start()
        assertEquals(true, sw.restore())
        assertEquals(false, sw.restore())
    }

    @Test
    fun alreadyMatchingDisplaySkipsWaiting() {
        host.matches = true
        start()
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.Skipped), outcomes)
        assertEquals(0, waits)
        assertEquals(0, sched.pending())
    }

    @Test
    fun restoreCancelsWaitAndResetsFrameRate() {
        start()
        sw.restore()
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.Skipped), outcomes)
        assertEquals(1, host.restores)
        assertEquals(0, sched.pending())
        sw.restore() // idempotent
        assertEquals(1, host.restores)
    }

    @Test
    fun restoreWithoutSwitchDoesNothing() {
        sw.restore()
        assertEquals(0, host.restores)
    }

    @Test
    fun newSwitchSupersedesPending() {
        start(23.976f)
        start(25f)
        assertEquals(listOf(23.976f, 25f), host.requested)
        assertEquals(SwitchOutcome.Skipped, outcomes[0])
        clock.now = 700; host.matches = true; host.fireChange()
        assertEquals(2, outcomes.size)
        assertEquals(SwitchOutcome.Switched(700), outcomes[1])
    }
}
