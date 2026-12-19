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
    fun directSeekingKeepsThePhysicalArrowInBothDirections() {
        for (rtl in listOf(false, true)) {
            assertEquals(Key.DirectionLeft, logicalDpadKey(Key.DirectionLeft, rtl, keepPhysical = true))
            assertEquals(Key.DirectionRight, logicalDpadKey(Key.DirectionRight, rtl, keepPhysical = true))
        }
    }

    @Test
    fun walkingARowFollowsTheLayoutDirection() {
        assertEquals(Key.DirectionLeft, logicalDpadKey(Key.DirectionLeft, rtl = false, keepPhysical = false))
        assertEquals(Key.DirectionRight, logicalDpadKey(Key.DirectionRight, rtl = false, keepPhysical = false))
        assertEquals(Key.DirectionRight, logicalDpadKey(Key.DirectionLeft, rtl = true, keepPhysical = false))
        assertEquals(Key.DirectionLeft, logicalDpadKey(Key.DirectionRight, rtl = true, keepPhysical = false))
        assertEquals(Key.DirectionUp, logicalDpadKey(Key.DirectionUp, rtl = true, keepPhysical = false))
    }

    @Test
    fun arrowsStayPhysicalOnlyForDirectSeekingWithTheHudHidden() {
        fun physical(tap: Boolean = false, sheet: Boolean = false, hud: Boolean = false, upNext: Boolean = false, timeline: Boolean = false, press: Long) =
            horizontalKeysSeek(tap, sheet, hud, upNext, timeline, press)

        assertTrue(physical(press = 1))
        assertFalse(physical(hud = true, timeline = true, press = 2))
        assertFalse(physical(hud = true, press = 3))
        assertFalse(physical(upNext = true, press = 4))
        assertFalse(physical(sheet = true, press = 5))
        assertFalse(physical(tap = true, press = 6))
    }

    @Test
    fun focusedTimelineScrubFollowsTheDrawnDirection() {
        fun acted(key: Key, rtl: Boolean, press: Long) =
            logicalDpadKey(key, rtl, horizontalKeysSeek(false, false, true, false, true, press))

        assertEquals(Key.DirectionLeft, acted(Key.DirectionRight, rtl = true, press = 10))
        assertEquals(Key.DirectionRight, acted(Key.DirectionLeft, rtl = true, press = 11))
        assertEquals(Key.DirectionRight, acted(Key.DirectionRight, rtl = false, press = 12))
        assertEquals(Key.DirectionLeft, acted(Key.DirectionLeft, rtl = false, press = 13))
    }

    @Test
    fun aHoldThatRevealsTheHudKeepsItsPhysicalDirectionUntilReleased() {
        assertTrue(horizontalKeysSeek(false, false, false, false, true, 20))
        assertTrue(horizontalKeysSeek(false, false, true, false, true, 20))
        assertFalse(horizontalKeysSeek(false, false, true, false, true, 21))
    }

    /** Two physical taps from a hidden HUD must never seek in opposite directions, in either language. */
    @Test
    fun twoTapsAfterTheHudAutoHidNeverSeekBackwards() {
        for ((index, key) in listOf(Key.DirectionRight, Key.DirectionLeft).withIndex()) {
            // The user had the timeline focused, then the HUD auto-hid.
            val focus = timelineFocusAfter(hudVisible = false, focusOnTimeline = true)
            val first = 100L + index * 10
            assertEquals(key, logicalDpadKey(key, true, horizontalKeysSeek(false, false, false, false, focus, first)))
            // The first tap reveals the HUD. The second is row walking, not a swapped scrub.
            val secondSeeks = timelineFocusAfter(hudVisible = true, focusOnTimeline = focus)
            assertFalse(secondSeeks)
            assertFalse(horizontalKeysSeek(false, false, true, false, secondSeeks, first + 1))
        }
        assertTrue(timelineFocusAfter(hudVisible = true, focusOnTimeline = true))
        assertTrue(source("MinimalGlassOverlay.kt")
            .contains("LaunchedEffect(hudVisible) { focusOnTimeline = timelineFocusAfter(hudVisible, focusOnTimeline) }"))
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
