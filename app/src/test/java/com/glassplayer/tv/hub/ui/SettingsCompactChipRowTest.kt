package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-scan guards for the compact (<600dp) Settings chip row and the removed dead category subtitles. */
class SettingsCompactChipRowTest {
    private fun read(relative: String): String =
        listOf(File("src/main/$relative"), File("app/src/main/$relative")).first { it.exists() }.readText()

    private val ui = "java/com/glassplayer/tv/hub/ui"

    @Test fun compactChipRow_hasListState_andLandingScrollsChipIntoView() {
        val screen = read("$ui/HubSettingsScreen.kt")
        assertTrue(screen.contains("rememberLazyListState()"))
        assertTrue("LazyRow must use the shared state", screen.contains("state = compactRowState"))
        assertTrue(screen.contains("focusSettingsCategory(sidebarRequesters.getValue(landingCategory), compactRowState.takeIf { isCompact }, landingCategory)"))
        assertFalse("raw requestFocus on the landing chip fails silently off-screen",
            screen.contains("runCatching { sidebarRequesters.getValue(landingCategory).requestFocus() }"))
    }

    @Test fun focusHelper_scrollsToOrdinal_andRethrowsCancellation() {
        val helper = read("$ui/SettingsSidebar.kt").substringAfter("suspend fun focusSettingsCategory")
        assertTrue(helper.contains("scrollToItem(category.ordinal)"))
        assertTrue(helper.contains("catch (e: CancellationException)"))
        assertTrue(helper.indexOf("throw e") in 0 until helper.indexOf("catch (_: Exception)"))
        assertEquals("SETUP_QR must be a sidebar entry", SettingsCategory.entries.last(), SettingsCategory.SETUP_QR)
    }

    @Test fun deadCategorySubtitles_areGone() {
        val strings = read("res/values/strings.xml")
        listOf("settings_cat_picture_sound_sub", "settings_cat_subtitles_sub", "settings_cat_help_sub").forEach {
            assertFalse("$it should be deleted", strings.contains(it))
        }
        // Rows whose settingsRowValue is always non-null carry no static subtitle.
        assertEquals(null, SettingsCategory.PICTURE_SOUND.subtitleRes)
        assertEquals(null, SettingsCategory.SUBTITLES_LANG.subtitleRes)
        assertEquals(null, SettingsCategory.HELP.subtitleRes)
    }
}
