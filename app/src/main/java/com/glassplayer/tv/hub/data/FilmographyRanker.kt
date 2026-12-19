package com.glassplayer.tv.hub.data

import org.json.JSONObject

/** One `combined_credits` entry. A null [episodeCount] / [castOrder] means unknown or crew: a full role. */
internal data class FilmCredit(
    val meta: MediaItemMeta,
    val popularity: Double,
    val voteCount: Int,
    val episodeCount: Int? = null,
    val castOrder: Int? = null
)

internal fun filmCreditOf(obj: JSONObject, meta: MediaItemMeta, isCrew: Boolean) = FilmCredit(
    meta = meta,
    popularity = obj.optDouble("popularity", 0.0).let { if (it.isNaN()) 0.0 else it },
    voteCount = obj.optInt("vote_count", 0),
    episodeCount = if (!isCrew && meta.isTv) obj.optInt("episode_count", 0).takeIf { it > 0 } else null,
    castOrder = if (!isCrew && !meta.isTv && obj.has("order")) obj.optInt("order") else null
)

/**
 * Orders a person's credits by `role weight x popularity`, one per title. One-off TV guest or voice spots go after
 * everything else however popular the show is.
 */
internal object FilmographyRanker {
    private const val SERIES_REGULAR_EPISODES = 5
    private const val ONE_OFF_EPISODES = 2
    private const val LEAD_CAST_ORDER = 5

    private const val FULL = 1.0
    private const val MINOR_FILM = 0.5
    private const val RECURRING = 0.4
    private const val ONE_OFF = 0.15

    private class Ranked(val credit: FilmCredit, val weight: Double)

    fun rank(credits: List<FilmCredit>): List<MediaItemMeta> =
        credits.groupBy { "${it.meta.mediaType}:${it.meta.tmdbId}" }
            .values
            .map { roles ->
                val best = roles.maxWith(compareBy<FilmCredit> { it.popularity }.thenBy { it.voteCount })
                Ranked(best, weightOf(roles))
            }
            .sortedWith(
                compareBy<Ranked> { it.weight == ONE_OFF }
                    .thenByDescending { it.weight * it.credit.popularity }
                    .thenByDescending { it.credit.meta.rating }
                    .thenByDescending { it.credit.voteCount }
            )
            .map { it.credit.meta }

    /** [roles] are all of one title: TMDB lists a show once per character, so their episodes add up. */
    private fun weightOf(roles: List<FilmCredit>): Double {
        if (roles.first().meta.isTv) {
            if (roles.any { it.episodeCount == null }) return FULL
            val episodes = roles.sumOf { it.episodeCount ?: 0 }
            return when {
                episodes >= SERIES_REGULAR_EPISODES -> FULL
                episodes <= ONE_OFF_EPISODES -> ONE_OFF
                else -> RECURRING
            }
        }
        val leads = roles.any { role -> role.castOrder.let { it == null || it <= LEAD_CAST_ORDER } }
        return if (leads) FULL else MINOR_FILM
    }
}
