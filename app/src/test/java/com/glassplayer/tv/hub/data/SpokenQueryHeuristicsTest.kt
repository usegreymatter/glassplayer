package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.voice.LocalVoiceCommand
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenQueryHeuristicsTest {

    private fun parse(raw: String) = TmdbClient.parsePersonQuery(raw, currentYear = 2026)

    @Test
    fun franchiseAndGenrePhrasesAreNotPeople() {
        val cases = listOf(
            "Harry Potter movies" to "Harry Potter",
            "Batman movies" to "Batman",
            "horror movies" to "horror",
            "show me all the Batman movies" to "Batman",
            "what are the best Star Wars movies" to "Star Wars",
            "sci-fi shows" to "sci-fi",
            "Spider-Man films" to "Spider-Man",
            "The Lord of the Rings movies" to "Lord of the Rings",
            "new Korean thriller movies" to "Korean thriller",
            "Marvel movies" to "Marvel"
        )
        for ((raw, title) in cases) {
            val parsed = parse(raw)
            assertFalse(raw, parsed.isExplicitPersonIntent)
            assertEquals(raw, title, parsed.titleSearchQuery)
            assertEquals(raw, "", parsed.personName)
        }
    }

    @Test
    fun realPeopleStillMatch() {
        val cases = listOf(
            "Tom Hanks movies" to "Tom Hanks",
            "Show me Tom Hanks movies" to "Tom Hanks",
            "new Tom Hanks movies" to "Tom Hanks",
            "Tom Hanks best movies" to "Tom Hanks",
            "Zendaya movies" to "Zendaya",
            "Jack Black films" to "Jack Black",
            "Emma Stone's movies" to "Emma Stone"
        )
        for ((raw, name) in cases) {
            val parsed = parse(raw)
            assertTrue(raw, parsed.isExplicitPersonIntent)
            assertEquals(raw, name, parsed.personName)
            assertNull(raw, parsed.titleSearchQuery)
        }
    }

    @Test
    fun parsesDecadesAndEras() {
        data class Case(val raw: String, val min: Int, val max: Int, val label: String)
        val cases = listOf(
            Case("Tom Hanks movies from the 90s", 1990, 1999, "1990s"),
            Case("Tom Hanks movies from the '90s", 1990, 1999, "1990s"),
            Case("Tom Hanks movies from the nineties", 1990, 1999, "1990s"),
            Case("Tom Hanks movies from the 1990s", 1990, 1999, "1990s"),
            Case("90s Tom Hanks movies", 1990, 1999, "1990s"),
            Case("Tom Hanks movies in the 2000s", 2000, 2009, "2000s"),
            Case("Tom Hanks movies from the early 2000s", 2000, 2003, "Early 2000s"),
            Case("Tom Hanks movies from the late 80s", 1987, 1989, "Late 1980s"),
            Case("Tom Hanks movies from the mid-90s", 1994, 1996, "Mid 1990s")
        )
        for (case in cases) {
            val parsed = parse(case.raw)
            assertEquals(case.raw, "Tom Hanks", parsed.personName)
            assertEquals(case.raw, case.min, parsed.minYear)
            assertEquals(case.raw, case.max, parsed.maxYear)
            assertEquals(case.raw, case.label, parsed.timeframeLabel)
        }
    }

    @Test
    fun decadeParsingLeavesTitlesAndPlainYearsAlone() {
        assertNull(parse("That 70s Show").minYear)
        assertNull(parse("Apollo 13").minYear)
        val year = parse("Tom Hanks movies from 1995")
        assertEquals(1995, year.minYear)
    }

    @Test
    fun freeTierPlayOfAGenreBrowsesInsteadOfPlaying() {
        assertEquals(
            LocalVoiceCommand.SearchQuery("horror movies"),
            LocalVoiceCommandParser.parse("watch horror movies", isInPlayer = false, hasOpenAiKey = false)
        )
    }
}
