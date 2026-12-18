package com.glassplayer.tv.hub.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Type scale: floor 12sp (captions only), body/labels >= 14sp, row titles >= 15sp. */
object HubType {
    val Caption: TextUnit = 12.sp
    val Body: TextUnit = 14.sp
    val Label: TextUnit = 14.sp
    val RowTitle: TextUnit = 16.sp
    /** Compact row title for dense side panels (player settings) that must fit one TV screen without scrolling. */
    val CompactRowTitle: TextUnit = 15.sp
    val SheetTitle: TextUnit = 22.sp
    val Headline: TextUnit = 28.sp
}

/** TV safe area (48dp sides, 27dp top/bottom); primary content stays inside it. */
object HubSafeArea {
    val Horizontal: Dp = 48.dp
    val Vertical: Dp = 27.dp
}

/**
 * Single focus treatment: palette-colored outline + scale (wide rows use [WideScale] so the outline is not clipped).
 * The outline color comes from the theme palette (see [hubFocusOutlineColor]), never a hard-coded white.
 */
object HubFocus {
    const val Scale = 1.06f
    const val WideScale = 1.02f
    const val DurationMs = 150
    val OutlineWidth: Dp = 2.dp
}

/**
 * Focus outline color for [mode]. [onDarkScrim] is for chrome that always sits on a dark video scrim (player HUD/panel):
 * a light theme's dark outline would vanish there, so it falls back to the dark palette's focus color.
 */
fun hubFocusOutlineColor(mode: HubThemeMode, onDarkScrim: Boolean = false): Color {
    val palette = hubThemePalette(mode)
    return if (onDarkScrim && palette.isLight) hubThemePalette(HubThemeMode.PURE_OLED).focusFill else palette.focusFill
}
