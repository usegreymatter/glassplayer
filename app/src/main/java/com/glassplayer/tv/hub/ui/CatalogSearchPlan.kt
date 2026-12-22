package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.GenreBrowse
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.parseGenreBrowse
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser

/**
 * How a typed or spoken catalog query is run. Page one and every later page read the same plan, so
 * a rewritten query ("Batman movies" → "Batman") cannot change halfway down the list.
 */
internal sealed interface CatalogSearchPlan {
    data class Titles(val query: String) : CatalogSearchPlan
    data class Genre(val browse: GenreBrowse) : CatalogSearchPlan
}

/** Genre discovery needs a TMDB key; without one the offline catalog cannot filter by year. */
internal fun planCatalogSearch(cleanQuery: String, hasTmdbKey: Boolean): CatalogSearchPlan {
    val browse = if (hasTmdbKey) parseGenreBrowse(cleanQuery) else null
    if (browse != null) return CatalogSearchPlan.Genre(browse)
    // A plain title is looked up as itself: a lead-in ("show me The Bear") is not part of the title
    simpleTitleQuery(cleanQuery)?.let { return CatalogSearchPlan.Titles(it) }
    return CatalogSearchPlan.Titles(TmdbClient.parsePersonQuery(cleanQuery).titleSearchQuery ?: cleanQuery)
}

private val SIMPLE_TITLE_LEAD_INS = listOf("show me", "find me", "find", "search for", "search", "look up", "give me")

private val SIMPLE_TITLE_STOP_PHRASES = listOf(
    "like", "similar", "along with", "all the", "parts of", "with", "starring", "by", "about", "from",
    "some", "something", "anything", "good", "best", "top", "new", "latest", "popular", "trending",
    "recommend", "suggest", "what", "who", "which", "when", "where", "how", "scene", "minute", "minutes",
    "under", "tonight", "cloud", "library", "netflix", "disney", "korean", "arabic", "turkish", "kuwaiti",
    "kids", "family", "one", "ones", "only"
)

private val SIMPLE_TITLE_COMMAND_STARTS = listOf("play", "watch", "put on", "start", "resume", "skip", "jump", "go")

private val SIMPLE_TITLE_TYPE_WORDS = listOf("movie", "movies", "film", "films", "series", "show", "shows")

private val SIMPLE_TITLE_ARABIC = Regex("[\\u0600-\\u06FF]")

/**
 * The title a plain request is about, in the viewer's own capitals, or null when the request needs the AI:
 * a command, a description, a genre browse, a person query or anything longer than a title. Feeding a returned
 * title back in returns the same title.
 */
internal fun simpleTitleQuery(transcript: String): String? {
    var words = transcript.trim()
        .trimEnd('.', '?', '!', ',')
        .trim()
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    val text = words.joinToString(" ")
    if (SIMPLE_TITLE_ARABIC.containsMatchIn(text)) return null
    if (TmdbClient.hasPersonIntentPhrasing(text)) return null
    if (LocalVoiceCommandParser.isPlayerControlPhrase(text)) return null

    val lower = words.map { it.lowercase() }
    if (SIMPLE_TITLE_COMMAND_STARTS.any { start -> lower.take(start.split(" ").size) == start.split(" ") }) return null
    if (SIMPLE_TITLE_STOP_PHRASES.any { phrase -> lower.joinToString(" ").let { " $it " }.contains(" $phrase ") }) return null

    val leadIn = SIMPLE_TITLE_LEAD_INS.firstOrNull { lead -> lower.take(lead.split(" ").size) == lead.split(" ") }
    if (leadIn != null) {
        words = words.drop(leadIn.split(" ").size)
    }
    if (words.isEmpty()) return null

    val types = SIMPLE_TITLE_TYPE_WORDS.map { it.split(" ") }
    val typeWords = words.map { it.lowercase() }
    val trailingType = types.firstOrNull { type -> typeWords.takeLast(type.size) == type }
    if (trailingType != null) {
        words = words.dropLast(trailingType.size)
        if (words.firstOrNull()?.lowercase() == "the") words = words.drop(1)
        if (words.size <= 1) return null
    }

    val rest = words.joinToString(" ").trim()
    if (rest.isEmpty()) return null
    val restWords = rest.split(" ")
    if (restWords.any { it.lowercase() in SIMPLE_TITLE_TYPE_WORDS }) return null
    if (restWords.size > 8) return null
    return rest
}

/**
 * Whether a submitted query goes to OpenAI before the catalog. A genre request that discovery can
 * filter goes to TMDB first, so a failing OpenAI cannot lose it.
 */
internal fun usesSmartBrainFirst(query: String, smartBrain: Boolean, hasTmdbKey: Boolean): Boolean =
    smartBrain &&
        isNaturalLanguageVoiceQuery(query) &&
        simpleTitleQuery(query) == null &&
        !TmdbClient.hasPersonIntentPhrasing(query) &&
        planCatalogSearch(query, hasTmdbKey) !is CatalogSearchPlan.Genre

/**
 * Whether an empty catalog answer is worth asking OpenAI about. An empty filtered discovery is a real
 * answer: the request was understood and nothing matches it.
 */
internal fun fallsBackToSmartBrain(query: String, noResults: Boolean, smartBrain: Boolean, wasDiscovery: Boolean): Boolean =
    noResults && smartBrain && !wasDiscovery && query.trim().split(Regex("\\s+")).size >= 3
