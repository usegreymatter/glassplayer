package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HudChromeVisibilityTest {
    @Test
    fun hud_isHiddenWhileSettingsSheetIsOpen() {
        assertFalse(hudChromeVisible(hudVisible = true, isTouchLocked = false, activeSheet = ActiveSheet.SETTINGS))
    }

    @Test
    fun hud_staysVisibleForNoSheetAndOtherSheets() {
        ActiveSheet.entries.filter { it != ActiveSheet.SETTINGS }.forEach {
            assertTrue("sheet $it", hudChromeVisible(true, false, it))
        }
    }

    @Test
    fun hud_stillHiddenWhenHudOffOrTouchLocked() {
        assertFalse(hudChromeVisible(false, false, ActiveSheet.NONE))
        assertFalse(hudChromeVisible(true, true, ActiveSheet.NONE))
    }

    @Test
    fun overlay_usesTheHelperForTheHudBranch() {
        val rel = "java/com/glassplayer/tv/MinimalGlassOverlay.kt"
        val src = listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.exists() }.readText()
        assertTrue(src.contains("visible = hudChromeVisible(hudVisible, isTouchLocked, activeSheet)"))
        assertFalse(src.contains("visible = hudVisible && !isTouchLocked,"))
    }
}
