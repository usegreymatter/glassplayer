package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.home.nextInCollection

/**
 * Lazy home-row fetches. Both go through [TmdbClient.getJson], so they share its response cache and
 * single-flight coalescing. No credentials or third-party URLs here.
 */

/**
 * One page of Arabic-original titles: /discover movie + tv with `with_original_language=ar`, interleaved.
 * Never called for Kids viewers (they use kidsDiscover(originalLanguage = "ar"): rating cap + exclusions; the row is
 * also gated by ViewerGate in the builder).
 */
suspend fun TmdbClient.arabicDiscover(page: Int = 1): List<MediaItemMeta> {
    if (!hasApiKey()) return emptyList()
    suspend fun one(type: String): List<MediaItemMeta> {
        val today = todayProvider()
        val params = linkedMapOf(
            "sort_by" to "popularity.desc",
            "include_adult" to "false",
            "with_original_language" to "ar",
            "page" to page.coerceAtLeast(1).toString()
        )
        params[if (type == "tv") "first_air_date.lte" else "release_date.lte"] = today.toString()
        val json = getJson("/discover/$type", params)
        return parseResultsArray(
            json.optJSONArray("results"), defaultMediaType = type,
            excludeAdult = true, excludeUnreleased = true, today = today,
            strict = false // the Arabic row is Arabic on purpose, whatever the UI language
        )
    }
    val movies = runCatching { one("movie") }.getOrDefault(emptyList())
    val shows = runCatching { one("tv") }.getOrDefault(emptyList())
    return buildList {
        for (i in 0 until maxOf(movies.size, shows.size)) {
            movies.getOrNull(i)?.let { add(it) }
            shows.getOrNull(i)?.let { add(it) }
        }
    }
}

/** The finished part plus the next unwatched part of its collection (null when it has none / is no series). */
data class NextInSeries(val finished: MediaItemMeta?, val next: MediaItemMeta)

/** One lightweight summary lookup + one collection lookup (both cached) for a newly finished movie. */
suspend fun TmdbClient.nextInSeriesAfter(movieId: Int, watchedKeys: Set<String>): NextInSeries? {
    val collectionId = runCatching { movieSummary(movieId).collectionId }.getOrNull() ?: return null
    val info = getCollection(collectionId) ?: return null
    val next = nextInCollection(info.parts, watchedKeys, todayProvider().toString()) ?: return null
    return NextInSeries(info.parts.firstOrNull { it.tmdbId == movieId && it.isMovie }, next)
}
