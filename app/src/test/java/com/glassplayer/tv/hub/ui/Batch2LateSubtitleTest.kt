package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A subtitle that arrives late never reaches the next title. Reads source: HubViewModel cannot be built in a unit test. */
class Batch2LateSubtitleTest {

    private fun ui(name: String) = "java/com/glassplayer/tv/hub/ui/$name"
        .let { rel -> listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText() }

    private fun body(src: String, signature: String): String {
        val start = src.indexOf(signature)
        assertTrue("$signature missing", start >= 0)
        return src.substring(start, src.indexOf("\n}\n", start))
    }

    private val playback = ui("HubViewModelPlayback.kt")
    private val write = "activePlayerSrtPath ="

    @Test fun theGuardSaysWhetherItKeptThePath() {
        val keep = body(
            ui("HubViewModelVoiceAndAi.kt"),
            "fun HubViewModel.keepPlayerSubtitle(path: String, playbackId: Long?): Boolean"
        )
        assertTrue(keep, write in keep)
    }

    @Test fun everyLateWriterGoesThroughTheGuard() {
        for (name in listOf(
            "ensureActiveSrtFile", "translateSubtitlesForActiveSessionImpl",
            "autoRescueMissingSubtitlesImpl", "downloadOnlineSubtitleImpl"
        )) {
            val writer = body(playback, "fun HubViewModel.$name(")
            assertTrue(name, "keepPlayerSubtitle(" in writer)
            assertFalse(name, write in writer)
        }
    }

    @Test fun aLateSubtitleIsNotLoadedIntoTheNextTitle() {
        for (name in listOf(
            "translateSubtitlesForActiveSessionImpl", "autoRescueMissingSubtitlesImpl", "downloadOnlineSubtitleImpl"
        )) {
            val writer = body(playback, "fun HubViewModel.$name(")
            val guard = writer.indexOf("if (!keepPlayerSubtitle(")
            assertTrue("$name: no guard", guard >= 0)
            assertTrue("$name: loads before the guard", writer.indexOf("onLoaded(") > guard)
        }
    }

    @Test fun anAbandonedLaunchLeavesTheSubtitleAlone() {
        val launch = body(playback, "fun HubViewModel.resolveAndLaunch(")
        val live = launch.indexOf("if (!startSession.isLive(startToken)) { // the viewer backed out")
        val set = launch.indexOf(write)
        assertTrue("live=$live set=$set", live in 0 until set)
        assertTrue(set < launch.indexOf("navigateTo(HubRoute.Player(session))"))
    }
}
