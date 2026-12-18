package com.glassplayer.tv.hub.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import androidx.compose.ui.text.font.FontWeight

/** Single copy string (string resource) for the TV remote long-press discoverability hint (all Home/Library variants). */
@Composable
fun hubLongPressHintText(): String = stringResource(R.string.hub_long_press_hint)

/** Quiet one-line hint; callers position it in a footer slot, never inside the tab row. */
@Composable
fun HubLongPressHint(modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Text(
        text = hubLongPressHintText(),
        color = palette.textMuted.copy(alpha = if (palette.isLight) 0.90f else 0.72f),
        fontSize = HubType.Caption,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = modifier
    )
}
