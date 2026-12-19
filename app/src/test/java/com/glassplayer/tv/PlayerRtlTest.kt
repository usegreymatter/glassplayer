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
        fun physical(tap: Boolean = false, sheet: Boolean = false, hud: Boolean = false, upNext: Boolean = false, press: Long) =
            horizontalKeysSeek(tap, sheet, hud, upNext, press)

        assertTrue(physical(press = 1))
        assertFalse(physical(hud = true, press = 2))
        assertFalse(physical(hud = true, press = 3))
        assertFalse(physical(upNext = true, press = 4))
        assertFalse(physical(sheet = true, press = 5))
        assertFalse(physical(tap = true, press = 6))
    }

    @Test
    fun focusedTimelineScrubFollowsTheDrawnDirection() {
        fun acted(key: Key, rtl: Boolean, press: Long) =
            logicalDpadKey(key, rtl, horizontalKeysSeek(false, false, true, false, press))

        assertEquals(Key.DirectionLeft, acted(Key.DirectionRight, rtl = true, press = 10))
        assertEquals(Key.DirectionRight, acted(Key.DirectionLeft, rtl = true, press = 11))
        assertEquals(Key.DirectionRight, acted(Key.DirectionRight, rtl = false, press = 12))
        assertEquals(Key.DirectionLeft, acted(Key.DirectionLeft, rtl = false, press = 13))
    }

    @Test
    fun aHoldThatRevealsTheHudKeepsItsPhysicalDirectionUntilReleased() {
        assertTrue(horizontalKeysSeek(false, false, false, false, 20))
        assertTrue(horizontalKeysSeek(false, false, true, false, 20))
        assertFalse(horizontalKeysSeek(false, false, true, false, 21))
    }

    /** Two physical taps from a hidden HUD must never seek in opposite directions, in either language. */
    @Test
    fun twoTapsAfterTheHudAutoHidNeverSeekBackwards() {
        for ((index, key) in listOf(Key.DirectionRight, Key.DirectionLeft).withIndex()) {
            val first = 100L + index * 10
            assertEquals(key, logicalDpadKey(key, true, horizontalKeysSeek(false, false, false, false, first)))
            // The first tap reveals the HUD. The second is row walking: not direct seeking, not a held press.
            assertFalse(horizontalKeysSeek(false, false, true, false, first + 1))
            assertFalse(pressBeganHidden(first + 1))
        }
        val overlay = source("MinimalGlassOverlay.kt")
        for (step in listOf("-1", "1")) {
            val branch = overlay.substringBefore("if (rep == 0) handleQuickSeekTap($step)").takeLast(300)
            assertTrue(branch.contains("!hudVisible || focusOnTimeline || pressBeganHidden(keyEvent.nativeKeyEvent.downTime) ->"))
        }
    }

    /** The HUD drops timeline focus when it hides, so a hold must survive on the press itself. */
    @Test
    fun aHoldFromAHiddenHudStillScrubsAfterTheHudAppears() {
        for ((index, key) in listOf(Key.DirectionRight, Key.DirectionLeft).withIndex()) {
            val press = 200L + index
            for (rtl in listOf(false, true)) {
                assertTrue(horizontalKeysSeek(false, false, false, false, press))
                val repeatSeeks = horizontalKeysSeek(false, false, true, false, press)
                assertTrue(repeatSeeks)
                assertTrue(pressBeganHidden(press))
                assertEquals(key, logicalDpadKey(key, rtl, repeatSeeks))
                // A second, separate tap walks the pill row; it never seeks backwards.
                assertFalse(horizontalKeysSeek(false, false, true, false, press + 50))
            }
        }
    }

    /** Back then Right in one frame: no effect runs in between, so hiding must clear the focus itself. */
    @Test
    fun everyPlaceThatHidesTheHudClearsTimelineFocusInTheSameStep() {
        val overlay = source("MinimalGlassOverlay.kt")
        assertEquals(1, Regex("hudVisible = false").findAll(overlay).count())
        assertTrue(overlay.contains("fun hideHud() { hudVisible = false; focusOnTimeline = false }"))
        assertTrue(overlay.contains("hudVisible -> hideHud()"))
        assertTrue(overlay.contains("delay(4500)\n            hideHud()"))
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
