package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone pane's first focus target must be composed on any screen, and a short pane must not clip the QR. */
class SetupQrPaneFocusTest {
    private fun ui(name: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/hub/ui/$name"), File("app/src/main/java/com/glassplayer/tv/hub/ui/$name"))
            .first { it.isFile }.readText()

    @Test
    fun firstFocusTargetIsAboveTheLazyListNeverInsideIt() {
        val pane = ui("HubSettingsScreen.kt").substringAfter("private fun SetupQrPane").substringBefore("private fun ProfilesPinPane")
        assertTrue(pane.contains("PhonePaneFrame("))
        assertFalse("no lazy item may hold the first focus", pane.substringAfter("item(key").contains("firstFocus"))

        val frame = ui("SettingsPhoneHeader.kt")
        val header = frame.indexOf("PhonePaneHeader(hasLink")
        assertTrue(header in 0 until frame.indexOf("LazyColumn("))
        assertTrue(frame.contains(".safeFocusTarget(firstFocus)"))
    }

    @Test
    fun shortPanePutsTheCodeBesideItsInfo() {
        assertTrue(QrFit.shortHeight(400f))
        assertTrue(QrFit.shortHeight(420f))
        assertFalse(QrFit.shortHeight(421f))
        // 960x540dp: a 572dp pane less 16dp list padding and 12dp card padding on each side.
        assertTrue(QrFit.sideBySide(516f, shortHeight = true))
        assertFalse("a tall pane still stacks", QrFit.sideBySide(516f))
        assertFalse("the code is never squeezed", QrFit.sideBySide(479f, shortHeight = true))
    }
}
