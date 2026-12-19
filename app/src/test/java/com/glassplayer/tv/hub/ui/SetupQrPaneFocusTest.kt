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
    fun everyPaneControlIsComposedInAPlainScrollingColumn() {
        val pane = ui("HubSettingsScreen.kt").substringAfter("private fun SetupQrPane").substringBefore("private fun ProfilesPinPane")
        assertTrue(pane.contains("PhonePaneFrame("))
        assertFalse("a lazy item below the fold is not composed, so D-pad cannot find it", pane.contains("item(key"))

        val frame = ui("SettingsPhoneHeader.kt")
        assertFalse(frame.contains("LazyColumn"))
        assertTrue(frame.contains(".verticalScroll("))
        assertTrue(frame.indexOf("PhonePaneHeader(hasLink") in 0 until frame.indexOf("content(short)"))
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
        assertFalse("the gap takes width too", QrFit.sideBySide(490f, shortHeight = true, spacingDp = 16f))
        assertTrue(QrFit.sideBySide(496f, shortHeight = true, spacingDp = 16f))
    }
}
