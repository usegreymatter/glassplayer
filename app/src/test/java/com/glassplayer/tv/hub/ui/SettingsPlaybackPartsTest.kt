package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPlaybackPartsTest {
    private fun paneSource(): String {
        val rel = "java/com/glassplayer/tv/hub/ui/HubSettingsPlaybackPane.kt"
        val f = listOf(File("src/main/$rel"), File("app/src/main/$rel")).firstOrNull { it.exists() }
            ?: error("pane source not found from ${File(".").absolutePath}")
        return f.readText()
    }

    @Test
    fun everyPaneRowKeyIsAssignedToAPart_noControlIsLost() {
        val used = Regex("""partItem\(part, "([a-z_]+)"\)""").findAll(paneSource()).map { it.groupValues[1] }.toSet()
        assertTrue("pane should declare rows", used.size >= 15)
        assertEquals("keys used but unmapped", emptySet<String>(), used - PlaybackParts.rows.keys)
        assertEquals("keys mapped but not rendered", emptySet<String>(), PlaybackParts.rows.keys - used)
        PlaybackParts.rows.forEach { (k, parts) -> assertTrue("$k has no part", parts.isNotEmpty()) }
    }

    @Test
    fun noRawItemCallsBypassTheSplit() {
        assertTrue(!Regex("""\bitem\(key = """).containsMatchIn(paneSource()))
    }

    @Test
    fun gatedRowsStayReachableFromABuiltInToggle() {
        // Rows hidden behind "more options" must live in a part that also offers the toggle.
        val toggleParts = PlaybackParts.rows.getValue("more_playback_options_toggle")
        listOf("ambient_screensaver", "auto_day_night", "hdr_profile", "cinema_clarity", "hide_cam_streams", "play_button_behavior", "watch_region")
            .forEach { k -> assertTrue("$k unreachable", PlaybackParts.rows.getValue(k).all { it in toggleParts }) }
    }

    @Test
    fun partsShowOnlyTheirRows() {
        assertTrue(PlaybackParts.shows(PlaybackPart.PICTURE_SOUND, "cinema_display"))
        assertTrue(!PlaybackParts.shows(PlaybackPart.SUBTITLES_LANGUAGE, "cinema_display"))
        assertTrue(PlaybackParts.shows(PlaybackPart.HELP, "app_updates"))
        assertTrue(PlaybackPart.entries.all { PlaybackParts.shows(it, "playback_header") })
        assertTrue(!PlaybackParts.shows(PlaybackPart.HELP, "unknown"))
    }
}
