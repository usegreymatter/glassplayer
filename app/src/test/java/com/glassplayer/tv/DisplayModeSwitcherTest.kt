package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
        var vote = 0f
        var listener: (() -> Unit)? = null
        override fun currentRateMatches(fps: Float) = matches
        override fun requestAlwaysSwitch(fps: Float) { requested += fps; vote = fps }
        override fun restoreDefault() { restores++; vote = 0f }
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
    fun restoreReportsWhetherAVoteIsIssuedOrCovered() {
        assertEquals(false, sw.restore())
        start()
        assertEquals(true, sw.restore())
        assertEquals(true, sw.restore()) // still pending: still covered
        sched.advance(3_000)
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
    fun restoreDuringSwitchWaitsForTheDisplayChange() {
        start()
        assertEquals(true, sw.restore())
        assertEquals(true, sw.restore())
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.Skipped), outcomes)
        assertEquals(0, host.restores)
        clock.now = 1_200; host.matches = true; host.fireChange()
        assertEquals(1, host.restores)
        assertEquals(1, outcomes.size)
        assertEquals(1_200L, store.m["0_FakeTV"]) // the measurement is still kept
        assertEquals(0, sched.pending())
        assertNull(host.listener)
        assertEquals(false, sw.restore())
        assertEquals(1, host.restores)
    }

    @Test
    fun restoreDuringSwitchFallsBackToTheTimeout() {
        start()
        sw.restore()
        sched.advance(2_999); assertEquals(0, host.restores)
        sched.advance(1); assertEquals(1, host.restores)
        sched.advance(5_000); assertEquals(1, host.restores)
        assertEquals(1, outcomes.size)
    }

    @Test
    fun newSwitchSupersedesADeferredRestore() {
        start(23.976f)
        sw.restore()
        var settled = 0
        sw.afterSettled { settled++ }
        start(25f)
        assertEquals(0, host.restores)
        assertEquals(1, sched.pending())
        assertEquals(listOf<SwitchOutcome>(SwitchOutcome.Skipped), outcomes) // the first caller hears once
        clock.now = 700; host.matches = true; host.fireChange()
        assertEquals(listOf(SwitchOutcome.Skipped, SwitchOutcome.Switched(700)), outcomes)
        assertEquals(0, host.restores)
        assertEquals(0, settled)
    }

    @Test
    fun afterSettledRunsAfterTheDeferredRestore() {
        var seen = -1
        sw.afterSettled { seen = host.restores } // nothing pending
        assertEquals(0, seen)
        start()
        seen = -1
        sw.afterSettled { seen = host.restores } // pending without a restore: runs now
        assertEquals(0, seen)
        sw.restore()
        seen = -1
        sw.afterSettled { seen = host.restores }
        assertEquals(-1, seen)
        sched.advance(3_000)
        assertEquals(1, seen)
    }

    @Test
    fun restoreWithoutSwitchDoesNothing() {
        sw.restore()
        assertEquals(0, host.restores)
    }

    @Test
    fun capturedSurfaceIsRestoredAfterThePlayerLetGoOfIt() {
        var attached: String? = "old"
        val target = RestoreTarget({ attached }) { true }
        target.captured = "old"
        attached = null // released right after the exit
        assertEquals("old", target.take())
        assertNull(target.captured) // used up
        attached = "new"
        assertEquals("new", target.take())
    }

    @Test
    fun destroyedCapturedSurfaceNeverRedirectsTheRestoreToANewOne() {
        val target = RestoreTarget({ "new" }) { it != "old" }
        target.captured = "old"
        assertNull(target.take())
    }

    @Test
    fun exitCapturesTheSurfaceBeforeRestoring() {
        val matcher = listOf("src/main/java", "app/src/main/java")
            .map { File("$it/com/glassplayer/tv/FrameRateMatcher.kt") }.first { it.exists() }.readText()
        val body = matcher.substringAfter("fun restoreAndReset(").substringBefore("\n    }")
        val capture = body.indexOf("host.restoreSurface = surface")
        assertTrue(capture >= 0 && capture < body.indexOf("UiDisplayMode.exit("))
        assertTrue(body.indexOf("if (!restored) host.restoreSurface = null") > body.indexOf("UiDisplayMode.exit("))
        assertTrue(matcher.contains("val surface = restoreTarget.take()"))
    }

    /** Override ON -> AUTO(seamless) mid-switch: the exit defers a restore, then apply() abandons and re-votes. */
    @Test
    fun abandonDropsTheDeferredRestoreSoTheSeamlessVoteStays() {
        val holds = mutableListOf<Boolean>()
        val session = DisplayMatchSession(sw) { holds += it }
        session.switchOut(23.976f) { outcomes += it }
        assertEquals(true, session.exit())
        var settled = 0
        session.afterSettled { settled++ }
        session.abandon()
        host.vote = 24f // the seamless hint apply() casts next
        host.matches = true; host.fireChange(); sched.advance(10_000)
        assertEquals(0, host.restores)
        assertEquals(24f, host.vote, 0f)
        assertEquals(0, settled)
        assertEquals(0, sched.pending())
        assertNull(host.listener)
        assertTrue(outcomes.isEmpty())
        assertEquals(listOf(true, false), holds)
        assertEquals(true, sw.restore()) // still active: the real exit gives the display back
        assertEquals(1, host.restores)
    }

    @Test
    fun abandonWithoutANewVoteStillIssuesTheOwedRestore() {
        val session = DisplayMatchSession(sw) {}
        session.switchOut(23.976f) {}
        session.exit()
        session.abandon(keepDeferredRestore = true)
        sched.advance(3_000)
        assertEquals(1, host.restores)
        assertEquals(0f, host.vote, 0f)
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
