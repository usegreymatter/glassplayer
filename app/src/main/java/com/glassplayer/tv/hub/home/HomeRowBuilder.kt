package com.glassplayer.tv.hub.home

import com.glassplayer.tv.hub.data.GenreNames
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.policy.ViewerGate
import com.glassplayer.tv.hub.policy.admitEntries

/** What a home row is. Layouts map kind (+ [HomeRow.deckKey]) to a title and a renderer; they never re-derive rows. */
enum class HomeRowKind {
    CONTINUE_WATCHING, NEW_EPISODES, PICK_UP_AGAIN, BECAUSE_YOU_WATCHED, MY_LIST, ARABIC_PICKS,
    TRENDING_MOVIES, TRENDING_SHOWS, GENRE
}

/**
 * One home row. Exactly one of [entries] (Continue Watching), [watchlist] (My List) or [metas] (everything else,
 * incl. "Pick up again?") is filled. [label] carries the dynamic part (seed title, genre name) or null.
 */
data class HomeRow(
    val kind: HomeRowKind,
    val deckKey: String,
    val label: String? = null,
    val entries: List<WatchProgressEntry> = emptyList(),
    val watchlist: List<WatchlistItem> = emptyList(),
    val metas: List<MediaItemMeta> = emptyList()
) {
    val size: Int get() = entries.size + watchlist.size + metas.size
}

/** A titled list of already-fetched items: a genre deck, a kids deck, ... [deckKey] is stable ("genre_28"). */
data class DeckInput(val deckKey: String, val label: String, val items: List<MediaItemMeta>)

/** "Because you watched [seedTitle]" recommendations for one seed. */
data class SeedRecs(val seedKey: String, val seedTitle: String, val items: List<MediaItemMeta>)

/**
 * Everything the builder needs, already fetched. Optional inputs default to empty so later rounds plug in
 * (Arabic picks, because-you-watched, new episodes) without touching the builder or the layouts.
 */
data class HomeInputs(
    val profile: UserProfile,
    val continueWatching: List<WatchProgressEntry> = emptyList(),
    val newEpisodes: List<MediaItemMeta> = emptyList(),
    val becauseYouWatched: List<SeedRecs> = emptyList(),
    val watchlist: List<WatchlistItem> = emptyList(),
    val arabicPicks: List<MediaItemMeta> = emptyList(),
    val trendingMovies: List<MediaItemMeta> = emptyList(),
    val trendingShows: List<MediaItemMeta> = emptyList(),
    /** Adult profiles: genre decks from the profile's own history, best first (builder shows at most 2). */
    val genreDecks: List<DeckInput> = emptyList(),
    /** Kids profiles: Family / Animation / Kids TV decks (builder ignores [genreDecks] for kids). */
    val kidsDecks: List<DeckInput> = emptyList(),
    /** "movie:123" keys (also accepted as "movie_123") of finished titles; hidden from discovery rows only. */
    val watchedKeys: Set<String> = emptySet(),
    val hiddenKeys: Set<String> = emptySet(),
    /** Catalog metadata by [titleKey]; lets the kids gate judge Continue Watching / My List entries. */
    val knownMeta: Map<String, MediaItemMeta> = emptyMap()
)

fun titleKey(mediaType: String, tmdbId: Int): String = "${mediaType.lowercase()}:$tmdbId"

/**
 * THE home row order: display order and de-dupe priority. Continue Watching, My List, Trending, then Because you
 * watched. Kids decks follow Trending (so the row cap never cuts them); adult genre rows come last.
 */
fun homeRowRank(kind: HomeRowKind, kids: Boolean = false): Int = when (kind) {
    HomeRowKind.CONTINUE_WATCHING -> 0
    HomeRowKind.MY_LIST -> 1
    HomeRowKind.TRENDING_MOVIES -> 2
    HomeRowKind.TRENDING_SHOWS -> 3
    HomeRowKind.BECAUSE_YOU_WATCHED -> 4
    HomeRowKind.GENRE -> if (kids) 5 else 9
    HomeRowKind.NEW_EPISODES -> 6
    HomeRowKind.PICK_UP_AGAIN -> 7
    HomeRowKind.ARABIC_PICKS -> 8
}

