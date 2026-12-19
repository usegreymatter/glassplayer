package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.R

/** Playback settings: "Rewind on resume" and "Still watching?" prompt. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResumeAndBingeRows(playerPrefs: PlayerPrefs) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var rewindSec by remember(playerPrefs) { mutableStateOf(playerPrefs.resumeRewindSec) }
    var stillAfter by remember(playerPrefs) { mutableStateOf(playerPrefs.stillWatchingAfter) }

    val off = stringResource(R.string.settings_value_off)
    Text(
        text = stringResource(R.string.settings_rewind_title, if (rewindSec == 0) off else stringResource(R.string.settings_seconds, rewindSec)),
        color = palette.textMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PlayerPrefs.RESUME_REWIND_OPTIONS.forEach { sec ->
            HubGlassPill(
                label = if (sec == 0) off else stringResource(R.string.settings_seconds, sec),
                selected = rewindSec == sec,
                primary = rewindSec == sec,
                onClick = { rewindSec = sec; playerPrefs.resumeRewindSec = sec },
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp
            )
        }
    }

    Text(
        text = stringResource(R.string.settings_still_after, if (stillAfter == 0) off else pluralStringResource(R.plurals.settings_episodes, stillAfter, stillAfter)),
        color = palette.textMuted,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PlayerPrefs.STILL_WATCHING_OPTIONS.forEach { n ->
            HubGlassPill(
                label = if (n == 0) off else "$n",
                selected = stillAfter == n,
                primary = stillAfter == n,
                onClick = { stillAfter = n; playerPrefs.stillWatchingAfter = n },
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp
            )
        }
    }
}
