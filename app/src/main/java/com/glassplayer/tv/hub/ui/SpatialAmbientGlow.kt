package com.glassplayer.tv.hub.ui

import androidx.compose.ui.graphics.Color
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.Locale

/** Ambient glow tint matched to a title's genre, shared by the stage and the grid screens. */
internal fun resolveMovieAmbientGlow(meta: MediaItemMeta?): Color {
    if (meta == null) return Color(0xFF1E293B)
    val genresLower = meta.genres.map { it.lowercase(Locale.US) }
    return when {
        genresLower.any { it.contains("sci") || it.contains("science") } -> Color(0xFF1E3A5F)
        genresLower.any { it.contains("action") || it.contains("adventure") || it.contains("western") || it.contains("war") } -> Color(0xFF4A3219)
        genresLower.any { it.contains("horror") || it.contains("thriller") || it.contains("crime") || it.contains("mystery") } -> Color(0xFF3D1622)
        genresLower.any { it.contains("animation") || it.contains("family") || it.contains("fantasy") } -> Color(0xFF2A2352)
        genresLower.any { it.contains("comedy") || it.contains("romance") || it.contains("music") } -> Color(0xFF382442)
        genresLower.any { it.contains("drama") || it.contains("history") || it.contains("documentary") } -> Color(0xFF1B3340)
        else -> {
            // Deterministic atmospheric fallback when genre tags are sparse
            val palette = listOf(
                Color(0xFF1E3A5F),
                Color(0xFF4A3219),
                Color(0xFF3D1622),
                Color(0xFF2A2352),
                Color(0xFF1E293B)
            )
            val hash = (meta.title.hashCode() and Int.MAX_VALUE) % palette.size
            palette[hash]
        }
    }
}
