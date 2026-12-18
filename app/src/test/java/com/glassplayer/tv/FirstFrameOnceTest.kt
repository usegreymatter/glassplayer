package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstFrameOnceTest {
    @Test
    fun firstPlaybackRestartFires_seeksDoNot() {
        val g = FirstFrameOnce()
        assertTrue(g.onPlaybackRestart())
        assertFalse(g.onPlaybackRestart()) // seek restart
        assertFalse(g.onPlaybackRestart())
    }

    @Test
    fun rearmAllowsTheNextLoadOnce() {
        val g = FirstFrameOnce()
        g.onPlaybackRestart()
        g.rearm()
        assertTrue(g.onPlaybackRestart())
        assertFalse(g.onPlaybackRestart())
    }

    @Test
    fun mpvFirstRestart_closesTheStartupTimeline_onceWithEngineField() {
        val lines = mutableListOf<String>()
        var t = 0L
        val tl = StartupTimeline({ t }, { lines += it })
        tl.begin("intent", "clip.mp4", 0L)
        val g = FirstFrameOnce()
        repeat(3) {
            t += 100
            if (g.onPlaybackRestart()) tl.finish("rendered_first_frame", "engine" to "mpv")
        }
        assertEquals(2, lines.size)
        assertTrue(lines[1].contains("rendered_first_frame") && lines[1].contains("engine=mpv") && lines[1].contains("+100ms"))
        assertFalse(tl.isActive())
    }
}
