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
    val originalLanguage: String = ""
) {
    val isMovie: Boolean get() = mediaType.equals("movie", ignoreCase = true)
    val isTv: Boolean get() = mediaType.equals("tv", ignoreCase = true)

    fun posterUrl(size: String = "w342"): String? = tmdbImageUrl(posterPath, size)

    fun backdropUrl(size: String = "w1280"): String? = tmdbImageUrl(backdropPath, size)

    fun logoUrl(size: String = "w500"): String? = tmdbImageUrl(logoPath, size)
}

data class TvSeasonSummary(
    val seasonNumber: Int,
    val name: String,
    val episodeCount: Int,
    val posterPath: String? = null,
    val airDate: String? = null
)

data class TvEpisodeMeta(
    val tmdbId: Int = 0,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val title: String,
    val overview: String = "",
    val stillPath: String? = null,
    val airDate: String? = null,
    val runtimeMin: Int? = null,
    val rating: Double = 0.0
) {
    fun stillUrl(size: String = "w300"): String? = tmdbImageUrl(stillPath, size)
}

data class CastMember(
    val personId: Int,
    val name: String,
    val character: String? = null,
    val profilePath: String? = null
) {
    fun profileUrl(size: String = "w185"): String? = tmdbImageUrl(profilePath, size)
}

data class MediaDetailsResult(
    val meta: MediaItemMeta,
    val recommendations: List<MediaItemMeta> = emptyList(),
    val similar: List<MediaItemMeta> = emptyList(),
    val seasons: List<TvSeasonSummary> = emptyList(),
    val numberOfSeasons: Int = seasons.size,
    val director: String? = null,
    val cast: List<CastMember> = emptyList(),
    val trailerYoutubeKey: String? = null,
    val collectionId: Int? = null,
    val collectionName: String? = null,
    val latestAiredSeason: Int? = null,
    val latestAiredEpisode: Int? = null
)

data class CollectionInfo(
    val id: Int,
    val name: String,
    val parts: List<MediaItemMeta>
)

enum class RadarTargetQuality(val label: String) {
    FOUR_K("4K HDR/UHD"),
    HD_1080P("1080p HD"),
    ANY_CLEAN_HD("Any Clean HD")
}

data class QualityRadarItem(
    val tmdbId: Int,
    val mediaType: String,
    val title: String,
    val posterPath: String? = null,
    val year: Int? = null,
    val imdbId: String? = null,
    val targetQuality: RadarTargetQuality = RadarTargetQuality.FOUR_K,
    val addedAt: Long = System.currentTimeMillis(),
    val lastCheckedAt: Long = 0L,
    val foundQualityBadge: String? = null,
    val isReady: Boolean = false
) {
    fun posterUrl(size: String = "w342"): String? = tmdbImageUrl(posterPath, size)
}

data class ShowTrackPreference(
    val tmdbId: Int,
    val audioLang: String? = null,
    val subtitleLang: String? = null,
    val subtitlesOff: Boolean = false,
    /** "movie" / "tv"; blank = legacy record saved before media type was tracked. */
    val mediaType: String = ""
)

data class ScraperStream(
    val infoHash: String,
    val fileIdx: Int? = null,
    val title: String,
    val filename: String? = null,
    val sizeBytes: Long? = null,
    val resolution: String? = null, // "2160p", "1080p", "720p", "480p"
    val hdrTag: String? = null,     // "HDR10+", "HDR+DV", "HDR10", "DV", null
    val audioTag: String? = null,   // "Atmos", "TrueHD", "DTS-HD MA", "DDP5.1", etc.
    val languages: List<String> = emptyList(),
    val source: String = "",
    val seeders: Int? = null,
    val bingeGroup: String? = null,
    val directUrl: String? = null,
    /** Addon `name` line; often the only carrier of the cached marker. Never log it. */
    val name: String = ""
)

data class RankedStream(
    val stream: ScraperStream,
    val score: Int,
    val badges: List<String> = emptyList(),
    val reasons: List<String> = emptyList(),
    val isCam: Boolean = false
)

data class RdDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val directVerificationUrl: String? = null,
    val expiresInSec: Int,
    val intervalSec: Int
)

data class RdTokenResponse(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSec: Long,
    val tokenType: String = "Bearer"
)

data class RdTorrentFile(
    val id: Int,
    val path: String,
    val bytes: Long,
    val selected: Boolean = false,
    val linkIndex: Int? = null
)

data class RdTorrent(
    val id: String,
    val filename: String,
    val hash: String,
    val bytes: Long,
    val status: String,
    val progress: Double = 0.0,
    val links: List<String> = emptyList(),
    val files: List<RdTorrentFile> = emptyList(),
    val added: String? = null
)

data class RdTorrentDetails(
    val id: String,
    val filename: String,
    val status: String,
    val progress: Int,
    val files: List<RdTorrentFile>,
    val links: List<String>
)

data class WatchlistItem(
    val tmdbId: Int,
    val mediaType: String,
    val title: String,
    val posterPath: String? = null,
    val year: String? = null,
    val addedAt: Long = System.currentTimeMillis()
) {
    fun posterUrl(size: String = "w342"): String? = tmdbImageUrl(posterPath, size)
}

data class HomeCacheSnapshot(
    val trending: List<MediaItemMeta> = emptyList(),
    val movies: List<MediaItemMeta> = emptyList(),
    val shows: List<MediaItemMeta> = emptyList(),
    val cachedAtMs: Long = System.currentTimeMillis()
)

