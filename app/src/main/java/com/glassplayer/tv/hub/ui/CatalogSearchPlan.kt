package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.GenreBrowse
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.parseGenreBrowse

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
    return if (browse != null) {
        CatalogSearchPlan.Genre(browse)
    } else {
        CatalogSearchPlan.Titles(TmdbClient.parsePersonQuery(cleanQuery).titleSearchQuery ?: cleanQuery)
    }
}

/**
 * Whether a submitted query goes to OpenAI before the catalog. A genre request that discovery can
 * filter goes to TMDB first, so a failing OpenAI cannot lose it.
 */
internal fun usesSmartBrainFirst(query: String, smartBrain: Boolean, hasTmdbKey: Boolean): Boolean =
    smartBrain &&
        isNaturalLanguageVoiceQuery(query) &&
        !TmdbClient.hasPersonIntentPhrasing(query) &&
        planCatalogSearch(query, hasTmdbKey) !is CatalogSearchPlan.Genre

/**
 * Whether an empty catalog answer is worth asking OpenAI about. An empty filtered discovery is a real
 * answer: the request was understood and nothing matches it.
 */
internal fun fallsBackToSmartBrain(query: String, noResults: Boolean, smartBrain: Boolean, wasDiscovery: Boolean): Boolean =
    noResults && smartBrain && !wasDiscovery && query.trim().split(Regex("\\s+")).size >= 3
