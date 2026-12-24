package com.glassplayer.tv.hub.policy

/**
 * Turns real age-rating labels (per country) into the certification [ViewerGate] understands. Pure.
 *
 * The first country in [COUNTRIES] that has a usable label decides; a later, softer country never overrides it.
 * A blank / "not rated" label is missing. Any other label that is not listed as allowed refuses, and when the
 * deciding country has several labels the strictest one wins.
 */
object RatingMap {
    const val ALLOWED = "PG"
    const val REFUSED = "R"

    private val COUNTRIES = listOf("US", "GB", "CA", "AU")
    private val ALLOWED_LABELS = mapOf(
        "US" to setOf("G", "PG", "TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG"),
        "GB" to setOf("U", "PG"),
        "CA" to setOf("G", "PG", "C", "C8"),
        "AU" to setOf("P", "C", "G", "PG")
    )
    private val MISSING = setOf("", "NR", "UR", "NOT RATED", "UNRATED")

    /** [labelsByCountry] is keyed by ISO 3166-1 code. Returns [ALLOWED], [REFUSED], or null for "no rating". */
    fun certification(labelsByCountry: Map<String, List<String>>): String? {
        for (country in COUNTRIES) {
            val usable = labelsByCountry[country].orEmpty()
                .map { it.trim().uppercase() }
                .filterNot { it in MISSING }
            if (usable.isEmpty()) continue
            val allowed = ALLOWED_LABELS.getValue(country)
            return if (usable.all { it in allowed }) ALLOWED else REFUSED
        }
        return null
    }
}
