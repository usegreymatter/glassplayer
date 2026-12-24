package com.glassplayer.tv.hub.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RatingMapTest {

    private fun one(country: String, vararg labels: String) =
        RatingMap.certification(mapOf(country to labels.toList()))

    @Test
    fun `listed labels are allowed per country`() {
        val allowed = mapOf(
            "US" to listOf("G", "PG", "TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG"),
            "GB" to listOf("U", "PG"),
            "CA" to listOf("G", "PG", "C", "C8"),
            "AU" to listOf("P", "C", "G", "PG")
        )
        for ((country, labels) in allowed) {
            for (label in labels) assertEquals("$country $label", "PG", one(country, label))
        }
    }

    @Test
    fun `every other label is refused`() {
        val refused = mapOf(
            "US" to listOf("PG-13", "R", "NC-17", "TV-14", "TV-MA", "U", "N/A", "0", "SOMETHING"),
            "GB" to listOf("12", "12A", "15", "18", "R18", "G"),
            "CA" to listOf("8+", "14+", "14A", "18+", "18A", "R", "A"),
            "AU" to listOf("M", "MA15+", "MA 15+", "R18+", "X18+", "RC", "U")
        )
        for ((country, labels) in refused) {
            for (label in labels) assertEquals("$country $label", "R", one(country, label))
        }
    }

    @Test
    fun `missing labels fall through to the next country`() {
        for (blank in listOf("", "  ", "NR", "ur", "Not Rated", "Unrated")) {
            assertEquals(blank, "PG", RatingMap.certification(mapOf("US" to listOf(blank), "GB" to listOf("U"))))
            assertNull(blank, one("US", blank))
        }
        assertNull(RatingMap.certification(emptyMap()))
        assertNull(one("DE", "0"))
    }

    @Test
    fun `the first country with a usable label decides`() {
        assertEquals("R", RatingMap.certification(mapOf("GB" to listOf("U"), "US" to listOf("R"))))
        assertEquals("R", RatingMap.certification(mapOf("CA" to listOf("G"), "GB" to listOf("15"))))
        assertEquals("PG", RatingMap.certification(mapOf("US" to listOf("G"), "GB" to listOf("18"))))
        assertEquals("R", RatingMap.certification(mapOf("AU" to listOf("M"))))
    }

    @Test
    fun `the strictest of several releases decides`() {
        assertEquals("R", one("US", "PG", "", "R"))
        assertEquals("R", one("US", "R", "G"))
        assertEquals("PG", one("US", "", "G", "PG"))
    }
}
