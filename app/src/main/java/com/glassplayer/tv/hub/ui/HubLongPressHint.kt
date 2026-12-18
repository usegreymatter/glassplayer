package com.glassplayer.tv.hub.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight

/** Single copy string for the TV remote long-press discoverability hint (all Home/Library variants). */
const val HUB_LONG_PRESS_HINT = "Hold OK for options"

/** Quiet one-line hint; callers position it in a footer slot, never inside the tab row. */
@Composable
fun HubLongPressHint(modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Text(
        text = HUB_LONG_PRESS_HINT,
        color = palette.textMuted.copy(alpha = if (palette.isLight) 0.90f else 0.72f),
        fontSize = HubType.Caption,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = modifier
    )
}
