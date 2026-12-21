package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Type scale: floor 12sp (captions only), body/labels >= 14sp, row titles >= 15sp. */
object HubType {
    val Caption: TextUnit = 12.sp
    val Body: TextUnit = 14.sp
    val Label: TextUnit = 14.sp
    /** Compact row title for dense side panels (player settings) that must fit one TV screen without scrolling. */
    val CompactRowTitle: TextUnit = 15.sp
    val SheetTitle: TextUnit = 22.sp
    val Headline: TextUnit = 28.sp
}

/**
 * [base] for text that comes from content (overview, titles, cast names, metadata) rather than from the app's own
 * strings: its paragraph direction must follow its own first strong character, not the layout, or an English overview
 * in the Arabic UI puts its full stop on the wrong side.
 *
 * Alignment: `TextAlign.Start` resolves against the *resolved text direction*, and with [TextDirection.Content] an
 * English line resolves LTR, so Start would be the left edge even in an RTL layout (English text stranded away from
 * the poster). So an unspecified or `Start` alignment is pinned to the layout's start edge: Right under an RTL
 * [layoutDirection], Left under LTR. Explicit Center/End/Left/Right are kept as given.
 */
internal fun contentTextStyle(base: TextStyle, layoutDirection: LayoutDirection = LayoutDirection.Ltr): TextStyle {
    val align = if (base.textAlign == TextAlign.Unspecified || base.textAlign == TextAlign.Start) {
        if (layoutDirection == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left
    } else {
        base.textAlign // explicit Center/End/Left/Right are kept
    }
    return base.copy(textDirection = TextDirection.Content, textAlign = align)
}

/**
 * [contentTextStyle] over the ambient style and layout direction, for `Text(style = contentStyle(), fontSize = ...)`
 * call sites. Do not also pass `textAlign = TextAlign.Start` to the `Text`: a non-default parameter overrides this.
 */
@Composable
internal fun contentStyle(): TextStyle = contentTextStyle(LocalTextStyle.current, LocalLayoutDirection.current)

/** TV safe area (48dp sides, 27dp top/bottom); primary content stays inside it. */
object HubSafeArea {
    val Horizontal: Dp = 48.dp
    val Vertical: Dp = 27.dp
}

/**
 * Focus for tiles and posters: palette-colored outline + scale (wide tiles use [WideScale] so the outline is not clipped).
 * Chips, rows and buttons use fill focus instead ([HubFillFocus]). The outline color comes from the theme palette
 * (see [hubFocusOutlineColor]), never a hard-coded white.
 */
object HubFocus {
    const val Scale = 1.06f
    const val WideScale = 1.02f
    val OutlineWidth: Dp = 2.dp
}

/** Corner radii: pill for controls, [Card] for tiles and rows, [Sheet] for modals and panes. */
object HubShape {
    val Pill = RoundedCornerShape(999.dp)
    val Card = RoundedCornerShape(14.dp)
    val Sheet = RoundedCornerShape(22.dp)
    val Chip = Pill
    /** Side sheet docked to the end edge: only the start corners are rounded. */
    val SheetEdge = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp)
}

object HubStroke {
    /** Resting subtle outline only; never looks like focus. */
    val Hairline: Dp = 1.dp
    /** No outline, for width expressions that switch the border off. */
    val None: Dp = 0.dp
}

/** 4/8/12/16/24/32/48 spacing scale. */
object HubSpace {
    /** No padding, for headers that sit inside a host that already pads. */
    val None: Dp = 0.dp
    val S4: Dp = 4.dp
    val S8: Dp = 8.dp
    val S12: Dp = 12.dp
    val S16: Dp = 16.dp
    val S24: Dp = 24.dp
    val S32: Dp = 32.dp
    val S48: Dp = 48.dp
}

/** Card and row dimensions. */
object HubCard {
    val PosterW: Dp = 112.dp
    val PosterH: Dp = 168.dp
    val WideW: Dp = 190.dp
    val WideH: Dp = 107.dp
    val PersonSize: Dp = 80.dp
    val RowH: Dp = 56.dp
    val PosterGap: Dp = HubSpace.S12
}

/**
 * Fill focus for chips, rows and buttons: the focused control fills with [fill] and its text/icons flip to [content].
 * No outline and no scale (those are for tiles and posters, see [HubFocus]).
 */
data class HubFillFocus(val fill: Color, val content: Color)

/**
 * Fill-focus colors for [mode]. [onDarkScrim] is for chrome that always sits on a dark video scrim (player HUD/panel):
 * a light theme's dark focus fill would vanish there, so it falls back to the dark palette.
 */
fun hubFillFocus(mode: HubThemeMode, onDarkScrim: Boolean = false): HubFillFocus {
    val light = hubThemePalette(mode).isLight
    val palette = hubThemePalette(if (onDarkScrim && light) HubThemeMode.PURE_OLED else mode)
    return HubFillFocus(fill = palette.focusFill, content = palette.focusText)
}

/** Focus outline color for [mode] (same [onDarkScrim] rule as [hubFillFocus]). */
fun hubFocusOutlineColor(mode: HubThemeMode, onDarkScrim: Boolean = false): Color =
    hubFillFocus(mode, onDarkScrim).fill
