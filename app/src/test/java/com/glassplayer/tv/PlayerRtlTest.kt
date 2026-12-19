package com.glassplayer.tv

import androidx.compose.ui.input.key.Key
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRtlTest {
    private fun source(name: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/$name"), File("app/src/main/java/com/glassplayer/tv/$name"))
            .first { it.isFile }.readText()

    @Test
    fun seekingKeepsThePhysicalArrowInBothDirections() {
        for (rtl in listOf(false, true)) {
            assertEquals(Key.DirectionLeft, logicalDpadKey(Key.DirectionLeft, rtl, seeking = true))
            assertEquals(Key.DirectionRight, logicalDpadKey(Key.DirectionRight, rtl, seeking = true))
        }
    }

    @Test
    fun walkingARowFollowsTheLayoutDirection() {
        assertEquals(Key.DirectionLeft, logicalDpadKey(Key.DirectionLeft, rtl = false, seeking = false))
        assertEquals(Key.DirectionRight, logicalDpadKey(Key.DirectionRight, rtl = false, seeking = false))
        assertEquals(Key.DirectionRight, logicalDpadKey(Key.DirectionLeft, rtl = true, seeking = false))
        assertEquals(Key.DirectionLeft, logicalDpadKey(Key.DirectionRight, rtl = true, seeking = false))
        assertEquals(Key.DirectionUp, logicalDpadKey(Key.DirectionUp, rtl = true, seeking = false))
    }

    @Test
    fun arrowsSeekOnlyWithoutASheetAndWithTheHudHiddenOrTheTimelineFocused() {
        fun seeks(tap: Boolean = false, sheet: Boolean = false, hud: Boolean = false, upNext: Boolean = false, timeline: Boolean = false) =
            horizontalKeysSeek(tap, sheet, hud, upNext, timeline)

        assertTrue(seeks())
        assertTrue(seeks(hud = true, timeline = true))
        assertFalse(seeks(hud = true))
        assertFalse(seeks(upNext = true))
        assertFalse(seeks(sheet = true))
        assertFalse(seeks(tap = true))
    }

    @Test
    fun timelinePositionsAndDragsRunFromTheStartEdge() {
        assertEquals(0.25f, visualFraction(0.25f, rtl = false), 0f)
        assertEquals(0.75f, visualFraction(0.25f, rtl = true), 0f)
        assertEquals(40f, timelineDx(40f, rtl = false), 0f)
        assertEquals(-40f, timelineDx(40f, rtl = true), 0f)
    }

    @Test
    fun subtitleTimingHintSwapsSidesAndSignedTextStaysLeftToRight() {
        assertEquals("◀ -0.25s   |   +0.25s ▶", subTimingKeysHint(rtl = false))
        assertEquals("\u2066◀ +0.25s   |   -0.25s ▶\u2069", subTimingKeysHint(rtl = true))
        assertEquals("\u2066+2:30\u2069", ltrSigned("+2:30"))
        assertEquals("\u2066−10s\u2069", ltrSigned("−10s"))
        assertEquals("1:02", ltrSigned("1:02"))
        assertEquals("", ltrSigned(""))
    }

    @Test
    fun overlayUsesTheDirectionHelpers() {
        val overlay = source("MinimalGlassOverlay.kt")
        assertTrue(overlay.contains(".mirrorInRtl()"))
        assertTrue(overlay.contains("visualFraction(progress, rtl)"))
        assertTrue(overlay.contains("timelineDx(totalDx, rtl)"))
        assertTrue(overlay.contains("logicalDpadKey(keyEvent.key, rtl, horizontalKeysSeek("))
    }
}
