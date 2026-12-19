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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.R

/** The "Look" section (Theme + Home Style): same state and callbacks as before, shown collapsed at the pane bottom. */
internal fun homeStyleSubtitleRes(layout: HubHomeLayout): Int = when (layout) {
    HubHomeLayout.SPATIAL_STAGE -> R.string.settings_home_sub_spatial
    HubHomeLayout.LEFT_RAIL -> R.string.settings_home_sub_left_rail
    HubHomeLayout.TOP_BAR -> R.string.settings_home_sub_top_bar
}

internal fun themeModeRes(mode: HubThemeMode): Int = when (mode) {
    HubThemeMode.PURE_OLED -> R.string.settings_theme_oled
    HubThemeMode.MINIMAL_GLASS -> R.string.settings_theme_glass
    HubThemeMode.WARM_CINEMA -> R.string.settings_theme_warm
    HubThemeMode.DAYLIGHT_PAPER -> R.string.settings_theme_daylight
}

internal fun homeLayoutRes(layout: HubHomeLayout): Int = when (layout) {
    HubHomeLayout.LEFT_RAIL -> R.string.settings_layout_left_rail
    HubHomeLayout.TOP_BAR -> R.string.settings_layout_top_bar
    HubHomeLayout.SPATIAL_STAGE -> R.string.settings_layout_stage
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemeModeRow(themeModeKey: String, onSelectThemeMode: (String) -> Unit) {
    val activeTheme = HubThemeMode.fromKey(themeModeKey)
    SettingsRowSection(
        title = stringResource(R.string.settings_row_theme, stringResource(themeModeRes(activeTheme))),
        subtitle = stringResource(R.string.settings_row_theme_sub)
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HubThemeMode.entries.forEach { mode ->
                val isSelected = activeTheme == mode
                HubGlassPill(
                    label = stringResource(themeModeRes(mode)),
                    icon = when (mode) {
                        HubThemeMode.PURE_OLED -> Icons.Rounded.DarkMode
                        HubThemeMode.MINIMAL_GLASS -> Icons.Rounded.NightsStay
                        HubThemeMode.WARM_CINEMA -> Icons.Rounded.LocalMovies
                        HubThemeMode.DAYLIGHT_PAPER -> Icons.Rounded.WbSunny
                    },
                    selected = isSelected,
                    primary = isSelected,
                    onClick = { onSelectThemeMode(mode.key) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeStyleRow(homeLayoutKey: String, onSelectHomeLayout: (String) -> Unit) {
    val activeLayout = HubHomeLayout.fromKey(homeLayoutKey)
    SettingsRowSection(
        title = stringResource(R.string.settings_row_home_style, stringResource(homeLayoutRes(activeLayout))),
        subtitle = stringResource(homeStyleSubtitleRes(activeLayout))
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HubHomeLayout.entries.forEach { layout ->
                val isSelected = activeLayout == layout
                HubGlassPill(
                    label = stringResource(homeLayoutRes(layout)),
                    icon = when (layout) {
                        HubHomeLayout.LEFT_RAIL -> Icons.Rounded.ViewSidebar
                        HubHomeLayout.TOP_BAR -> Icons.Rounded.ViewStream
                        HubHomeLayout.SPATIAL_STAGE -> Icons.Rounded.ViewCarousel
                    },
                    selected = isSelected,
                    primary = isSelected,
                    onClick = { onSelectHomeLayout(layout.key) }
                )
            }
        }
    }
}
