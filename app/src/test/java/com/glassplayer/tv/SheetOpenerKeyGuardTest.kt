package com.glassplayer.tv

import android.view.KeyEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The OK press that opens a player sheet must not act on the row that sheet focuses. */
@RunWith(Parameterized::class)
class SheetOpenerKeyGuardTest(private val sheet: ActiveSheet) {

    /** Overlay model: keys open the sheet on DOWN; rows act on OK UP (Compose clickable). */
    private class Overlay(
        private val target: ActiveSheet,
        private val useGuard: Boolean = true,
        private val tellSheetsApart: Boolean = true
    ) {
        private val guard = SheetOpenerKeyGuard()
        var active = ActiveSheet.NONE
        var focus = PLAYING_ROW
        val picked = mutableListOf<Int>()
        var swallowed = 0

        fun down(key: Int, repeat: Int = 0) = send(key, true, repeat)
        fun up(key: Int) = send(key, false, 0)
        fun press(key: Int) {
            down(key)
            up(key)
        }

        fun open(next: ActiveSheet) {
            active = next
            focus = PLAYING_ROW
        }

        private fun send(key: Int, isDown: Boolean, repeat: Int) {
            val id = if (tellSheetsApart) active else null
            if (useGuard && guard.swallows(key, isDown, repeat, active != ActiveSheet.NONE, id)) {
                swallowed++
                return
            }
            val isOk = key in OK_KEYS
            when {
                active == ActiveSheet.NONE -> if (isOk && isDown && repeat == 0) open(target)
                key == KeyEvent.KEYCODE_DPAD_DOWN && isDown -> focus = (focus + 1).coerceAtMost(ROWS - 1)
                key == KeyEvent.KEYCODE_BACK && !isDown -> active = ActiveSheet.NONE
                isOk && !isDown -> {
                    picked += focus
                    active = ActiveSheet.NONE
                }
            }
        }
    }

    private fun assertOpenerThenNavigate(opener: Int, repeats: Int) {
        val o = Overlay(sheet)
        o.down(opener)
        for (r in 1..repeats) o.down(opener, r)
        o.up(opener)
        repeat(2) { o.press(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(sheet, o.active)
        assertEquals(2, o.focus)
        assertTrue(o.picked.isEmpty())
        assertEquals(repeats + 1, o.swallowed)

        o.press(opener)
        assertEquals(listOf(2), o.picked)
        assertEquals(ActiveSheet.NONE, o.active)
    }

    @Test
    fun everyOkKeyOpensAndStaysOpen() = OK_KEYS.forEach { assertOpenerThenNavigate(it, repeats = 0) }

    @Test
    fun heldOpenerRepeatStormIsSwallowed() = assertOpenerThenNavigate(KeyEvent.KEYCODE_DPAD_CENTER, repeats = 60)

    @Test
    fun playingRowClosesOnlyOnAFreshPress() {
        val o = Overlay(sheet)
        o.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(sheet, o.active)
        o.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf(PLAYING_ROW), o.picked)
        assertEquals(ActiveSheet.NONE, o.active)
    }

    @Test
    fun sheetOpenedFromAnotherSheetSwallowsItsOpener() {
        val from = if (sheet == ActiveSheet.SETTINGS) ActiveSheet.LANGUAGES else ActiveSheet.SETTINGS
        val o = Overlay(sheet)
        o.open(from)
        o.down(KeyEvent.KEYCODE_DPAD_CENTER)
        o.open(sheet) // the overlay's own handler switches sheets on this DOWN
        o.up(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(sheet, o.active)
        assertTrue(o.picked.isEmpty())
    }

    @Test
    fun sheetOpenedWithoutAKeySwallowsNothing() {
        val o = Overlay(sheet)
        o.open(sheet)
        o.press(KeyEvent.KEYCODE_DPAD_DOWN)
        o.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, o.swallowed)
        assertEquals(listOf(1), o.picked)
    }

    @Test
    fun backIsNotSwallowedWhileTheOpenerIsHeld() {
        val o = Overlay(sheet)
        o.down(KeyEvent.KEYCODE_DPAD_CENTER)
        o.press(KeyEvent.KEYCODE_BACK)
        assertEquals(0, o.swallowed)
        assertEquals(ActiveSheet.NONE, o.active)
    }

    @Test
    fun aNewDownOfTheOpenerIsAFreshPress() {
        val o = Overlay(sheet)
        o.down(KeyEvent.KEYCODE_DPAD_CENTER) // its UP never arrives
        o.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, o.swallowed)
        assertEquals(listOf(PLAYING_ROW), o.picked)
    }

    /** Documents the bug; not the gate. */
    @Test
    fun withoutGuardTheSheetClosesOnOkUp() {
        val o = Overlay(sheet, useGuard = false)
        o.press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(ActiveSheet.NONE, o.active)
        assertEquals(listOf(PLAYING_ROW), o.picked)
    }

    /** Documents why the overlay passes the sheet itself, not only "a sheet is open". */
    @Test
    fun withoutSheetIdentityASwitchLeaksTheOkUp() {
        val from = if (sheet == ActiveSheet.SETTINGS) ActiveSheet.LANGUAGES else ActiveSheet.SETTINGS
        val o = Overlay(sheet, tellSheetsApart = false)
        o.open(from)
        o.down(KeyEvent.KEYCODE_DPAD_CENTER)
        o.open(sheet)
        o.up(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(o.picked.isEmpty())
    }

    @Test
    fun overlayRunsTheGuardBeforeTheSheetsSeeTheKey() {
        val rel = "src/main/java/com/glassplayer/tv/MinimalGlassOverlay.kt"
        val overlay = listOf(File(rel), File("app/$rel")).first { it.exists() }.readText()
        val handler = overlay.substringAfter(".onPreviewKeyEvent { keyEvent ->")
        val guard = handler.indexOf("sheetOpenerGuard.swallows(")
        assertTrue(guard >= 0)
        assertTrue(guard < handler.indexOf("SourcesSheetKeyPolicy.passesToSheet("))
        assertTrue(guard < handler.indexOf("if (voiceOverlayVisible)"))
        assertTrue(handler.contains("activeSheet != ActiveSheet.NONE, activeSheet))"))
    }

    companion object {
        private const val ROWS = 5
        private const val PLAYING_ROW = 0
        private val OK_KEYS = listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun sheets(): List<Array<Any>> = ActiveSheet.entries.filter { it != ActiveSheet.NONE }.map { arrayOf<Any>(it) }
    }
}