/** Genre rows drop titles the audience clearly disliked; unrated and little-voted titles stay. */
fun isPoorlyRated(meta: MediaItemMeta): Boolean =
    meta.voteCount >= HomeRowBuilder.MIN_VOTES_TO_JUDGE && meta.rating < HomeRowBuilder.MIN_GENRE_RATING

/**
 * The single home-row pipeline. Pure: same inputs -> same rows. Both the spatial stage and the classic home screen
 * render this output; neither builds its own list.
 *
 * Rules: viewer gate on every input; finished titles hidden from discovery rows (never from Library/search);
 * each title in its highest-priority row only; empty rows dropped; <= [MAX_ROWS] rows, <= [MAX_CARDS] cards.
 * Nothing is read from or written to any store: "Pick up again?" is display-only.
 */
object HomeRowBuilder {
    const val MAX_ROWS = 8
    const val MAX_CARDS = 20
    const val MAX_GENRE_ROWS = 2
    /** Because-you-watched + next-in-series rows together. */
    const val MAX_BYW_ROWS = 2
    const val MIN_VOTES_TO_JUDGE = 50
    const val MIN_GENRE_RATING = 5.0
    const val STALE_AFTER_MS = 45L * 24 * 60 * 60 * 1000
    const val STALE_BELOW_PERCENT = 40f

    fun build(inputs: HomeInputs, nowMs: Long): List<HomeRow> {
        val profile = inputs.profile
        val kids = profile.isKids
        fun watched(k: String) = k in inputs.watchedKeys || k.replace(':', '_') in inputs.watchedKeys
        fun hidden(k: String) = k in inputs.hiddenKeys || k.replace(':', '_') in inputs.hiddenKeys
        fun entryAllowed(mediaType: String, id: Int) =
            !kids || inputs.knownMeta[titleKey(mediaType, id)]?.let(ViewerGate::isAllowedForKids) == true
        // strict = recommendation-derived rows: Kids need a KNOWN allowed rating (unrated Animation/Family is not enough).
        fun discovery(items: List<MediaItemMeta>, strict: Boolean = false) = items.filter {
            val k = titleKey(it.mediaType, it.tmdbId)
            (if (strict) ViewerGate.isAllowedStrict(it, profile) else ViewerGate.isAllowed(it, profile)) && !watched(k) && !hidden(k)
        }

        val (stale, fresh) = admitEntries(inputs.continueWatching, profile) { inputs.knownMeta[titleKey(it.mediaType, it.tmdbId)] }
            .partition { nowMs - it.updatedAtMs > STALE_AFTER_MS && it.progressPercent < STALE_BELOW_PERCENT }

        val candidates = ArrayList<HomeRow>()
        candidates += HomeRow(HomeRowKind.CONTINUE_WATCHING, "continue_watching", entries = fresh)
        candidates += HomeRow(
            HomeRowKind.NEW_EPISODES, "new_episodes",
            metas = inputs.newEpisodes.filter { ViewerGate.isAllowedStrict(it, profile) && !hidden(titleKey(it.mediaType, it.tmdbId)) }
        )
        candidates += HomeRow(HomeRowKind.PICK_UP_AGAIN, "pick_up_again", metas = stale.map { it.toMeta() })
        inputs.becauseYouWatched.forEach {
            candidates += HomeRow(HomeRowKind.BECAUSE_YOU_WATCHED, "byw_${it.seedKey}", it.seedTitle, metas = discovery(it.items, strict = true))
        }
        candidates += HomeRow(
            HomeRowKind.MY_LIST, "my_library",
            watchlist = inputs.watchlist.filter { !it.posterPath.isNullOrBlank() && entryAllowed(it.mediaType, it.tmdbId) }
        )
        if (kids) {
            inputs.kidsDecks.forEach { candidates += it.toRow(::discovery) }
        }
        candidates += HomeRow(HomeRowKind.ARABIC_PICKS, "arabic_picks", metas = discovery(inputs.arabicPicks))
        candidates += HomeRow(HomeRowKind.TRENDING_MOVIES, "trending_movies", metas = discovery(inputs.trendingMovies))
        candidates += HomeRow(HomeRowKind.TRENDING_SHOWS, "trending_shows", metas = discovery(inputs.trendingShows))
        val genreRows = if (kids) emptyList() else inputs.genreDecks.map { it.toRow(::discovery) }

        val seen = HashSet<String>()
        val out = ArrayList<HomeRow>()
        var genresKept = 0
        var bywKept = 0
        for (row in (candidates + genreRows).sortedBy { homeRowRank(it.kind, kids) }) {
            if (out.size >= MAX_ROWS) break
            if (row.kind == HomeRowKind.GENRE && !kids && genresKept >= MAX_GENRE_ROWS) continue
            if (row.kind == HomeRowKind.BECAUSE_YOU_WATCHED && bywKept >= MAX_BYW_ROWS) continue
            val kept = dedupe(row, seen)
            if (kept.size == 0) continue
            if (row.kind == HomeRowKind.BECAUSE_YOU_WATCHED) bywKept++
            if (row.kind == HomeRowKind.GENRE && !kids) genresKept++
            out += kept
        }
        return out
    }

