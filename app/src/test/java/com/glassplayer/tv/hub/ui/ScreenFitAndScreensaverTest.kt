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
        assertEquals(13f, ScreenFitRules.flooredDp(10f, 10f), 0f)
        assertEquals(22f, ScreenFitRules.flooredDp(22f, 22f), 0f)
        assertEquals(1.4f, ScreenFitRules.flooredDp(1.4f, 1.4f), 0f)
    }

    @Test
    fun floorDoesNotInflateTextTheFontScaleAlreadyEnlarged() {
        assertEquals("10sp at 2x is already 20dp", 20f, ScreenFitRules.flooredDp(10f, 20f), 0f)
        assertEquals("14sp at 0.85x falls under the floor", 13f, ScreenFitRules.flooredDp(14f, 11.9f), 0f)
    }

    @Test
    fun lineHeightKeepsItsRatioWhenTheGlyphIsFloored() {
        val line = scaledLineHeight(11, 15)
        assertTrue(line.isEm)
        assertEquals(15f / 11f, line.value, 0.001f)
    }

    @Test
    fun smallTextNeverPinsItsLineHeightInSp() {
        val ui = listOf(File("src/main/java/com/glassplayer/tv/hub/ui"), File("app/src/main/java/com/glassplayer/tv/hub/ui"))
            .first { it.isDirectory }
        val pinned = Regex("""fontSize = (?:9|1[0-2])\.sp,\s*lineHeight = \d+\.sp""")
        val offenders = ui.walkTopDown().filter { it.extension == "kt" && pinned.containsMatchIn(it.readText()) }
        assertEquals(emptyList<String>(), offenders.map { it.name }.toList())
    }

    @Test
    fun qrStacksWhenNarrowAndNeverOverflows() {
        assertTrue(QrFit.sideBySide(600f))
        assertFalse(QrFit.sideBySide(599f))
        assertEquals("fits: keeps its size", 560, QrFit.squareSide(560, 1000, Int.MAX_VALUE))
        assertEquals("narrow container", 400, QrFit.squareSide(560, 400, Int.MAX_VALUE))
        assertEquals("short container stays square", 300, QrFit.squareSide(560, 400, 300))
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
    fun okOpensFromTheRouterAndNeverReachesWhatIsUnderneath() {
        val wakes = IntArray(1)
        var opens = 0
        val r = ScreensaverKeyRouter().apply { bind(onConfirm = { opens++ }) { wakes[0]++ } }
        assertTrue(r.intercept(KeyEvent.KEYCODE_DPAD_CENTER, true, freshPress = true))
        r.unbind() // the overlay leaves while OK is still held
        assertTrue("repeat", r.intercept(KeyEvent.KEYCODE_DPAD_CENTER, true))
        assertTrue("release", r.intercept(KeyEvent.KEYCODE_DPAD_CENTER, false))
        assertEquals(1, opens)
        assertEquals(0, wakes[0])
    }

    @Test
    fun systemKeysWakeButAreNeverConsumed() {
        for (key in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_POWER)) {
            val wakes = IntArray(1)
            val r = router(wakes)
            assertFalse(r.intercept(key, true, freshPress = true))
            assertFalse(r.intercept(key, false))
            assertEquals(1, wakes[0])
            assertTrue("the overlay leaves it alone too", isScreensaverSystemKey(key))
        }
    }

    @Test
    fun aLostReleaseNeverEatsALaterPress() {
        val wakes = IntArray(1)
        for (forget in listOf<(ScreensaverKeyRouter) -> Unit>({ it.reset() }, { it.bind { }; it.unbind() })) {
            val r = router(wakes)
            r.intercept(KeyEvent.KEYCODE_MENU, true)
            forget(r)
            assertFalse(r.intercept(KeyEvent.KEYCODE_MENU, false))
        }
        val r = router(wakes)
        r.intercept(KeyEvent.KEYCODE_MENU, true)
        assertFalse("a new first press is not the old one", r.intercept(KeyEvent.KEYCODE_MENU, true, freshPress = true))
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
