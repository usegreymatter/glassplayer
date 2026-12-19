package com.glassplayer.tv.hub.home

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem

/**
 * Pure helpers that turn already-fetched data into the optional [HomeInputs] (Because you watched, New episodes,
 * Next in series). No I/O, no stores: the view model fetches, these only shape.
 */

/** Synthetic [com.glassplayer.tv.hub.ui.HubHomeUiState.spatialDeckItems] keys that carry per-seed home data. */
const val BYW_DECK_PREFIX = "byw_"
const val NEXT_IN_SERIES_PREFIX = "nextcol_"
const val NEXT_IN_SERIES_SEED_PREFIX = "nextcolseed_"
const val ARABIC_PICKS_DECK = "arabic_picks"

/** "movie_12" / "movie:12" / "tv:7" -> ("movie", 12); null when it is not a title key. */
fun parseTitleKey(key: String): Pair<String, Int>? {
    val i = key.indexOfFirst { it == ':' || it == '_' }
    if (i <= 0) return null
    val id = key.substring(i + 1).toIntOrNull() ?: return null
    return key.substring(0, i).lowercase() to id
}

/** Poster-less items look broken on a poster rail; the builder drops them (search is not touched). */
fun MediaItemMeta.hasPoster(): Boolean = !posterPath.isNullOrBlank()

/** Below this a title was only sampled: it says nothing about taste. */
const val MIN_SEED_PERCENT = 5f

/**
 * Titles that may seed recommendations: really watched (at least [MIN_SEED_PERCENT], finished included), newest
 * first, one per title. Being in My List is not a watch, so My List is deliberately not an input.
 */
fun recommendationSeeds(history: List<WatchProgressEntry>, max: Int = 3): List<WatchProgressEntry> =
    history.filter { it.progressPercent >= MIN_SEED_PERCENT }
        .sortedByDescending { it.updatedAtMs }
        .distinctBy { titleKey(it.mediaType, it.tmdbId) }
        .take(max)

/** The "TV" badge only tells something apart in a mixed row; a row of only shows does without it. */
fun showsTvBadge(mediaTypes: List<String>): Boolean = mediaTypes.any { !it.equals("tv", ignoreCase = true) }

/**
 * [decks] entries keyed "byw_<seedKey>" and "nextcol_<seedKey>" become [SeedRecs]; the seed title comes from
 * [titleOf] (null -> the seed is unknown and its row is skipped). "Next in series" rows come first.
 */
fun seedRecsFromDecks(decks: Map<String, List<MediaItemMeta>>, titleOf: (String) -> String?): List<SeedRecs> {
    fun collect(prefix: String) = decks.entries.filter { it.key.startsWith(prefix) }.mapNotNull { (k, items) ->
        val seed = k.removePrefix(prefix)
        val title = titleOf(seed)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (items.isEmpty()) null else SeedRecs(seed, title, items)
    }
    return collect(NEXT_IN_SERIES_PREFIX).map { it.copy(seedKey = "next_${it.seedKey}") } + collect(BYW_DECK_PREFIX)
}

/**
 * New-episodes row items: shows that carry a badge (keyed by TMDB id), resolved from Continue Watching and My List.
 * A badged id with no known title is skipped (no poster/title to show).
 */
fun newEpisodeMetas(
    badges: Map<Int, String>,
    continueWatching: List<WatchProgressEntry>,
    watchlist: List<WatchlistItem>,
    known: Map<String, MediaItemMeta>
): List<MediaItemMeta> {
    if (badges.isEmpty()) return emptyList()
    val out = ArrayList<MediaItemMeta>()
    for (id in badges.keys) {
        val key = titleKey("tv", id)
        val meta = known[key]
            ?: continueWatching.firstOrNull { it.tmdbId == id && it.mediaType.equals("tv", true) }?.let {
                MediaItemMeta(it.tmdbId, it.imdbId, "tv", it.title, posterPath = it.posterPath, backdropPath = it.backdropPath)
            }
            ?: watchlist.firstOrNull { it.tmdbId == id && it.mediaType.equals("tv", true) }?.let {
                MediaItemMeta(it.tmdbId, mediaType = "tv", title = it.title, year = it.year?.toIntOrNull(), posterPath = it.posterPath)
            }
        if (meta != null) out += meta
    }
    return out
}

/**
 * Next unwatched film of a collection. [parts] in any order (sorted by release here); returns the first unwatched
 * part that has at least one watched part before it, or null (nothing finished yet, or all finished).
 * Unreleased parts (no release date, or a date after [todayIso]) are never surfaced, for any profile.
 */
fun nextInCollection(
    parts: List<MediaItemMeta>,
    watchedKeys: Set<String>,
    todayIso: String = java.time.LocalDate.now().toString()
): MediaItemMeta? {
    fun watched(p: MediaItemMeta): Boolean {
        val k = titleKey(p.mediaType, p.tmdbId)
        return k in watchedKeys || k.replace(':', '_') in watchedKeys
    }
    val ordered = parts.sortedWith(
        compareBy<MediaItemMeta> { it.releaseDate?.takeIf { d -> d.isNotBlank() } ?: it.year?.let { y -> "$y-12-31" } ?: "9999" }
            .thenBy { it.tmdbId }
    )
    val lastWatched = ordered.indexOfLast(::watched)
    if (lastWatched < 0) return null
    fun released(p: MediaItemMeta) = p.releaseDate?.trim()?.takeIf { it.isNotEmpty() }?.let { it.take(10) <= todayIso } == true
    return ordered.drop(lastWatched + 1).firstOrNull { !watched(it) && released(it) }
}
