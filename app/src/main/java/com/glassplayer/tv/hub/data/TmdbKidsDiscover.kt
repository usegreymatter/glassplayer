package com.glassplayer.tv.hub.data

/**
 * Kids catalog via /discover with a rating cap, because /trending has no rating filter.
 * Goes through [TmdbClient.getJson], so it shares the response cache and single-flight request coalescing.
 */

/** Cap sent as `certification.lte` for kids movies; also stamped on the results (they are server-verified <= PG). */
const val KIDS_CAP_CERTIFICATION = "PG"

/** TMDB TV genres: 10762 Kids, 10751 Family. TV has no certification filter we can rely on, so genres + exclusions. */
const val KIDS_TV_GENRES = "10762|10751"
private const val KIDS_EXCLUDED_GENRES = "27,53,80,10752,10768" // Horror, Thriller, Crime, War, War & Politics

/**
 * Set to e.g. "TV-PG" once a live probe shows /discover/tv honours `certification.lte` for US; null = genre filters only.
 * Unrated TV results are admitted by ViewerGate only when they carry a Kids/Family/Animation genre.
 */
var kidsTvCertificationCap: String? = null

/**
 * One page of kid-safe titles. [mediaType] is "movie", "tv" or "all" (movie + tv interleaved).
 * [genres] is a TMDB `with_genres` expression ("10751", "10762|10751"); null = no genre restriction.
 */
suspend fun TmdbClient.kidsDiscover(
    mediaType: String,
    page: Int = 1,
    genres: String? = null,
    originalLanguage: String? = null,
    /** Sort and filter parameters (Browse). The safety parameters below always win over these. */
    extra: Map<String, String> = emptyMap()
): List<MediaItemMeta> {
    if (!hasApiKey()) return emptyList()
    if (mediaType.equals("all", ignoreCase = true)) {
        val movies = kidsDiscover("movie", page, genres, originalLanguage, extra)
        val shows = kidsDiscover("tv", page, genres, originalLanguage, extra)
        return buildList {
            for (i in 0 until maxOf(movies.size, shows.size)) {
                movies.getOrNull(i)?.let { add(it) }
                shows.getOrNull(i)?.let { add(it) }
            }
        }
    }
    val isTv = mediaType.equals("tv", ignoreCase = true)
    val type = if (isTv) "tv" else "movie"
    val today = todayProvider()
    val params = linkedMapOf(
        "sort_by" to "popularity.desc",
        "page" to page.coerceAtLeast(1).toString()
    )
    params.putAll(extra)
    params["include_adult"] = "false"
    params["without_genres"] = KIDS_EXCLUDED_GENRES
    (genres ?: KIDS_TV_GENRES.takeIf { isTv })?.let { params["with_genres"] = it } // kids TV is never unfiltered
    originalLanguage?.takeIf { it.isNotBlank() }?.let { params["with_original_language"] = it }
    if (isTv) {
        params["first_air_date.lte"] = today.toString()
        kidsTvCertificationCap?.let {
            params["certification_country"] = "US"
            params["certification.lte"] = it
        }
    } else {
        params["release_date.lte"] = today.toString()
        params["certification_country"] = "US"
        params["certification.lte"] = KIDS_CAP_CERTIFICATION
    }
    val json = getJson("/discover/$type", params)
    val items = parseResultsArray(
        json.optJSONArray("results"),
        defaultMediaType = type,
        excludeAdult = true,
        excludeUnreleased = true,
        today = today,
        strict = originalLanguage != "ar" // the Kids Arabic row is Arabic on purpose
    )
    return if (isTv) items else items.map { it.copy(certification = KIDS_CAP_CERTIFICATION) }
}

/** One genre deck for the home screen: the capped kids catalog for kids profiles, the normal genre discover otherwise. */
suspend fun TmdbClient.homeGenreDeck(genreId: Int, page: Int, kids: Boolean): List<MediaItemMeta> =
    if (kids) kidsDiscover("movie", page, genreId.toString())
    else discoverByGenre(mediaType = "movie", genreId = genreId, page = page)
