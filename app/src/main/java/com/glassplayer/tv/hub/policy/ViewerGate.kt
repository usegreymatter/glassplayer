package com.glassplayer.tv.hub.policy

import com.glassplayer.tv.hub.data.GenreNames
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile

/**
 * The ONE age-gate for catalog items. Pure (no Android, no UI types) so home rows today and search / voice /
 * detail / phone later all ask the same question: "may this viewer see this title?".
 *
 * Adult profiles: always allowed (rows are never thinned for them).
 * Kids profiles (fail-closed):
 *  - rated G / PG (movies) or TV-Y / TV-Y7 / TV-Y7-FV / TV-G / TV-PG (TV) -> allowed,
 *  - any other rating (PG-13, R, NC-17, TV-14, TV-MA, ...) -> hidden,
 *  - unrated / unknown rating -> hidden, unless the title is Animation, Family or Kids,
 *  - Horror / Thriller / Crime / War titles -> hidden whatever the rating says.
 *
 * [MediaItemMeta.certification] holds the real rating when known, or the cap ("PG") for results that the server
 * already filtered with `certification.lte` (see TmdbKidsDiscover).
 */
object ViewerGate {
    private val KIDS_ALLOWED_RATINGS = setOf("G", "PG", "TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG")
    private val KIDS_FRIENDLY_GENRES = setOf("animation", "family", "kids")
    private val KIDS_BLOCKED_GENRES = setOf("horror", "thriller", "crime", "war", "war & politics")
    private val UNRATED_MARKERS = setOf("", "NR", "UR", "NOT RATED", "UNRATED", "N/A", "NULL", "0")

    fun isAllowed(item: MediaItemMeta, profile: UserProfile): Boolean =
        !profile.isKids || isAllowedForKids(item)

    fun isAllowedForKids(item: MediaItemMeta): Boolean {
        val genres = item.genres.map { GenreNames.canonical(it).trim().lowercase() } // names may be localized
        if (genres.any { it in KIDS_BLOCKED_GENRES }) return false
        val rating = item.certification?.trim()?.uppercase().orEmpty()
        if (rating in UNRATED_MARKERS) return genres.any { it in KIDS_FRIENDLY_GENRES }
        return rating in KIDS_ALLOWED_RATINGS
    }

    /**
     * Strict mode for recommendation-derived rows (Because you watched, Next in series, New episodes): recommendations
     * are not rating-filtered by the server, so Kids need a KNOWN allowed rating (a real one, or the cap stamped by the
     * PG-capped kids discover). Unrated Animation / Family is NOT enough here. Adults: always allowed.
     */
    fun isAllowedStrict(item: MediaItemMeta, profile: UserProfile): Boolean =
        !profile.isKids || isAllowedForKidsStrict(item)

    fun isAllowedForKidsStrict(item: MediaItemMeta): Boolean {
        val rating = item.certification?.trim()?.uppercase().orEmpty()
        return rating !in UNRATED_MARKERS && isAllowedForKids(item)
    }
}

/** Free-function form requested by the home/search/voice call sites: `isAllowedForViewer(item, profile)`. */
fun isAllowedForViewer(item: MediaItemMeta, profile: UserProfile): Boolean = ViewerGate.isAllowed(item, profile)
