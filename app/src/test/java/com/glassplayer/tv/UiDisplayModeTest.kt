package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UiDisplayModeTest {

    private fun mode(id: Int, hz: Float, w: Int = 3840, h: Int = 2160) = ModeInfo(id, w, h, hz)

    private val film = mode(345, 23.976f)
    private val boxModes = listOf(
        film, mode(346, 24f), mode(347, 29.97f), mode(348, 30f), mode(349, 50f), mode(350, 59.94f),
        mode(351, 60f), mode(352, 60f, 1920, 1080)
    )

    @Test
    fun chooser_table() {
        val choose = { current: ModeInfo, modes: List<ModeInfo>, default: Float ->
            UiDisplayModeChooser.choose(current, modes, default)
        }
        assertEquals(351, choose(film, boxModes, 23.976f))
        assertNull(choose(film, boxModes, 60f))
        assertNull(choose(film, boxModes, 50f))
        assertNull(choose(film, boxModes.filter { it.refreshRate < 50f }, 23.976f))
        assertNull(choose(film, listOf(film, mode(400, 120f, 1920, 1080)), 23.976f))
        assertEquals(351, choose(film, boxModes + mode(400, 120f, 1920, 1080), 23.976f))
        assertEquals(7, choose(film, listOf(mode(9, 60f), mode(7, 60f)), 24f))
    }

    private class FakeWindow(override var currentMode: ModeInfo?, override val supportedModes: List<ModeInfo>) : UiModeWindow {
        override var playerOnly = false
        var modeId = 0
        var rate = 0f
        override fun setPreferred(displayModeId: Int, refreshRate: Float) {
            modeId = displayModeId
            rate = refreshRate
        }
    }

    /** A matcher as the controller sees it: a real switcher over a fake surface. */
    private class FakePlayer(private val ui: UiDisplayModeController) : DisplayMatchHolder, DisplayModeHost {
        var surfaceVote = 0f
        var suspended = 0
        var resumed = 0
        override val displayKey = "0_fake"
        override fun currentRateMatches(fps: Float) = false
        override fun requestAlwaysSwitch(fps: Float) { surfaceVote = fps }
        override fun restoreDefault() { surfaceVote = 0f }
        override fun listenForDisplayChange(onChanged: () -> Unit): () -> Unit = {}

        /** The pending switch's timeout; [settle] fires it (this fake has no display-change events). */
        private var timeout: (() -> Unit)? = null
        fun settle() { timeout?.invoke() }

        val switcher = DisplayModeSwitcher(
            this, SwitchClock { 0L },
            object : SwitchScheduler {
                override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
                    timeout = task
                    return { timeout = null }
                }
            },
            object : SwitchTimeStore {
                override fun getSwitchMs(displayKey: String): Long? = null
                override fun putSwitchMs(displayKey: String, ms: Long) = Unit
            }
        )

        fun play() {
            ui.contentStarted(this)
            switcher.switchTo(23.976f) {}
        }

        fun exit() = ui.exit(this, switcher::restore, { surfaceVote = 0f }, switcher::afterSettled)

        override fun onHostStopped() {
            suspended++
            clearSurfaceVote(switcher::restore) { surfaceVote = 0f }
        }

        override fun onHostStarted() { resumed++ }
    }

    private fun setUp(default: ModeInfo): Triple<UiDisplayModeController, FakeWindow, FakePlayer> {
        val ui = UiDisplayModeController()
        val window = FakeWindow(default, boxModes)
        ui.attach(window)
        ui.onStart(window)
        return Triple(ui, window, FakePlayer(ui))
    }

    private fun assertCleared(window: FakeWindow, player: FakePlayer) {
        assertEquals(0, window.modeId)
        assertEquals(0f, window.rate, 0f)
        assertEquals(0f, player.surfaceVote, 0f)
    }

    @Test
    fun preChangeRestoreAlone_leavesWindowAttributesUntouched() {
        val (ui, window, player) = setUp(mode(351, 60f))
        player.play()
        player.settle()
        window.setPreferred(345, 23.976f) // stale preference

        player.switcher.restore()
        assertEquals(345, window.modeId)

        player.exit()
        assertCleared(window, player)
        ui.applyUi()
        assertCleared(window, player)
    }

    /** Back, finish, release, surface loss and handoff teardown all reach exit(); it is idempotent. */
    @Test
    fun exit_onASixtyHzBox_clearsEverything() {
        val (_, window, player) = setUp(mode(351, 60f))
        player.play()
        player.settle()
        window.currentMode = film

        player.exit()
        assertCleared(window, player)
        player.exit()
        assertCleared(window, player)
    }

    @Test
    fun exit_onAFilmRateBox_asksForTheUiModeOnMenusOnly() {
        val (_, window, player) = setUp(film)
        assertEquals(351, window.modeId)

        player.play()
        assertEquals(0, window.modeId)
        assertEquals(23.976f, player.surfaceVote, 0f)
        player.settle()

        player.exit()
        assertEquals(351, window.modeId)
        assertEquals(0f, window.rate, 0f)
        assertEquals(0f, player.surfaceVote, 0f)
    }

    @Test
    fun exit_whileSwitching_holdsBothVotesUntilTheSwitchSettles() {
        val (_, window, player) = setUp(film)
        player.play()

        player.exit()
        assertEquals(0, window.modeId)
        assertEquals(23.976f, player.surfaceVote, 0f)

        player.settle()
        assertEquals(351, window.modeId)
        assertEquals(0f, player.surfaceVote, 0f)
    }

    @Test
    fun activityStartAndAttach_whileAnExitIsSettling_leaveTheWindowAlone() {
        val (ui, window, player) = setUp(film)
        player.play()
        player.exit()

        ui.onStart(window)
        assertEquals(0, window.modeId)
        ui.attach(window)
        assertEquals(0, window.modeId)

        player.settle()
        assertEquals(351, window.modeId)
    }

    @Test
    fun replayThatSupersedesADeferredRestore_doesNotBlockTheUiModeForever() {
        val (_, window, player) = setUp(film)
        player.play()
        player.exit()
        player.play() // drops the owed restore and its settle callback
        player.settle()

        player.exit()
        assertEquals(351, window.modeId)
    }

    @Test
    fun handoff_newPlayerClearsTheUiPreferenceAgain() {
        val (ui, window, old) = setUp(film)
        old.play()
        old.exit()
        val next = FakePlayer(ui)
        next.play()
        ui.applyUi() // an activity resume during playback must not fight the match
        assertEquals(0, window.modeId)
        old.exit() // late second release of the old engine
        assertEquals(0, window.modeId)
    }

    @Test
    fun activityStopAndDestroy_whileSwitched_clearEverything() {
        val (ui, window, player) = setUp(film)
        player.play()
        player.settle()

        ui.onStop(window)
        assertCleared(window, player)
        assertEquals(1, player.suspended)
        player.exit() // surfaceDestroyed after onStop: still nothing may be requested
        assertCleared(window, player)

        ui.onStart(window)
        assertEquals(351, window.modeId)
        ui.onDestroy(window)
        assertCleared(window, player)
    }

    @Test
    fun activityHandOver_olderStopDoesNotSuspendPlayers() {
        val (ui, older, player) = setUp(mode(351, 60f))
        val newer = FakeWindow(mode(351, 60f), boxModes)
        ui.attach(newer)
        ui.onStart(newer)
        player.play()

        ui.onStop(older)
        assertEquals(0, player.suspended)

        ui.onStop(newer)
        ui.onStart(newer)
        assertEquals(1, player.resumed)
    }

    @Test
    fun externalPlayerWindow_neverAsksForAUiMode() {
        val ui = UiDisplayModeController()
        val window = FakeWindow(film, boxModes).apply { playerOnly = true }
        ui.attach(window)
        ui.onStart(window)
        assertEquals(0, window.modeId)
    }

    private fun source(name: String): String =
        listOf("src/main/java/com/glassplayer/tv/$name", "app/src/main/java/com/glassplayer/tv/$name")
            .map(::File).first { it.exists() }.readText()

    private fun body(text: String, signature: String): String =
        text.substringAfter(signature).substringBefore("\n    }")

    @Test
    fun everyTeardownPath_isWiredToTheChokePoint() {
        for (engine in listOf("Media3Engine.kt", "MpvEngine.kt")) {
            val text = source(engine)
            for (teardown in listOf("override fun detachSurface()", "override fun release()")) {
                assertTrue("$engine $teardown", body(text, teardown).contains("frameRateMatcher.restoreAndReset("))
            }
            assertTrue("$engine end/error", text.contains("frameRateMatcher.followPlaybackStop("))
        }
        val matcher = source("FrameRateMatcher.kt")
        assertTrue(body(matcher, "fun restoreAndReset(").contains("UiDisplayMode.exit("))
        assertTrue(body(matcher, "fun setPlaybackStopped(").contains("UiDisplayMode.exit("))
        val main = source("MainActivity.kt")
        assertTrue(body(main, "override fun onStart()").contains("UiDisplayMode.onStart("))
        assertTrue(body(main, "override fun onStop()").contains("UiDisplayMode.onStop("))
        assertTrue(body(main, "override fun onDestroy()").contains("UiDisplayMode.onDestroy("))
    }
}
