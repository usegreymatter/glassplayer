package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R

/** Forgets the active profile's recent searches; shown under Profiles & PIN. */
@Composable
internal fun RecentSearchesSettingsRow(onClear: () -> Unit) {
    SettingsRowSection(
        title = stringResource(R.string.settings_recent_title),
        subtitle = stringResource(R.string.settings_recent_sub)
    ) {
        HubGlassPill(
            label = stringResource(R.string.settings_recent_clear),
            onClick = onClear,
            modifier = Modifier.reach("recent_clear")
        )
    }
}
