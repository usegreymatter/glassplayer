package com.glassplayer.tv.hub.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R

/** "Start over" pill shown next to the Play/Resume button of the detail hero. */
@Composable
internal fun DetailStartOverPill(onStartOver: () -> Unit) {
    HubGlassPill(
        label = stringResource(R.string.detail_start_over),
        icon = Icons.Rounded.Replay,
        onClick = onStartOver
    )
}
