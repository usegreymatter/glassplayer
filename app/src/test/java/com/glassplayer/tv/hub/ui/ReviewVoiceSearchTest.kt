package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.parseGenreBrowse
import com.glassplayer.tv.hub.voice.LocalVoiceCommand
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewVoiceSearchTest {

    private fun route(transcript: String, openAiUsable: Boolean) = planTranscriptRoute(
        transcript = transcript,
        hasLivePlayer = false,
        isInPlayer = false,
        isOnSearchScreen = false,
        openAiUsable = openAiUsable
    )

    @Test
    fun aFailedOpenAiKeepsTheCommandOnDevice() {
        assertEquals(TranscriptRoute.SmartBrain, route("find movies like Arrival", openAiUsable = true))
        assertEquals(
            TranscriptRoute.Command(LocalVoiceCommand.SearchQuery("movies like Arrival")),
            route("find movies like Arrival", openAiUsable = false)
        )
        assertEquals(
            TranscriptRoute.Command(LocalVoiceCommand.PlayTitle("Dune")),
            route("play Dune", openAiUsable = false)
        )
    }

    @Test
    fun genreRequestsKeepGenreMediaTypeAndYears() {
        val horror = parseGenreBrowse("horror movies from the 1990s")!!
        assertEquals(27, horror.genreId)
        assertEquals("movie", horror.mediaType)
        assertEquals(1990, horror.minYear)
        assertEquals(1999, horror.maxYear)
        assertEquals("Horror · Movies · 1990s", horror.heading)

        val scifi = parseGenreBrowse("best sci-fi shows since 2020")!!
        assertEquals(10765, scifi.genreId)
        assertEquals("tv", scifi.mediaType)
        assertEquals(2020, scifi.minYear)
    }

    @Test
    fun franchisesPeopleAndUnsupportedGenresAreNotGenreBrowses() {
        listOf("Star Wars movies", "Batman movies", "Tom Hanks movies", "horror", "horror shows").forEach {
            assertNull(it, parseGenreBrowse(it))
        }
    }

    @Test
    fun onDeviceVoiceHandsTheWholeGenrePhraseToSearch() {
        listOf(
            "watch horror movies from the 1990s" to "horror movies from the 1990s",
            "show me horror movies from the 90s" to "horror movies from the 90s",
            "comedy shows" to "comedy shows"
        ).forEach { (spoken, query) ->
            assertEquals(
                spoken,
                LocalVoiceCommand.SearchQuery(query),
                LocalVoiceCommandParser.parse(spoken, isInPlayer = false, hasOpenAiKey = false)
            )
        }
    }

    @Test
    fun searchPlanFiltersGenresAndKeepsOneQueryAcrossPages() {
        assertEquals(
            CatalogSearchPlan.Genre(parseGenreBrowse("horror movies from the 1990s")!!),
            planCatalogSearch("horror movies from the 1990s", hasTmdbKey = true)
        )
        // Page one and every later page read this same rewritten query.
        assertEquals(CatalogSearchPlan.Titles("Batman"), planCatalogSearch("Batman movies", hasTmdbKey = true))
        assertEquals(CatalogSearchPlan.Titles("Arrival"), planCatalogSearch("Arrival", hasTmdbKey = true))
        assertEquals(CatalogSearchPlan.Titles("horror"), planCatalogSearch("horror movies", hasTmdbKey = false))
    }
}
