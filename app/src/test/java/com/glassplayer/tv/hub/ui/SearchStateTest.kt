package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.PersonFilmographyResult
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.voice.VoiceSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchStateTest {

    private val person = PersonFilmographyResult(
        personId = 7, personName = "Jane Doe", knownForDepartment = "Acting", credits = emptyList(),
        filmCount = 30, showCount = 60, profilePath = "/jane.jpg"
    )

    private fun summary(query: String) = personSummaryOf(person, TmdbClient.parsePersonQuery(query))

    @Test
    fun summaryCarriesNamePhotoCountsAndRequestedTab() {
        val movies = summary("movies with Jane Doe")
        assertEquals("Jane Doe", movies.name)
        assertEquals("https://image.tmdb.org/t/p/w185/jane.jpg", movies.photoUrl)
        assertEquals(30, movies.films)
        assertEquals(60, movies.shows)
        assertEquals("movie", movies.requestedType)
        assertEquals("tv", summary("shows with Jane Doe").requestedType)
        assertNull(summary("Jane Doe").requestedType)
    }

    @Test
    fun aPersonAnswerSelectsTheAskedTabAndAnyOtherAnswerDropsTheSummary() {
        val asked = HubSearchUiState(selectedType = "tv")
            .withCatalog(CatalogResults(emptyList(), "h", null, summary("movies with Jane Doe")))
        assertEquals("movie", asked.selectedType)
        assertEquals(30, asked.personSummary?.films)
        val titles = asked.withCatalog(CatalogResults(emptyList(), null, null))
        assertNull(titles.personSummary)
        assertEquals("movie", titles.selectedType)
    }

    @Test
    fun aSupersededAnswerIsNotASearchResult() {
        assertNull(smartBrainResultCount(VoiceSessionState.Superseded))
    }
}
