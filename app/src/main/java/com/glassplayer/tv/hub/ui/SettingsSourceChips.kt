package com.glassplayer.tv.hub.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.ServiceHealthResult
import com.glassplayer.tv.hub.data.SetupReadiness
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.versions.rememberLabelLang

/** Pill label for the addon-link count in the setup status row. */
@Composable
internal fun addonChipLabel(addonCount: Int): String = when (addonCount) {
    0 -> stringResource(R.string.phone_chip_addon_none)
    1 -> stringResource(R.string.phone_chip_addon_one)
    else -> stringResource(R.string.phone_chip_addon_many, addonCount)
}

/** Localised form of [SetupReadiness.tmdbChipLabel], which stays the one place that decides which case applies. */
@Composable
internal fun tmdbChipText(creds: HubCredentials): String {
    val label = SetupReadiness.tmdbChipLabel(creds)
    return when {
        label.endsWith("Built-in") -> stringResource(R.string.phone_chip_tmdb_builtin)
        label.endsWith("(Optional)") -> stringResource(R.string.phone_chip_tmdb_optional)
        else -> label
    }
}

/**
 * Row title for a connected addon. Root cause (r6): the title fell back to the stored URL whenever no
 * health result existed yet, and an auto-built URL embeds the user's debrid key, so the key was drawn on
 * the TV until the first health check finished. Auto-built links never fall back to the URL.
 */
internal fun addonRowTitle(
    index: Int,
    url: String,
    healthName: String?,
    autoBuilt: Boolean,
    autoTitle: String = "Film source ${index + 1} (auto)"
): String = healthName?.takeIf { it.isNotBlank() } ?: if (autoBuilt) autoTitle else url

/** Service brand names stay Latin in every language; Arabic wraps them in a short phrase. */
@Composable
internal fun serviceName(brand: String): String = stringResource(R.string.settings_service_name, brand)

/** Display form of a health-check result: "Addon N" and "Unreachable" are app wording, the rest are tokens. */
@Composable
internal fun healthPillText(res: ServiceHealthResult): String {
    val addon = res.label.removePrefix("Addon ").toIntOrNull()
    val name = if (addon != null) stringResource(R.string.settings_addon_number, addon) else serviceName(res.label)
    val detail = when {
        res.ok -> stringResource(R.string.settings_latency_ms, res.latencyMs)
        res.detail == "Unreachable" -> stringResource(R.string.settings_unreachable)
        else -> res.detail
    }
    return joinMeta(listOf(name, detail), rememberLabelLang())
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
