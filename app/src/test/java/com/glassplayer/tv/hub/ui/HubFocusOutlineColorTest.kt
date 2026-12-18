package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class HubFocusOutlineColorTest {
    @Test
    fun outline_comesFromThemePalette_forEveryMode() {
        HubThemeMode.entries.forEach { mode ->
            assertEquals(hubThemePalette(mode).focusFill, hubFocusOutlineColor(mode))
        }
    }

    @Test
    fun daylightPaper_outlineContrastsWithItsWhiteCards() {
        val outline = hubFocusOutlineColor(HubThemeMode.DAYLIGHT_PAPER)
        assertNotEquals(androidx.compose.ui.graphics.Color.White, outline)
        assertNotEquals(hubThemePalette(HubThemeMode.DAYLIGHT_PAPER).surface, outline)
    }

    @Test
    fun onDarkScrim_lightThemeFallsBackToDarkPaletteOutline() {
        assertEquals(
            hubThemePalette(HubThemeMode.PURE_OLED).focusFill,
            hubFocusOutlineColor(HubThemeMode.DAYLIGHT_PAPER, onDarkScrim = true)
        )
        assertEquals(
            hubThemePalette(HubThemeMode.WARM_CINEMA).focusFill,
            hubFocusOutlineColor(HubThemeMode.WARM_CINEMA, onDarkScrim = true)
        )
    }
}
