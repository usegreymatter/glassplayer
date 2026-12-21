package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.versions.rememberLabelLang
import java.util.Locale

/** Facts shown under the Home hero title. Built only from data already in [MediaItemMeta]. */
internal data class HeroFacts(
    val year: Int?,
    val runtimeMin: Int?,
    val genres: List<String>,
    val rating: Double?,
    val isTv: Boolean
)

internal fun heroFacts(meta: MediaItemMeta, maxGenres: Int = 2): HeroFacts = HeroFacts(
    year = meta.year?.takeIf { it > 0 },
    runtimeMin = meta.runtimeMin?.takeIf { it > 0 },
    genres = meta.genres.map { it.trim() }.filter { it.isNotEmpty() }.take(maxGenres),
    rating = meta.rating.takeIf { it > 0.1 },
    isTv = meta.isTv
)

/** 166 -> (2, 46); 45 -> (0, 45); null / <= 0 -> null. */
internal fun runtimeHoursMinutes(totalMin: Int?): Pair<Int, Int>? =
    totalMin?.takeIf { it > 0 }?.let { it / 60 to it % 60 }

/** Localised "2 h 46 m"; null when the runtime is unknown. */
@Composable
internal fun runtimeLabel(totalMin: Int?): String? =
    runtimeHoursMinutes(totalMin)?.let { (h, m) ->
        if (h > 0 && m > 0) stringResource(R.string.home_runtime_hm, h, m)
        else if (h > 0) stringResource(R.string.home_runtime_h, h)
        else stringResource(R.string.home_runtime_m, m)
    }

@Composable
internal fun SpatialHeroInfo(meta: MediaItemMeta) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val facts = remember(meta.year, meta.runtimeMin, meta.genres, meta.rating, meta.isTv) { heroFacts(meta) }
    val runtime = runtimeLabel(facts.runtimeMin)
    val typeTag = stringResource(if (facts.isTv) R.string.home_type_series else R.string.home_type_movie)
    val metaLine = joinMeta(
        listOfNotNull(
            facts.year?.toString(),
            runtime,
            facts.genres.joinToString(", ").ifEmpty { typeTag },
            facts.rating?.let { String.format(Locale.US, "★ %.1f", it) }
        ),
        rememberLabelLang()
    )

    Column(modifier = Modifier.fillMaxWidth().widthIn(max = 620.dp)) {
        HubTitleLogoOrText(
            title = meta.title,
            logoUrl = meta.logoUrl(),
            maxWidth = 440.dp,
            maxHeight = 96.dp,
            fallbackFontSize = 44.sp,
            fallbackLineHeight = 48.sp
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = metaLine,
            color = palette.textMuted,
            fontSize = HubType.Body,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (meta.overview.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = meta.overview,
                color = palette.textSecondary,
                fontSize = HubType.Body,
                lineHeight = 20.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.52f)
            )
        }
    }
}
