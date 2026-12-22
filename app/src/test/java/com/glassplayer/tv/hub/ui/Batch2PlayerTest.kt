package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player's subtitle file belongs to one playback. HubViewModel cannot be built in a unit test, so this reads its source. */
class Batch2PlayerTest {

    private fun ui(name: String) = "java/com/glassplayer/tv/hub/ui/$name"
        .let { rel -> listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText() }

    private fun body(src: String, signature: String, end: String): String {
        val start = src.indexOf(signature)
        assertTrue("$signature missing", start >= 0)
        return src.substring(start, src.indexOf(end, start))
    }

    private val write = "activePlayerSrtPath ="

    @Test fun leavingThePlayerForgetsItsSubtitle() {
        val exit = body(ui("HubViewModel.kt"), "fun cancelPlayerBackgroundJobs(", "\n    }\n")
        assertTrue(exit, "activePlayerSrtPath = null" in exit)
    }

    @Test fun oneGuardedFunctionKeepsAFetchedSubtitle() {
        val keep = body(
            ui("HubViewModelVoiceAndAi.kt"),
            "fun HubViewModel.keepPlayerSubtitle(path: String, playbackId: Long?)", "\n}\n"
        )
        assertTrue(keep, "playbackReplaced(playbackId, onScreenSession())" in keep)
        assertTrue(keep, write in keep)
    }

    @Test fun theSubtitleFetchGoesThroughTheGuard() {
        val fetch = body(ui("HubViewModelPlayback.kt"), "fun HubViewModel.autoFetchPreferredSubtitleImpl(", "\n}\n")
        assertTrue(fetch, "keepPlayerSubtitle(" in fetch)
        assertFalse(fetch, write in fetch)
    }

    @Test fun theSceneResolverGoesThroughTheGuard() {
        val resolve = body(ui("HubViewModelVoiceAndAi.kt"), "override suspend fun resolveSceneInActiveMovie(", "\n    }\n")
        assertTrue(resolve, "keepPlayerSubtitle(" in resolve)
        assertFalse(resolve, write in resolve)
    }

    @Test fun thePendingSceneJumpIsBoundToItsPlayback() {
        val jump = body(ui("HubViewModelVoiceAndAi.kt"), "fun HubViewModel.triggerPendingSceneJumpIfNeededImpl(", "\n}\n")
        assertTrue(jump, "jumpToPendingScene(" in jump)
        assertTrue(jump, "playbackReplaced(session.playbackId, onScreenSession())" in jump)
        assertEquals("only the session's own subtitle is set here", 1, jump.split(write).size - 1)
    }
}
