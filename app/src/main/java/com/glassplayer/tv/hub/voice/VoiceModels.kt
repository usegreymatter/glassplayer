package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.hub.data.MediaItemMeta

enum class MediaKind {
    MOVIE,
    TV,
    ANY
}

data class CuratedTitleQuery(
    val title: String,
    val year: Int? = null,
    val mediaType: String = "movie"
)

data class RecommendationFilters(
    val genre: String? = null,
    val maxRuntimeMin: Int? = null,
    val minYear: Int? = null,
    val maxYear: Int? = null,
    val animatedHint: Boolean? = null,
    val providerName: String? = null,
    val originalLanguage: String? = null
)

sealed interface VoiceIntent {
    data class PlayTitle(
        val query: String,
        val mediaType: MediaKind = MediaKind.ANY,
        val yearHint: Int? = null,
        val animatedHint: Boolean? = null,
        val sceneQuery: String? = null,
        val providerHint: String? = null
    ) : VoiceIntent

    data class DisambiguateChoice(
        val index: Int? = null,
        val refinement: String? = null
    ) : VoiceIntent

    data class RecommendSimilar(
        val referenceTitle: String,
        val filters: RecommendationFilters = RecommendationFilters(),
        val curatedTitles: List<String> = emptyList()
    ) : VoiceIntent

    data class DiscoverProvider(
        val providerName: String = "All",
        val genre: String? = null,
        val maxRuntimeMin: Int? = null,
        val minYear: Int? = null,
        val mediaType: MediaKind = MediaKind.ANY,
        val maxYear: Int? = null,
        val originalLanguage: String? = null
    ) : VoiceIntent

    data class JumpToScene(
        val sceneQuery: String
    ) : VoiceIntent

    data class Recap(
        val title: String? = null,
        val season: Int? = null,
        val episode: Int? = null
    ) : VoiceIntent

    data class CuratedList(
        val heading: String,
        val titles: List<CuratedTitleQuery>,
        val onlyInCloud: Boolean = false
    ) : VoiceIntent

    data class AskMovieSoFar(
        val question: String
    ) : VoiceIntent

    data object WhatDidTheySay : VoiceIntent

    data class Clarify(
        val message: String
    ) : VoiceIntent
}

/**
 * Lightweight, hub-agnostic representation of a title candidate returned by TMDB or local search.
 * Allows [VoiceSessionController] to run disambiguation without coupling to concrete data-layer models.
 */
data class VoiceMediaCandidate(
    val tmdbId: Int,
    val title: String,
    val year: Int? = null,
    val mediaType: MediaKind = MediaKind.MOVIE,
    val isAnimated: Boolean = false,
    val posterUrl: String? = null,
    val overview: String = "",
    val popularity: Double = 0.0,
    val voteCount: Int = 0,
    val subtitle: String = ""
)

data class ActiveMovieContext(
    val title: String,
    val year: Int? = null,
    val tmdbId: Int? = null,
    val durationSec: Double? = null,
    val currentPositionSec: Double? = null,
    val mediaType: MediaKind = MediaKind.MOVIE,
    val season: Int? = null,
    val episode: Int? = null
)

data class ConversationTurn(
    val role: String, // "user" or "assistant"
    val text: String,
    val timestampMs: Long = System.currentTimeMillis()
)

enum class SceneSource {
    CHAPTER,
    SUBTITLE,
    ESTIMATE
}

data class SceneCandidate(
    val label: String,
    val timestampSec: Double,
    val confidence: Double,
    val source: SceneSource,
    val reasoning: String = ""
)

sealed interface VoiceSessionState {
    data object Idle : VoiceSessionState
    /** Returned to a caller whose request was overtaken; never published as the session state. */
    data object Superseded : VoiceSessionState
    data class Listening(val micLive: Boolean = false) : VoiceSessionState
    data class Processing(val transcript: String? = null) : VoiceSessionState

    data class Disambiguating(
        val prompt: String,
        val originalQuery: String,
        val candidates: List<VoiceMediaCandidate>,
        val sceneQuery: String? = null,
        val providerHint: String? = null,
        val expiresAtMs: Long
    ) : VoiceSessionState

    data class ResolvedPlay(
        val candidate: VoiceMediaCandidate,
        val sceneQuery: String? = null,
        val providerHint: String? = null
    ) : VoiceSessionState

    data class ResolvedRecommendations(
        val referenceTitle: String,
        val filters: RecommendationFilters,
        val curatedTitles: List<String>,
        val results: List<VoiceMediaCandidate>
    ) : VoiceSessionState

    data class ResolvedDiscovery(
        val providerName: String,
        val genre: String?,
        val maxRuntimeMin: Int?,
        val minYear: Int?,
        val results: List<VoiceMediaCandidate>,
        val maxYear: Int? = null,
        val originalLanguage: String? = null
    ) : VoiceSessionState

    data class ResolvedCuratedList(
        val heading: String,
        val items: List<MediaItemMeta>,
        val onlyInCloud: Boolean = false
    ) : VoiceSessionState

    data class ResolvedSceneJump(
        val sceneQuery: String,
        val candidates: List<SceneCandidate>
    ) : VoiceSessionState

    data class ResolvedRecap(
        val title: String,
        val bullets: List<String>,
        val season: Int? = null,
        val episode: Int? = null
    ) : VoiceSessionState

    data class ResolvedMovieAnswer(
        val title: String,
        val question: String,
        val answer: String,
        val cutoffLabel: String
    ) : VoiceSessionState

    data class Clarifying(
        val message: String,
        val expiresAtMs: Long
    ) : VoiceSessionState

    data class Error(
        val message: String,
        val fallbackToAndroidSpeech: Boolean = false
    ) : VoiceSessionState
}

/**
 * Abstraction for LLM intent parsing so [VoiceSessionController] can be tested deterministically
 * without network or Android `org.json` dependencies.
 */
interface VoiceIntentClient {
    suspend fun parseIntent(
        transcript: String,
        conversationHistory: List<ConversationTurn>,
        activeMovieContext: ActiveMovieContext?,
        candidates: List<VoiceMediaCandidate> = emptyList()
    ): VoiceIntent
}

/**
 * Abstraction for grounded scene-matching calls used by [SceneJumpResolver].
 */
interface SceneMatcherClient {
    suspend fun matchSceneFromChapters(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        chapters: List<MediaChapter>
    ): List<SceneCandidate>

    suspend fun matchSceneFromTranscript(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        compactTranscript: String,
        durationSec: Double
    ): List<SceneCandidate>

    suspend fun estimateSceneFromStructure(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        durationSec: Double
    ): List<SceneCandidate>
}
