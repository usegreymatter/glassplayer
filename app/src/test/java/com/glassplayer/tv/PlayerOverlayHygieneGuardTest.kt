package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guards for the D1c architecture cleanup (composition purity, one string per wording, no dead names). */
class PlayerOverlayHygieneGuardTest {
    private fun read(relative: String): String {
        val file = listOf(File("src/main/$relative"), File("app/src/main/$relative")).firstOrNull { it.exists() }
            ?: error("Could not locate $relative from ${File(".").absolutePath}")
        return file.readText()
    }

    private val strings get() = read("res/values/strings.xml")

    @Test fun sidePanelFrame_doesNotMutateStateDuringComposition() {
        val src = read("java/com/glassplayer/tv/PlayerSheetFrame.kt")
        assertFalse(src.contains("BooleanArray"))
        assertTrue(src.contains("LaunchedEffect"))
    }

    @Test fun rememberHelpers_reallyRemember() {
        assertTrue(read("java/com/glassplayer/tv/PlayerHudStrings.kt").contains("remember(configuration)"))
        assertTrue(read("java/com/glassplayer/tv/PlayerSettingValueLabels.kt").contains("remember(configuration)"))
    }

    @Test fun settingsPanel_resolvesValueLabelsOncePerPanel() {
        val src = read("java/com/glassplayer/tv/PlayerSettingsPanel.kt")
        assertEquals(1, Regex("rememberPlayerSettingValueLabels\\(\\)").findAll(src).count())
    }

    @Test fun duplicateWordings_areCollapsedToOneResource() {
        listOf(
            "sheet_value_on", "sheet_value_off", "hud_pill_subtitles_off", "hud_pill_settings", "sheet_title",
            "home_top_settings", "sheet_version_toast_none"
        ).forEach { assertFalse("$it is a duplicate", strings.contains("name=\"$it\"")) }
        fun count(value: String) = Regex(">$value</string>").findAll(strings).count()
        assertEquals(1, count("On"))
        assertEquals(1, count("Off"))
        assertEquals(1, count("Settings"))
    }

    @Test fun staleHeaderRowConstant_isGone() {
        assertFalse(read("java/com/glassplayer/tv/SettingsFocusPolicy.kt").contains("HEADER_INDEX"))
    }

    @Test fun sheetHost_hasNoDeadParameters() {
        val src = read("java/com/glassplayer/tv/PlayerSheets.kt")
        listOf("onSetSleepTimer", "onCycleSetting", "onSubDelayChanged").forEach { assertFalse(it, src.contains(it)) }
    }
}
