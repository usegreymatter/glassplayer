package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.versions.rememberLabelLang
import java.util.Locale

/** Hero meta line "2024  ·  ★ 7.5  ·  2h 8m  ·  genres". Numbers go in as strings so digits stay Western. */
@Composable
internal fun detailMetaLine(meta: MediaItemMeta): String {
    val parts = mutableListOf<String>()
    meta.year?.let { parts += stringResource(R.string.detail_meta_year, it.toString()) }
    if (meta.rating > 0.1) {
        parts += stringResource(R.string.detail_meta_rating, String.format(Locale.US, "%.1f", meta.rating))
    }
    val runtime = meta.runtimeMin ?: 0
    if (runtime > 0) {
        val h = (runtime / 60).toString()
        val m = (runtime % 60).toString()
        parts += when {
            runtime < 60 -> stringResource(R.string.detail_runtime_m, m)
            runtime % 60 == 0 -> stringResource(R.string.detail_runtime_h, h)
            else -> stringResource(R.string.detail_runtime_hm, h, m)
        }
    }
    // Genres are TMDB data: shown as received, never translated here.
    if (meta.genres.isNotEmpty()) parts += meta.genres.take(3).joinToString(", ")
    return joinMeta(parts, rememberLabelLang(), wide = true)
}
