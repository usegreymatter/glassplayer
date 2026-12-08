package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.ui.HubHomeLayout
import com.glassplayer.tv.hub.ui.HubThemeMode
import com.glassplayer.tv.hub.ui.hubThemePalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MinimalistThemeAndLayoutTest {

    @Test
    fun themeMode_supportsFourMinimalistThemesAndLegacyAliases() {
        assertEquals(4, HubThemeMode.entries.size)
        assertEquals(HubThemeMode.PURE_OLED, HubThemeMode.fromKey("oled"))
        assertEquals(HubThemeMode.PURE_OLED, HubThemeMode.fromKey("obsidian"))
        assertEquals(HubThemeMode.PURE_OLED, HubThemeMode.fromKey(null))
        assertEquals(HubThemeMode.MINIMAL_GLASS, HubThemeMode.fromKey("glass"))
        assertEquals(HubThemeMode.MINIMAL_GLASS, HubThemeMode.fromKey("midnight"))
        assertEquals(HubThemeMode.WARM_CINEMA, HubThemeMode.fromKey("warm"))
        assertEquals(HubThemeMode.DAYLIGHT_PAPER, HubThemeMode.fromKey("daylight"))
    }

    @Test
    fun themePalettes_haveDistinctCanvasesAndHighContrastFocusInversion() {
        val canvases = HubThemeMode.entries.map { hubThemePalette(it).canvas }.toSet()
        assertEquals(4, canvases.size)

        HubThemeMode.entries.forEach { mode ->
            val p = hubThemePalette(mode)
            assertNotEquals("Focus fill and focus text must contrast for $mode", p.focusFill, p.focusText)
            assertNotEquals("Canvas and primary text must contrast for $mode", p.canvas, p.textPrimary)
        }

        assertTrue(hubThemePalette(HubThemeMode.DAYLIGHT_PAPER).isLight)
        assertFalse(hubThemePalette(HubThemeMode.PURE_OLED).isLight)
        assertFalse(hubThemePalette(HubThemeMode.MINIMAL_GLASS).isLight)
        assertFalse(hubThemePalette(HubThemeMode.WARM_CINEMA).isLight)
    }

    @Test
    fun homeLayout_defaultsToLeftRailAndSupportsTopBar() {
        assertEquals(HubHomeLayout.LEFT_RAIL, HubHomeLayout.fromKey(null))
        assertEquals(HubHomeLayout.LEFT_RAIL, HubHomeLayout.fromKey("left_rail"))
        assertEquals(HubHomeLayout.TOP_BAR, HubHomeLayout.fromKey("top_bar"))
        assertEquals(HubHomeLayout.TOP_BAR, HubHomeLayout.fromKey("classic"))
    }
}
