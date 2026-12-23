package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.tmdbImageUrl
import com.glassplayer.tv.hub.home.HomeRow
import com.glassplayer.tv.hub.home.showsTvBadge
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.joinMeta
import java.util.Locale

/** One poster / landscape card of a stacked row, already resolved from the D2 builder row. */
internal data class RowCardModel(
    val key: String,
    val title: String,
    val subtitle: String,
    val artUrl: String?,
    val badge: String?,
    val newEpisode: Boolean,
    val progress: Float?,
    val meta: MediaItemMeta,
    val resume: WatchProgressEntry?
)

internal fun WatchProgressEntry.toMeta() = MediaItemMeta(
    tmdbId = tmdbId, imdbId = imdbId, mediaType = mediaType, title = title,
    posterPath = posterPath, backdropPath = backdropPath
)

/** Cards of one deck: Continue Watching (landscape + progress), My List, or any meta deck. Presentation only. */
internal fun buildRowCards(
    deck: SpatialDeckKind,
    row: HomeRow?,
    fallbackItems: List<MediaItemMeta>,
    trendingById: Map<Int, MediaItemMeta>,
    newEpisodeBadges: Map<Int, String>,
    tvBadge: String = "TV",
    lang: LabelLang = LabelLang.EN,
    cwSubtitle: (WatchProgressEntry) -> String
): List<RowCardModel> {
    val cards = when (deck) {
        SpatialDeckKind.CONTINUE_WATCHING -> row?.entries.orEmpty().map { e ->
            val newEp = if (e.mediaType.equals("tv", true)) newEpisodeBadges[e.tmdbId] else null
            RowCardModel(
                key = "spatial_cw_${e.storageKey}", title = e.title, subtitle = cwSubtitle(e),
                artUrl = tmdbImageUrl(e.backdropPath, "w780") ?: tmdbImageUrl(e.posterPath, "w342"),
                badge = newEp ?: if (e.mediaType.equals("tv", true)) tvBadge else null, newEpisode = newEp != null,
                progress = e.progressPercent / 100f, meta = e.toMeta(), resume = e
            )
        }
        SpatialDeckKind.MY_LIBRARY -> row?.watchlist.orEmpty().map { w ->
            val newEp = if (w.mediaType.equals("tv", true)) newEpisodeBadges[w.tmdbId] else null
            RowCardModel(
                key = "spatial_wl_${w.mediaType}_${w.tmdbId}", title = w.title, subtitle = w.year.orEmpty(),
                artUrl = w.posterUrl("w342"),
                badge = newEp ?: if (w.mediaType.equals("tv", true)) tvBadge else null, newEpisode = newEp != null,
                progress = null,
                meta = trendingById[w.tmdbId] ?: MediaItemMeta(
                    tmdbId = w.tmdbId, mediaType = w.mediaType, title = w.title,
                    year = w.year?.toIntOrNull(), posterPath = w.posterPath
                ),
                resume = null
            )
        }
        else -> (row?.metas ?: fallbackItems).map { m ->
            RowCardModel(
                key = "spatial_${deck.deckKey}_${m.mediaType}_${m.tmdbId}", title = m.title,
                subtitle = joinMeta(
                    listOfNotNull(
                        m.year?.toString(),
                        if (m.rating > 0.1) String.format(Locale.US, "★ %.1f", m.rating) else null
                    ),
                    lang
                ),
                artUrl = m.posterUrl("w342"), badge = if (m.isTv) tvBadge else null, newEpisode = false,
                progress = null, meta = m, resume = null
            )
        }
    }
    // "New episode" badges stay; only the plain "TV" one is dropped when every card is a show.
    if (showsTvBadge(cards.map { it.meta.mediaType })) return cards
    return cards.map { if (it.newEpisode) it else it.copy(badge = null) }
}
