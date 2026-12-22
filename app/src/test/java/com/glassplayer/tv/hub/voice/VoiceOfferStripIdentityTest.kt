package com.glassplayer.tv.hub.voice

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The offered strip identifies a title by mediaType plus tmdbId: TMDB numbers movies and shows separately. */
class VoiceOfferStripIdentityTest {

    private fun candidate(tmdbId: Int, title: String, mediaType: MediaKind) =
        VoiceMediaCandidate(tmdbId = tmdbId, title = title, year = 2016, mediaType = mediaType, popularity = 90.0, voteCount = 9_000)

    private val movie = candidate(1, "Arrival", MediaKind.MOVIE)
    private val seriesWithSameId = candidate(1, "First Contact", MediaKind.TV)
    private val other = candidate(2, "The Visit", MediaKind.MOVIE)
    private val last = candidate(3, "Signals", MediaKind.MOVIE)

    private val controller = VoiceSessionController(
        intentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = VoiceIntent.PlayTitle(query = "Arrival")
        },
        delegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) =
                listOf(other, movie, seriesWithSameId, other, last)
            override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) =
                emptyList<VoiceMediaCandidate>()
            override suspend fun discoverByProvider(providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind) =
                emptyList<VoiceMediaCandidate>()
        },
        clockMs = { 1_000L }
    )

    @Test fun offerKeepsASameIdSeriesAndDropsRepeats() = runBlocking {
        val state = controller.handleTranscript("Arrival") as VoiceSessionState.Disambiguating
        assertEquals(listOf(movie, other, seriesWithSameId, last), state.candidates)
    }
}
