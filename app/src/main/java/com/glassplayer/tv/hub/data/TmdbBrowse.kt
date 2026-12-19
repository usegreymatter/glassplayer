package com.glassplayer.tv.hub.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One `/discover` page for the Browse tab. [params] are the discover parameters; a non-null [kidsGenres] sends the
 * query through [kidsDiscover], which adds the rating cap and exclusions on top.
 */
data class BrowseQuery(
    val mediaType: String,
    val params: Map<String, String>,
    val kidsGenres: String? = null,
    val strictTitles: Boolean = true
)

/** Runs [query] through [TmdbClient.getJson], so it shares the response cache with every other discover call. */
suspend fun TmdbClient.browse(query: BrowseQuery): List<MediaItemMeta> = withContext(Dispatchers.IO) {
    if (!hasApiKey()) return@withContext emptyList()
    val kidsGenres = query.kidsGenres
    if (kidsGenres != null) {
        val page = query.params["page"]?.toIntOrNull() ?: 1
        return@withContext kidsDiscover(query.mediaType, page, kidsGenres, extra = query.params)
    }
    val json = getJson("/discover/${query.mediaType}", query.params)
    parseResultsArray(
        json.optJSONArray("results"),
        defaultMediaType = query.mediaType,
        excludeAdult = true,
        excludeUnreleased = true,
        strict = query.strictTitles
    )
}