data class RdUnrestrictedLink(
    val id: String,
    val filename: String,
    val mimeType: String? = null,
    val fileSize: Long = 0L,
    val downloadUrl: String,
    val streamable: Boolean = true
)

data class ResolvedStreamResult(
    val rankedStream: RankedStream,
    val unrestrictedLink: RdUnrestrictedLink,
    val torrentId: String? = null,
    val providerName: String? = null
)

data class SubtitleCandidate(
    val id: String,
    val language: String,
    val releaseName: String,
    val downloadUrl: String,
    val provider: String, // "SubDL" or "OpenSubtitles"
    val hearingImpaired: Boolean = false,
    val rating: Double = 0.0
)

data class OnlineSubtitleCandidate(
    val id: String,
    val releaseName: String,
    val language: String,
    val source: String, // "SubDL" or "OpenSubtitles"
    val downloadUrl: String,
    val isHearingImpaired: Boolean = false,
    val rating: Double = 0.0
)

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

data class UserProfile(
    val id: String,
    val name: String,
    val avatarColorHex: Long = 0xFF4F8EF7,
    val isKids: Boolean = false,
    val hasPin: Boolean = false,
    val hasOwnRdKey: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class RdAccountInfo(
    val username: String,
    val isPremium: Boolean,
    val daysRemaining: Int,
    val expirationIso: String
)

data class AppUpdateInfo(
    val versionTag: String,
    val versionName: String,
    val apkDownloadUrl: String,
    val releaseNotes: String
)

data class AddonHealthStatus(
    val baseUrl: String,
    val name: String,
    val isHealthy: Boolean,
    val latencyMs: Long
)

data class NowPlayingSnapshot(
    val title: String,
    val subtitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPaused: Boolean = false,
    val nightMode: Boolean = false,
    val cast: List<CastMember> = emptyList()
)

data class HubCredentials(
    val rdAccessToken: String? = null,
    val rdRefreshToken: String? = null,
    val rdClientId: String? = null,
    val rdClientSecret: String? = null,
    val rdTokenExpiresAtMs: Long = 0L,
    val traktAccessToken: String? = null,
    val traktRefreshToken: String? = null,
    val traktClientId: String? = null,
    val traktClientSecret: String? = null,
    val traktTokenExpiresAtMs: Long = 0L,
    val openAiApiKey: String? = null,
    val tmdbApiKey: String? = null,
    val subdlApiKey: String? = null,
    val openSubtitlesApiKey: String? = null,
    val scraperBaseUrls: List<String> = DEFAULT_SCRAPER_URLS,
    val watchRegion: String = "US",
    val preferredSubtitleLang: String = "en",
    val tvSupportsDolbyVision: Boolean = false,
    val hideCamStreams: Boolean = true,
    val hasBackupRdKey: Boolean = false,
    val preferredAudioLang: String = "en",
    val alwaysChooseSource: Boolean = false,
    val themeMode: String = "oled",
    val homeLayout: String = "spatial_stage",
    val ambientScreensaverEnabled: Boolean = true,
    val smartLightsWebhookUrl: String = "",
    val watchPartyRelayUrl: String = "",
    val homeCacheServerUrl: String = "",
    val hdrMode: String = "auto",
    val cinemaClarity: String = "subtle",
    val autoDayNightTheme: Boolean = false,
    val torBoxApiKey: String = "",
    val allDebridApiKey: String = "",
    val premiumizeApiKey: String = "",
    /** Build-time TMDB key (BuildConfig). Never exported or shown; a user key always wins over it. */
    val builtInTmdbKey: String = "",
    /** True when every stored addon link was built automatically from the signed source config. */
    val autoFilmSources: Boolean = false
) {
    /** User-entered TMDB key if present, otherwise the built-in one, otherwise null. */
    val effectiveTmdbKey: String?
        get() = tmdbApiKey?.trim()?.takeIf { it.isNotEmpty() }
            ?: builtInTmdbKey.trim().takeIf { it.isNotEmpty() }
    val usesBuiltInTmdbKey: Boolean
        get() = tmdbApiKey.isNullOrBlank() && builtInTmdbKey.isNotBlank()
    val hasRdAuth: Boolean get() = !rdAccessToken.isNullOrBlank()
    val hasTorBoxKey: Boolean get() = torBoxApiKey.isNotBlank()
    val hasAllDebridKey: Boolean get() = allDebridApiKey.isNotBlank()
    val hasPremiumizeKey: Boolean get() = premiumizeApiKey.isNotBlank()
    val hasAnyDebridAuth: Boolean get() = hasRdAuth || hasTorBoxKey || hasAllDebridKey || hasPremiumizeKey
    val hasTraktAuth: Boolean get() = !traktAccessToken.isNullOrBlank()
    val hasTraktClientCreds: Boolean get() = !traktClientId.isNullOrBlank() && !traktClientSecret.isNullOrBlank()
    val hasOpenAiKey: Boolean get() = !openAiApiKey.isNullOrBlank()
    val hasTmdbKey: Boolean get() = effectiveTmdbKey != null
    val hasSubdlKey: Boolean get() = !subdlApiKey.isNullOrBlank()

    companion object {
        val DEFAULT_SCRAPER_URLS: List<String> = emptyList()
    }
}
