package com.glassplayer.tv.hub.data

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

data class PersonFilmographyResult(
    val personId: Int,
    val personName: String,
    val knownForDepartment: String,
    val credits: List<MediaItemMeta>,
    /** Films / shows this person has in the asked timeframe, counted before any type or size limit. */
    val filmCount: Int = 0,
    val showCount: Int = 0,
    val profilePath: String? = null
)

/** Most titles of one type a person's filmography returns. */
internal const val PERSON_CREDITS_LIMIT = 120

internal data class PersonCredits(val credits: List<MediaItemMeta>, val filmCount: Int, val showCount: Int)

private data class RankedCredit(val meta: MediaItemMeta, val popularity: Double, val voteCount: Int)

/**
 * Ranks a TMDB `combined_credits` payload. Invariant: every filter (self/talk show, Kids, type, timeframe)
 * runs BEFORE the size limit, and the limit counts per media type. A person with many popular TV credits
 * can therefore never push their films out of the list, whichever tab the screen then shows.
 */
internal fun rankPersonCredits(
    creditsJson: JSONObject,
    kidsMode: Boolean,
    directorIntent: Boolean,
    includeDirectorCrew: Boolean,
    today: LocalDate,
    limit: Int,
    mediaTypeFilter: String?,
    minYear: Int?,
    maxYear: Int?,
    parse: (JSONObject, String) -> MediaItemMeta?
): PersonCredits {
    val filtered = LinkedHashMap<String, RankedCredit>()
    val fallbackAll = LinkedHashMap<String, RankedCredit>()

    fun LinkedHashMap<String, RankedCredit>.putIfBetter(key: String, ranked: RankedCredit) {
        val existing = this[key]
        if (existing == null || ranked.popularity > existing.popularity ||
            (ranked.popularity == existing.popularity && ranked.voteCount > existing.voteCount)
        ) {
            this[key] = ranked
        }
    }

    fun absorb(arr: JSONArray?, requireDirector: Boolean) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (kidsMode && obj.optBoolean("adult", false)) continue
            if (requireDirector && !obj.optString("job").equals("Director", ignoreCase = true)) continue
            val mediaType = obj.optString("media_type").lowercase()
            if (mediaType != "movie" && mediaType != "tv") continue
            val rawDate = obj.optString(if (mediaType == "tv") "first_air_date" else "release_date")
            if (!TmdbClient.isReleasedYet(rawDate, today = today)) continue
            val meta = parse(obj, mediaType) ?: continue
            if (meta.tmdbId <= 0) continue

            val key = "${meta.mediaType}:${meta.tmdbId}"
            val popularity = obj.optDouble("popularity", 0.0).let { if (it.isNaN()) 0.0 else it }
            val ranked = RankedCredit(meta, popularity, obj.optInt("vote_count", 0))
            fallbackAll.putIfBetter(key, ranked)
            if (requireDirector || !TmdbClient.isSelfOrTalkShowCredit(obj, mediaType)) {
                filtered.putIfBetter(key, ranked)
            }
        }
    }

    if (directorIntent) {
        absorb(creditsJson.optJSONArray("crew"), requireDirector = true)
        if (fallbackAll.isEmpty()) absorb(creditsJson.optJSONArray("cast"), requireDirector = false)
    } else {
        absorb(creditsJson.optJSONArray("cast"), requireDirector = false)
        if (includeDirectorCrew) absorb(creditsJson.optJSONArray("crew"), requireDirector = true)
    }

    val pool = (if (filtered.isNotEmpty()) filtered else fallbackAll).values
    val hasTimeframe = minYear != null || maxYear != null
    val inTimeframe = pool.filter { credit ->
        if (!hasTimeframe) return@filter true
        val year = credit.meta.year ?: return@filter false
        (minYear == null || year >= minYear) && (maxYear == null || year <= maxYear)
    }
    var films = 0
    var shows = 0
    val credits = inTimeframe
        .filter { mediaTypeFilter == null || it.meta.mediaType == mediaTypeFilter }
        .sortedWith(
            compareByDescending<RankedCredit> { it.popularity }
                .thenByDescending { it.meta.rating }
                .thenByDescending { it.voteCount }
        )
        // One popularity order for the "All" tab, with each type capped on its own.
        .filter { if (it.meta.isTv) ++shows <= limit else ++films <= limit }
        .map { it.meta }

    return PersonCredits(
        credits = credits,
        filmCount = inTimeframe.count { !it.meta.isTv },
        showCount = inTimeframe.count { it.meta.isTv }
    )
}
