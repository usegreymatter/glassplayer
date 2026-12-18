package com.glassplayer.tv.hub.ui

import android.view.KeyEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenFitAndScreensaverTest {
    @Test
    fun safeAreaIsAtLeastFivePercent() {
        assertEquals(48f, ScreenFitRules.safeInsetDp(16f, 960), 0.01f)
        assertEquals(56f, ScreenFitRules.safeInsetDp(56f, 960), 0.01f)
        assertEquals(27f, ScreenFitRules.safeInsetDp(0f, 540), 0.01f)
    }

    @Test
    fun smallFontsAreFlooredButLetterSpacingIsNot() {
        assertEquals(13f, ScreenFitRules.flooredSp(10f), 0f)
        assertEquals(22f, ScreenFitRules.flooredSp(22f), 0f)
        assertEquals(1.4f, ScreenFitRules.flooredSp(1.4f), 0f)
    }

    @Test
    fun rootAndQrApplyTheRules() {
        val root = listOf(File("src/main/java/com/glassplayer/tv"), File("app/src/main/java/com/glassplayer/tv"))
            .first { it.isDirectory }
        assertTrue(File(root, "MainActivity.kt").readText().contains("ScreenFit(launchKey)"))
        assertTrue(File(root, "hub/ui/HubTheme.kt").readText().contains("coerceAtLeast(ScreenFitRules.QR_MIN_DP.dp)"))
        assertTrue(ScreenFitRules.QR_MIN_DP >= 280)
    }

    private fun router(wakes: IntArray) = ScreensaverKeyRouter().apply { bind { wakes[0]++ } }

    @Test
    fun anyKeyWakesOnceAndNeverActs() {
        for (key in listOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_VOICE_ASSIST)) {
            val wakes = IntArray(1)
            val r = router(wakes)
            assertTrue(r.intercept(key, true))
            assertTrue("repeat is eaten too", r.intercept(key, true))
            assertTrue("release is eaten too", r.intercept(key, false))
            assertFalse("next press works normally", r.intercept(key, true))
            assertEquals(1, wakes[0])
        }
    }

    @Test
    fun okStaysWithTheOverlayAndVolumeStillWorks() {
        val wakes = IntArray(1)
        val r = router(wakes)
        assertFalse(r.intercept(KeyEvent.KEYCODE_DPAD_CENTER, true))
        assertEquals(0, wakes[0])
        assertFalse(r.intercept(KeyEvent.KEYCODE_VOLUME_UP, true))
        assertEquals(1, wakes[0])
    }

    @Test
    fun eachSessionSwallowsAgainAndIdleKeysPass() {
        val wakes = IntArray(1)
        val r = router(wakes)
        r.intercept(KeyEvent.KEYCODE_MENU, true)
        r.intercept(KeyEvent.KEYCODE_MENU, false)
        r.unbind()
        assertFalse(r.intercept(KeyEvent.KEYCODE_MENU, true))
        r.bind { wakes[0]++ }
        assertTrue(r.intercept(KeyEvent.KEYCODE_MENU, true))
        assertEquals(2, wakes[0])
    }
}