    /** Keeps only titles not claimed by a higher-priority row, caps at [MAX_CARDS], and claims what it kept. */
    private fun dedupe(row: HomeRow, seen: MutableSet<String>): HomeRow {
        val entries = row.entries.distinctBy { titleKey(it.mediaType, it.tmdbId) }
            .filter { titleKey(it.mediaType, it.tmdbId) !in seen }.take(MAX_CARDS)
        val list = row.watchlist.distinctBy { titleKey(it.mediaType, it.tmdbId) }
            .filter { titleKey(it.mediaType, it.tmdbId) !in seen }.take(MAX_CARDS)
        val metas = row.metas.filter { it.hasPoster() }.distinctBy { titleKey(it.mediaType, it.tmdbId) }
            .filter { titleKey(it.mediaType, it.tmdbId) !in seen }.take(rowMetaCap(row.kind))
        entries.forEach { seen += titleKey(it.mediaType, it.tmdbId) }
        list.forEach { seen += titleKey(it.mediaType, it.tmdbId) }
        metas.take(MAX_CARDS).forEach { seen += titleKey(it.mediaType, it.tmdbId) } // claim only the visible first page
        return row.copy(entries = entries, watchlist = list, metas = metas)
    }

    private fun DeckInput.toRow(filter: (List<MediaItemMeta>) -> List<MediaItemMeta>) =
        HomeRow(HomeRowKind.GENRE, deckKey, label, metas = filter(items).filterNot(::isPoorlyRated))

    private fun WatchProgressEntry.toMeta() = MediaItemMeta(
        tmdbId = tmdbId, imdbId = imdbId, mediaType = mediaType, title = title,
        posterPath = posterPath, backdropPath = backdropPath
    )

    /**
     * Genres the profile actually watches: counts genre names over [history] (best first, ties by name) and maps
     * them to deck ids through [curated] (name -> TMDB genre id). Names outside [curated] are ignored.
     */
    fun topHistoryGenres(history: List<MediaItemMeta>, curated: Map<String, Int>, max: Int = MAX_GENRE_ROWS): List<Pair<Int, String>> =
        history.flatMap { it.genres.map(GenreNames::canonical).distinct() }
            .filter { it in curated }
            .groupingBy { it }.eachCount()
            .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(max).map { curated.getValue(it.key) to it.key }
}
