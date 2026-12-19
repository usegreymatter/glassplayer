package com.glassplayer.tv.hub.data

import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One TMDB `/movie/{id}/release_dates` entry. */
data class ReleaseDate(val country: String, val type: Int, val date: LocalDate)

/** The single "In Theaters" policy: a recent theatrical release with no home release out yet. */
object TheatricalWindow {
    private const val WINDOW_DAYS = 120L
    private const val THEATRICAL = 3
    private val HOME = setOf(4, 5, 6) // digital, physical, TV

    /**
     * Home and theatrical dates are each looked up in [region], falling back to US, then to any country.
     * Missing data and TV shows are never "in theaters".
     */
    fun isInTheaters(
        releaseDates: List<ReleaseDate>,
        today: LocalDate,
        region: String = "US",
        isTv: Boolean = false
    ): Boolean {
        if (isTv) return false
        fun lookup(types: Set<Int>): List<ReleaseDate> {
            val ofType = releaseDates.filter { it.type in types }
            fun of(country: String) = ofType.filter { it.country.equals(country, ignoreCase = true) }
            return of(region).ifEmpty { of("US") }.ifEmpty { ofType }
        }
        if (lookup(HOME).any { !it.date.isAfter(today) }) return false
        // Earliest date, so a re-release of an old film does not count as new.
        val premiere = lookup(setOf(THEATRICAL)).minOfOrNull { it.date } ?: return false
        return ChronoUnit.DAYS.between(premiere, today) in 0..WINDOW_DAYS
    }

    /** Reads the `release_dates` object appended to a movie details response. */
    fun parse(releaseDates: JSONObject?): List<ReleaseDate> {
        val countries = releaseDates?.optJSONArray("results") ?: return emptyList()
        return buildList {
            for (i in 0 until countries.length()) {
                val country = countries.optJSONObject(i) ?: continue
                val entries = country.optJSONArray("release_dates") ?: continue
                for (j in 0 until entries.length()) {
                    val entry = entries.optJSONObject(j) ?: continue
                    // "2026-11-20T00:00:00.000Z" -> calendar day
                    val date = runCatching { LocalDate.parse(entry.optString("release_date").take(10)) }.getOrNull() ?: continue
                    add(ReleaseDate(country.optString("iso_3166_1"), entry.optInt("type"), date))
                }
            }
        }
    }
}
