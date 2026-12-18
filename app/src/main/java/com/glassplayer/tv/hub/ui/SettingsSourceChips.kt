package com.glassplayer.tv.hub.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.HubCredentials

/** Pill label for the addon-link count in the setup status row. */
internal fun addonChipLabel(addonCount: Int): String = when (addonCount) {
    0 -> "Addon Link (Optional)"
    1 -> "1 Addon"
    else -> "$addonCount Addons"
}

/** "Film sources: ready" line, shown only when every stored link was built automatically. */
@Composable
internal fun FilmSourcesReadyLine(creds: HubCredentials, color: Color) {
    if (!creds.autoFilmSources) return
    Text(
        text = stringResource(R.string.setup_film_sources_ready),
        color = color,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium
    )
}
