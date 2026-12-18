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

/**
 * Row title for a connected addon. Root cause (r6): the title fell back to the stored URL whenever no
 * health result existed yet, and an auto-built URL embeds the user's debrid key, so the key was drawn on
 * the TV until the first health check finished. Auto-built links never fall back to the URL.
 */
internal fun addonRowTitle(index: Int, url: String, healthName: String?, autoBuilt: Boolean): String =
    healthName?.takeIf { it.isNotBlank() } ?: if (autoBuilt) "Film source ${index + 1} (auto)" else url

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
