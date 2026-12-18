package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LocalMovies
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.ViewSidebar
import androidx.compose.material.icons.rounded.ViewStream
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.R

/** The "Look" section (Theme + Home Style): same state and callbacks as before, shown collapsed at the pane bottom. */
internal fun homeStyleSubtitleRes(layout: HubHomeLayout): Int = when (layout) {
    HubHomeLayout.SPATIAL_STAGE -> R.string.settings_home_sub_spatial
    HubHomeLayout.LEFT_RAIL -> R.string.settings_home_sub_left_rail
    HubHomeLayout.TOP_BAR -> R.string.settings_home_sub_top_bar
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeModeRow(themeModeKey: String, leftFocus: FocusRequester, onSelectThemeMode: (String) -> Unit) {
    val activeTheme = HubThemeMode.fromKey(themeModeKey)
    SettingsRowSection(
        title = stringResource(R.string.settings_row_theme, activeTheme.label),
        subtitle = stringResource(R.string.settings_row_theme_sub)
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HubThemeMode.entries.forEachIndexed { idx, mode ->
                val isSelected = activeTheme == mode
                HubGlassPill(
                    label = mode.label,
                    icon = when (mode) {
                        HubThemeMode.PURE_OLED -> Icons.Rounded.DarkMode
                        HubThemeMode.MINIMAL_GLASS -> Icons.Rounded.NightsStay
                        HubThemeMode.WARM_CINEMA -> Icons.Rounded.LocalMovies
                        HubThemeMode.DAYLIGHT_PAPER -> Icons.Rounded.WbSunny
                    },
                    selected = isSelected,
                    primary = isSelected,
                    onClick = { onSelectThemeMode(mode.key) },
                    modifier = if (idx == 0) Modifier.focusProperties { start = leftFocus } else Modifier
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeStyleRow(homeLayoutKey: String, leftFocus: FocusRequester, onSelectHomeLayout: (String) -> Unit) {
    val activeLayout = HubHomeLayout.fromKey(homeLayoutKey)
    SettingsRowSection(
        title = stringResource(R.string.settings_row_home_style, activeLayout.label),
        subtitle = stringResource(homeStyleSubtitleRes(activeLayout))
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HubHomeLayout.entries.forEachIndexed { idx, layout ->
                val isSelected = activeLayout == layout
                HubGlassPill(
                    label = layout.label,
                    icon = when (layout) {
                        HubHomeLayout.LEFT_RAIL -> Icons.Rounded.ViewSidebar
                        HubHomeLayout.TOP_BAR -> Icons.Rounded.ViewStream
                        HubHomeLayout.SPATIAL_STAGE -> Icons.Rounded.ViewCarousel
                    },
                    selected = isSelected,
                    primary = isSelected,
                    onClick = { onSelectHomeLayout(layout.key) },
                    modifier = if (idx == 0) Modifier.focusProperties { start = leftFocus } else Modifier
                )
            }
        }
    }
}
