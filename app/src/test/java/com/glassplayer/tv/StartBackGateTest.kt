package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * GATE: Back at any point of the start window (Play -> first frame) costs at most one switch out and one
 * restore per session, never back to back, and nothing of the cancelled start navigates afterwards.
 */
@RunWith(Parameterized::class)
class StartBackGateTest(private val phase: Phase, private val action: Action) {

    enum class Phase { RESOLVING, AFTER_NAV_PLAYER, DURING_ENGINE_CREATE, SWITCH_PENDING, AFTER_FIRST_FRAME }
    enum class Action { BACK, DOUBLE_BACK, BACK_THEN_PLAY }

    companion object {
        private const val SWITCH_MS = 1_500L

        @JvmStatic
        @Parameterized.Parameters(name = "{0} x {1}")
        fun cases(): List<Array<Any>> = Phase.values().flatMap { p -> Action.values().map { arrayOf<Any>(p, it) } }
    }

    private class FakeClock : SwitchClock { var now = 0L; override fun nowMs() = now }

    private class FakeScheduler(private val clock: FakeClock) : SwitchScheduler {
        private class Timer(val at: Long, val task: () -> Unit) { var cancelled = false }
        private val timers = mutableListOf<Timer>()
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val t = Timer(clock.now + delayMs, task); timers += t
            return { t.cancelled = true }
        }
        fun advance(ms: Long) {
            val until = clock.now + ms
            while (true) {
                val next = timers.filter { !it.cancelled && it.at <= until }.minByOrNull { it.at } ?: break
                clock.now = next.at
                next.cancelled = true
                next.task()
            }
            clock.now = until
        }
    }

    private val clock = FakeClock()
    private val sched = FakeScheduler(clock)
    private val start = PlaybackStartSession(nowMs = { clock.now })
    private val log = mutableListOf<String>()
    private var displayMatches = false
    private val listeners = mutableListOf<() -> Unit>()

    /** One engine = one host + switcher + match session, as in FrameRateMatcher. */
    private inner class Engine(private val id: Int) : DisplayModeHost {
        override val displayKey = "0_FakeTV"
        override fun currentRateMatches(fps: Float) = displayMatches
        override fun requestAlwaysSwitch(fps: Float) {
            log += "switch:$id"
            // One physical display: every listener hears the change.
            sched.schedule(SWITCH_MS) {
                log += "changed:$id"
                displayMatches = true
                listeners.toList().forEach { it() }
            }
        }
        override fun restoreDefault() { log += "restore:$id"; displayMatches = false }
        override fun listenForDisplayChange(onChanged: () -> Unit): () -> Unit {
            listeners += onChanged
            return { listeners -= onChanged }
        }

        private val match = DisplayMatchSession(
            DisplayModeSwitcher(this, clock, sched, object : SwitchTimeStore {
                override fun getSwitchMs(displayKey: String): Long? = null
                override fun putSwitchMs(displayKey: String, ms: Long) = Unit
            })
        ) { log += "hold$it:$id" }
        private var released = false

        fun applyFrameRate() {
            if (!released) match.switchOut(23.976f) {}
        }

        /** detachSurface() and release() both leave through the matcher. */
        fun release() {
            released = true
            match.exit()
            match.exit()
        }
    }

    // --- Fake navigation: the session logic of HubViewModel.navigateBack and the Detail Back handler ---

    private var sessions = 0
    private var onPlayer = false
    private var onDetail = true
    private var resolving = false
    private var engine: Engine? = null
    private val resolveSteps = mutableListOf<() -> Unit>()

    private fun play() {
        val id = ++sessions
        val token = start.begin()
        resolving = true
        // Fires even after a cancel: models a resolve that was already past its last suspension point.
        resolveSteps.add {
            if (start.isLive(token)) {
                resolving = false
                onPlayer = true
                log += "player:$id"
            }
        }
    }

    private fun back() {
        if (resolving) { // HubDetailScreen's BackHandler -> cancelSmartPlay
            resolving = false
            start.cancel()
            log += "cancel"
            return
        }
        if (start.swallowRepeatedBack()) return
        if (onPlayer) {
            start.cancel()
            log += "cancel"
            engine?.release()
            engine = null
            onPlayer = false
        } else {
            onDetail = false
        }
    }

    private fun runResolve() = resolveSteps.toList().also { resolveSteps.clear() }.forEach { it() }

    private fun createEngine() {
        if (onPlayer && engine == null) engine = Engine(sessions)
    }

    private fun reach(target: Phase) {
        play()
        if (target == Phase.RESOLVING) return
        runResolve()
        if (target == Phase.AFTER_NAV_PLAYER) return
        createEngine()
        if (target == Phase.DURING_ENGINE_CREATE) return
        engine!!.applyFrameRate()
        if (target == Phase.SWITCH_PENDING) return
        sched.advance(SWITCH_MS + 200)
    }

    private fun count(event: String) = log.count { it == event }

    @Test
    fun aNewStartForgetsThePreviousExit() {
        start.begin()
        start.cancel()
        clock.now += 200
        start.begin()
        clock.now += 100
        assertFalse(start.swallowRepeatedBack())
    }

    @Test
    fun repeatedBackIsSwallowedOnlyInsideTheExitWindow() {
        assertFalse("nothing was exited yet", start.swallowRepeatedBack())
        start.begin()
        start.cancel()
        assertTrue(start.swallowRepeatedBack())
        clock.now += PlaybackStartSession.EXIT_WINDOW_MS - 1
        assertTrue(start.swallowRepeatedBack())
        clock.now += 1
        assertFalse(start.swallowRepeatedBack())
        start.cancel()
        start.begin()
        assertFalse(start.swallowRepeatedBack())
    }

    private fun source(name: String): String =
        listOf("src/main/java/com/glassplayer/tv/hub/ui/$name", "app/src/main/java/com/glassplayer/tv/hub/ui/$name")
            .map(::File).first { it.exists() }.readText()

    private fun assertBefore(body: String, first: String, then: String) {
        val a = body.indexOf(first)
        val b = body.indexOf(then)
        assertTrue("$first must precede $then", a >= 0 && b >= 0 && a < b)
    }

    /** The model above cannot see the view model: pin the calls it stands for. */
    @Test
    fun viewModelIsWiredToTheStartSession() {
        val vm = source("HubViewModel.kt")
        val playback = source("HubViewModelPlayback.kt")
        fun member(signature: String) = vm.substringAfter(signature).substringBefore("\n    }")
        fun topLevel(signature: String) = playback.substringAfter(signature).substringBefore("\n}")

        // Comments are stripped so a commented-out swallow does not count.
        val navigateBack = member("fun navigateBack()").lines().joinToString("\n") { it.substringBefore("//") }
        assertBefore(navigateBack, "if (startSession.swallowRepeatedBack()) return true", "backStack.removeAt")
        assertTrue(member("fun cancelProfileScopedJobs()").contains("startSession.cancel()"))
        assertTrue(topLevel("fun HubViewModel.cancelSmartPlayImpl()").contains("startSession.cancel()"))
        assertBefore(
            topLevel("fun HubViewModel.resolveAndLaunch("),
            "startSession.isLive(startToken)", "HubRoute.Player(session)"
        )
        assertBefore(topLevel("fun HubViewModel.playManualStream("), "startSession.begin()", "resolveAndLaunch(")
        assertBefore(
            topLevel("fun HubViewModel.playNextEpisode(").substringAfter("if (preResolvedDeferred != null"),
            "startSession.begin()", "resolveAndLaunch("
        )
        val cloud = source("HubViewModelSocialAndOps.kt")
        assertTrue(cloud.contains("startSession.begin()"))
        assertTrue(cloud.contains("startSession.isLive("))
        val dismiss = cloud.substringAfter("fun HubViewModel.dismissTorrentDetailsImpl()").substringBefore("\n}")
            .lines().joinToString("\n") { it.substringBefore("//") }
        assertTrue(dismiss.contains("startSession.cancel()"))
        assertTrue(dismiss.contains("resolveJob?.cancel()"))
    }

    @Test
    fun backDuringStart() {
        reach(phase)
        val first = engine
        back()
        when (action) {
            Action.BACK -> Unit
            Action.DOUBLE_BACK -> { sched.advance(300); back() }
            Action.BACK_THEN_PLAY -> { sched.advance(1_000); play() }
        }
        // Drain whatever was still in flight.
        runResolve()
        first?.applyFrameRate()
        createEngine()
        engine?.applyFrameRate()
        sched.advance(10_000)

        val trace = log.toString()
        val switched = phase == Phase.SWITCH_PENDING || phase == Phase.AFTER_FIRST_FRAME
        for (id in 1..sessions) {
            for (event in listOf("switch", "restore", "holdtrue", "holdfalse")) {
                assertTrue("more than one $event:$id in $trace", count("$event:$id") <= 1)
            }
        }
        assertEquals(trace, if (switched) 1 else 0, count("switch:1"))
        assertEquals(trace, if (switched) 1 else 0, count("restore:1"))
        assertEquals(trace, count("holdtrue:1"), count("holdfalse:1"))
        assertEquals(trace, 0, count("restore:2"))
        if (switched) { // never back to back: the restore only follows the completed switch
            assertTrue(trace, log.indexOf("changed:1") in 0 until log.indexOf("restore:1"))
        }
        assertEquals(trace, 0, log.drop(log.indexOf("cancel")).count { it == "player:1" })
        if (action == Action.BACK_THEN_PLAY) {
            assertEquals(trace, 1, count("player:2"))
        } else {
            assertTrue("page behind stays open: $trace", onDetail && !onPlayer)
        }
    }
}
