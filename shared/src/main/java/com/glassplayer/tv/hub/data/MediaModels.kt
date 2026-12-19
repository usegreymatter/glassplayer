package com.glassplayer.tv.hub.data

fun tmdbImageUrl(path: String?, size: String): String? =
    path?.takeIf { it.isNotBlank() }?.let { clean ->
        if (clean.startsWith("http")) clean else "https://image.tmdb.org/t/p/$size$clean"
    }

enum class StreamingProvider(
    val tmdbProviderId: Int?,
    val displayName: String,
    val aliases: List<String> = emptyList()
) {
    ALL(null, "All", listOf("all", "any", "everything")),
    NETFLIX(8, "Netflix", listOf("netflix")),
    DISNEY_PLUS(337, "Disney+", listOf("disney+", "disney plus", "disneyplus", "disney")),
    APPLE_TV(350, "Apple TV+", listOf("apple tv+", "apple tv plus", "apple tv", "appletv")),
    MAX(1899, "Max", listOf("max", "hbo max", "hbomax", "hbo")),
    HULU(15, "Hulu", listOf("hulu")),
    PRIME_VIDEO(9, "Prime Video", listOf("prime video", "amazon prime", "amazon prime video", "prime", "amazon")),
    PARAMOUNT_PLUS(531, "Paramount+", listOf("paramount+", "paramount plus", "paramountplus", "paramount"));

    companion object {
        val selectableProviders: List<StreamingProvider> = entries.toList()

        fun fromTmdbId(id: Int): StreamingProvider? =
            entries.firstOrNull { it.tmdbProviderId == id }

        fun fromName(raw: String?): StreamingProvider? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            if (normalized.isEmpty()) return null
            return entries.firstOrNull { provider ->
                provider.displayName.lowercase() == normalized ||
                    provider.name.lowercase() == normalized ||
                    provider.aliases.any { it == normalized }
            } ?: entries.firstOrNull { provider ->
                provider != ALL && provider.aliases.any { normalized.contains(it) }
            }
        }
    }
}

data class MediaItemMeta(
    val tmdbId: Int,
    val imdbId: String? = null,
    val mediaType: String, // "movie" or "tv"
    val title: String,
    val year: Int? = null,
    val overview: String = "",
    val rating: Double = 0.0,
    val runtimeMin: Int? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val genres: List<String> = emptyList(),
    val providers: List<StreamingProvider> = emptyList(),
    val logoPath: String? = null,
    val releaseDate: String? = null,
    /** Real rating when known (G, PG, TV-MA...) or the server-verified cap for kids-capped discover results. Never persisted. */
    val certification: String? = null,
    /** TMDB `original_language`, blank when the source did not say. */
    val originalLanguage: String = "",
    /** TMDB `vote_count`; 0 when the source did not say. */
    val voteCount: Int = 0
) {
    val isMovie: Boolean get() = mediaType.equals("movie", ignoreCase = true)
    val isTv: Boolean get() = mediaType.equals("tv", ignoreCase = true)

    fun posterUrl(size: String = "w342"): String? = tmdbImageUrl(posterPath, size)

    fun backdropUrl(size: String = "w1280"): String? = tmdbImageUrl(backdropPath, size)

    fun logoUrl(size: String = "w500"): String? = tmdbImageUrl(logoPath, size)
}

data class WatchProgressEntry(
    val tmdbId: Int,
    val imdbId: String? = null,
    val mediaType: String, // "movie" or "tv"
    val title: String,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtMs: Long = System.currentTimeMillis(),
    /** true = Trakt percent-only marker, false = real measurement, null = legacy/unflagged (pre-8.9.2). */
    val percentOnly: Boolean? = null
) {
    val progressPercent: Float
        get() = if (durationMs <= 0L) 0f else ((positionMs.toDouble() / durationMs.toDouble()) * 100.0)
            .toFloat()
            .coerceIn(0f, 100f)

    val isCompleted: Boolean
        get() = durationMs > 0L && progressPercent >= 90f

    val storageKey: String
        get() = if (mediaType.equals("tv", ignoreCase = true) && season != null && episode != null) {
            "tv:$tmdbId:s${season}e${episode}"
        } else {
            "${mediaType.lowercase()}:$tmdbId"
        }
}
