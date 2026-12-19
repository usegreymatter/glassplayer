package com.glassplayer.tv.hub.browse

import com.glassplayer.tv.hub.data.BrowseQuery
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import java.time.LocalDate

/** One thing the Browse tab can be opened on. Pure: no Android or UI types. */
sealed interface BrowseTile {
    val kind: String
    val value: String
    val id: String get() = "${kind}_$value"

    /** [genreId] is the TMDB movie genre id (or the Kids TV genre). */
    data class Genre(val genreId: Int) : BrowseTile {
        override val kind get() = "genre"
        override val value get() = genreId.toString()
    }

    data object Arabic : BrowseTile {
        override val kind = "genre"
        override val value = "arabic"
    }

    data class Decade(val startYear: Int) : BrowseTile {
        override val kind get() = "decade"
        override val value get() = startYear.toString()
    }

    data class Mood(val vibe: TmdbClient.DiscoveryVibe) : BrowseTile {
        override val kind get() = "mood"
        override val value get() = vibe.name
    }

    data class Service(val provider: StreamingProvider) : BrowseTile {
        override val kind get() = "service"
        override val value get() = provider.name
    }
}

enum class BrowseSort { POPULAR, TOP_RATED, NEWEST }

enum class BrowseRowKind { GENRES, DECADES, MOODS, SERVICES }

data class BrowseRow(val kind: BrowseRowKind, val tiles: List<BrowseTile>)

/** Which tiles exist for whom. Names come from the TMDB genre catalog, never from a list here. */
object BrowseCatalog {
    const val KIDS_TV_GENRE = 10762
    private const val FAMILY_GENRE = 10751

    /** Drama, Comedy, Thriller, Sci-Fi, Action, Documentary, Animation, Horror, Romance, Crime. */
    val ADULT_GENRE_IDS = listOf(18, 35, 53, 878, 28, 99, 16, 27, 10749, 80)

    /** Animation, Family, Adventure, Comedy, Kids TV. */
    val KIDS_GENRE_IDS = listOf(16, FAMILY_GENRE, 12, 35, KIDS_TV_GENRE)

    private val DECADE_STARTS = (1980..2020 step 10).toList()

    /** TMDB has no TV genre for Horror, Thriller or Romance. */
    private val MOVIE_ONLY_GENRES = setOf(27, 53, 10749)

    fun rows(kids: Boolean): List<BrowseRow> {
        if (kids) return listOf(BrowseRow(BrowseRowKind.GENRES, KIDS_GENRE_IDS.map { BrowseTile.Genre(it) }))
        return listOf(
            BrowseRow(BrowseRowKind.GENRES, ADULT_GENRE_IDS.map { BrowseTile.Genre(it) } + BrowseTile.Arabic),
            BrowseRow(BrowseRowKind.DECADES, DECADE_STARTS.map { BrowseTile.Decade(it) }),
            BrowseRow(BrowseRowKind.MOODS, TmdbClient.DiscoveryVibe.entries.map { BrowseTile.Mood(it) }),
            BrowseRow(
                BrowseRowKind.SERVICES,
                StreamingProvider.entries.filter { it != StreamingProvider.ALL }.map { BrowseTile.Service(it) }
            )
        )
    }

    fun allows(tile: BrowseTile, kids: Boolean): Boolean =
        !kids || (tile is BrowseTile.Genre && tile.genreId in KIDS_GENRE_IDS)

    /** The Movies / TV choices the tile can actually answer, default first. */
    fun mediaTypes(tile: BrowseTile): List<String> = when {
        tile is BrowseTile.Genre && tile.genreId == KIDS_TV_GENRE -> listOf("tv")
        tile is BrowseTile.Genre && tile.genreId in MOVIE_ONLY_GENRES -> listOf("movie")
        // TV episodes have no runtime filter worth the name.
        tile is BrowseTile.Mood && tile.vibe.maxRuntimeMin != null -> listOf("movie")
        else -> listOf("movie", "tv")
    }

