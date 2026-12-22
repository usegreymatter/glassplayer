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
    // A lead-in ("show me The Bear") is not part of the title
    if (simpleTitleLeadIn(matchWords(cleanQuery.trim().split(Regex("\\s+")))) != null) {
        simpleTitleQuery(cleanQuery)?.let { return CatalogSearchPlan.Titles(it) }
    }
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

/** Words as they are matched: lower case, without the punctuation stuck to them. */
private fun matchWords(words: List<String>): List<String> =
    words.map { it.lowercase().trim('.', ',', '?', '!', ':', ';', '"') }

private fun simpleTitleLeadIn(matched: List<String>): List<String>? =
    SIMPLE_TITLE_LEAD_INS.map { it.split(" ") }.firstOrNull { matched.take(it.size) == it }

/**
 * The title a plain request is about, in the viewer's own capitals, or null when the request needs the AI:
 * a command, a description, a genre browse, a person query or anything longer than a title. Feeding a returned
 * title back in returns the same title.
 */
internal fun simpleTitleQuery(transcript: String): String? {
    var words = transcript.trim()
        .trimEnd { it in ".?!," || it.isWhitespace() }
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    val text = words.joinToString(" ")
    if (SIMPLE_TITLE_ARABIC.containsMatchIn(text)) return null
    if (TmdbClient.hasPersonIntentPhrasing(text)) return null
    if (LocalVoiceCommandParser.isPlayerControlPhrase(text)) return null

    val matched = matchWords(words)
    if (SIMPLE_TITLE_COMMAND_STARTS.any { start -> matched.take(start.split(" ").size) == start.split(" ") }) return null
    val padded = matched.joinToString(" ", prefix = " ", postfix = " ")
    if (SIMPLE_TITLE_STOP_PHRASES.any { padded.contains(" $it ") }) return null

    simpleTitleLeadIn(matched)?.let { words = words.drop(it.size) }
    if (words.isEmpty()) return null

    if (matchWords(words).last() in SIMPLE_TITLE_TYPE_WORDS) {
        words = words.dropLast(1)
        if (words.firstOrNull()?.lowercase() == "the") words = words.drop(1)
        if (words.size <= 1) return null
    }

    val rest = words.joinToString(" ").trimEnd { it in ".?!," || it.isWhitespace() }
    if (rest.isEmpty() || words.size > 8) return null
    if (matchWords(words).any { it in SIMPLE_TITLE_TYPE_WORDS }) return null
    // A title must survive being asked again ("search for Find Me Guilty" would lose "Find Me"): else the AI decides
    if (rest != text && simpleTitleQuery(rest) != rest) return null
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
