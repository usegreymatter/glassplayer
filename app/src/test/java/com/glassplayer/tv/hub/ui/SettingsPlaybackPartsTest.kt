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
    fun everydayRowsLeadThePane_andLookIsCollapsedAtTheBottom() {
        val src = paneSource()
        fun at(key: String) = src.indexOf("partItem(part, \"$key\")").also { assertTrue("$key missing", it >= 0) }
        val everyday = listOf("everyday_picture", "everyday_sound", "everyday_voices", "everyday_night", "everyday_engine")
        assertEquals(everyday, everyday.sortedBy { at(it) })
        listOf("subtitle_lang", "cinema_display", "hdr_profile", "app_updates").forEach {
            assertTrue("everyday rows must precede $it", at("everyday_engine") < at(it))
        }
        assertTrue(at("legal_footer") < at("look_toggle"))
        assertTrue(at("look_toggle") < at("theme_mode") && at("theme_mode") < at("home_layout"))
        assertTrue(src.contains("var showLook by remember { mutableStateOf(false) }"))
        assertTrue(src.contains("if (showLook) {"))
        // Look must not live inside the "more options" block any more.
        assertTrue(at("theme_mode") > at("legal_footer"))
        assertTrue(src.lines().size <= 902)
    }

    @Test
    fun everydayRowHelpers_mapExistingPrefsToResourceValues() {
        assertEquals(com.glassplayer.tv.R.string.settings_value_automatic, passthroughValueRes(com.glassplayer.tv.hub.data.PassthroughMode.AUTO))
        assertEquals(com.glassplayer.tv.R.string.settings_value_on, passthroughValueRes(com.glassplayer.tv.hub.data.PassthroughMode.ON))
        assertEquals(com.glassplayer.tv.R.string.settings_value_off, passthroughValueRes(com.glassplayer.tv.hub.data.PassthroughMode.OFF))
        assertEquals(com.glassplayer.tv.R.string.settings_value_automatic, engineValueRes(com.glassplayer.tv.ENGINE_MEDIA3))
        assertEquals(com.glassplayer.tv.R.string.settings_value_compat, engineValueRes(com.glassplayer.tv.ENGINE_MPV))
        assertEquals(com.glassplayer.tv.ENGINE_MPV, nextEngine(com.glassplayer.tv.ENGINE_MEDIA3))
        assertEquals(com.glassplayer.tv.ENGINE_MEDIA3, nextEngine(com.glassplayer.tv.ENGINE_MPV))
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