    fun defaultSort(tile: BrowseTile): BrowseSort =
        if (tile is BrowseTile.Mood && tile.vibe.sortBy == "vote_average.desc") BrowseSort.TOP_RATED else BrowseSort.POPULAR

    private fun tvGenreId(movieGenreId: Int): Int =
        TmdbClient.genreIdForName(TmdbClient.GENRE_ID_TO_NAME[movieGenreId], "tv") ?: movieGenreId

    /** `with_genres` for a Kids tile. Kids TV shows must also carry the Kids genre, since TV has no rating cap. */
    internal fun kidsGenres(genreId: Int, mediaType: String): String = when {
        mediaType != "tv" || genreId == KIDS_TV_GENRE || genreId == FAMILY_GENRE -> genreId.toString()
        else -> "${tvGenreId(genreId)},$KIDS_TV_GENRE"
    }

    internal fun genreParam(genreId: Int, mediaType: String): String =
        (if (mediaType == "tv") tvGenreId(genreId) else genreId).toString()
}

/**
 * THE tile -> TMDB discover mapping. Returns null when the tile may not be shown to this viewer (Kids) or has no
 * such media type, so an adult tile can never reach the network for a Kids profile.
 */
fun browseQuery(
    tile: BrowseTile,
    mediaType: String,
    sort: BrowseSort,
    page: Int,
    today: LocalDate,
    watchRegion: String,
    kids: Boolean
): BrowseQuery? {
    if (!BrowseCatalog.allows(tile, kids) || mediaType !in BrowseCatalog.mediaTypes(tile)) return null
    val dateKey = if (mediaType == "tv") "first_air_date" else "primary_release_date"
    val params = linkedMapOf("page" to page.coerceAtLeast(1).toString())
    when (sort) {
        BrowseSort.POPULAR -> params["sort_by"] = "popularity.desc"
        BrowseSort.TOP_RATED -> {
            params["sort_by"] = "vote_average.desc"
            params["vote_count.gte"] = "200"
        }
        BrowseSort.NEWEST -> {
            params["sort_by"] = "$dateKey.desc"
            params["vote_count.gte"] = "10"
        }
    }
    if (kids) {
        // Rating cap, exclusions and release date are added by the Kids discover itself.
        val genreId = (tile as BrowseTile.Genre).genreId
        return BrowseQuery(mediaType, params, kidsGenres = BrowseCatalog.kidsGenres(genreId, mediaType))
    }
    params["include_adult"] = "false"
    params[if (mediaType == "tv") "first_air_date.lte" else "release_date.lte"] = today.toString()
    var strictTitles = true
    when (tile) {
        is BrowseTile.Genre -> params["with_genres"] = BrowseCatalog.genreParam(tile.genreId, mediaType)
        BrowseTile.Arabic -> {
            params["with_original_language"] = "ar"
            strictTitles = false // the row is Arabic on purpose
            // Arabic titles collect far fewer votes.
            if (sort == BrowseSort.TOP_RATED) params["vote_count.gte"] = "20"
            if (sort == BrowseSort.NEWEST) params["vote_count.gte"] = "1"
        }
        is BrowseTile.Decade -> {
            params["$dateKey.gte"] = "${tile.startYear}-01-01"
            val end = "${tile.startYear + 9}-12-31"
            params["$dateKey.lte"] = minOf(end, today.toString())
        }
        is BrowseTile.Mood -> {
            val vibe = tile.vibe
            params["vote_average.gte"] = vibe.minRating.toString()
            params["vote_count.gte"] = vibe.minVotes.toString()
            vibe.maxVotes?.let { params["vote_count.lte"] = it.toString() }
            if (mediaType == "movie") vibe.maxRuntimeMin?.let { params["with_runtime.lte"] = it.toString() }
            (if (mediaType == "tv") vibe.tvGenres else vibe.movieGenres)?.let { params["with_genres"] = it }
        }
        is BrowseTile.Service -> {
            tile.provider.tmdbProviderId?.let { params["with_watch_providers"] = it.toString() }
            params["watch_region"] = watchRegion.uppercase()
        }
    }
    return BrowseQuery(mediaType, params, strictTitles = strictTitles)
}
