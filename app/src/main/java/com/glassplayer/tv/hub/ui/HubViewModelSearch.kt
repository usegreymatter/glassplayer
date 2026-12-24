package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.GenreBrowse
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.ParsedPersonQuery
import com.glassplayer.tv.hub.data.PersonFilmographyResult
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.voice.VoiceSessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

private const val PERSON_PHOTO_BASE = "https://image.tmdb.org/t/p/w185"

/** The person whose filmography is on the Search screen; [films] and [shows] drive "Films N · Shows M". */
data class PersonSummary(
    val name: String,
    val photoUrl: String?,
    val films: Int,
    val shows: Int,
    val timeframeLabel: String? = null,
    /** Tab the query asked for ("movie" | "tv" | "all"); null when it was not phrased as a person request. */
    val requestedType: String? = null
)

data class HubSearchUiState(
    val query: String = "",
    val results: List<MediaItemMeta> = emptyList(),
    val isSearching: Boolean = false,
    val activeChip: String? = null,
    val errorMessage: String? = null,
    val selectedType: String = "all",
    val page: Int = 1,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val personSummary: PersonSummary? = null,
    /** The text query [results] answer; while typing it lags behind [query]. */
    val resultsQuery: String = ""
)

/**
 * A text query was typed or submitted. Invariant: it is pending ([HubSearchUiState.isSearching]) from that very
 * update, debounce included, until its own answer or error lands.
 */
internal fun HubSearchUiState.awaiting(query: String): HubSearchUiState = copy(
    query = query,
    activeChip = null,
    personSummary = null,
    errorMessage = null,
    isSearching = query.isNotBlank(),
    page = 1,
    hasMore = false,
    isLoadingMore = false
)

internal sealed interface SearchPaginationSource {
    data class Query(val query: String) : SearchPaginationSource
    data class Genre(val mediaType: String, val genreId: Int) : SearchPaginationSource
    data class Provider(val mediaType: String, val provider: StreamingProvider) : SearchPaginationSource
    data class Vibe(val mediaType: String, val vibe: TmdbClient.DiscoveryVibe) : SearchPaginationSource
    data class Discovery(val browse: GenreBrowse) : SearchPaginationSource
}

internal data class CatalogResults(
    val results: List<MediaItemMeta>,
    val heading: String?,
    val pagination: SearchPaginationSource?,
    val person: PersonSummary? = null
)

/** The state after page one of [found] arrived. */
internal fun HubSearchUiState.withCatalog(found: CatalogResults): HubSearchUiState = copy(
    results = found.results,
    resultsQuery = query,
    isSearching = false,
    page = 1,
    hasMore = found.pagination != null && found.results.isNotEmpty(),
    isLoadingMore = false,
    personSummary = found.person,
    selectedType = found.person?.requestedType ?: selectedType
)

internal fun personSummaryOf(person: PersonFilmographyResult, parsed: ParsedPersonQuery) = PersonSummary(
    name = person.personName,
    photoUrl = person.profilePath?.let { PERSON_PHOTO_BASE + it },
    films = person.filmCount,
    shows = person.showCount,
    timeframeLabel = parsed.timeframeLabel,
    requestedType = if (parsed.isExplicitPersonIntent) parsed.mediaTypeFilter ?: "all" else null
)

internal fun HubViewModel.personHeading(person: PersonSummary, type: String?): String {
    val typeLabel = when (type) {
        "movie" -> str(R.string.home_nav_movies)
        "tv" -> str(R.string.home_label_shows)
        else -> str(R.string.home_filmography)
    }
    return joinMeta(listOfNotNull(person.name, typeLabel, person.timeframeLabel), metaLang())
}

internal suspend fun HubViewModel.searchCatalogWithPersonFilmography(
    cleanQuery: String,
    isKids: Boolean
): CatalogResults {
    val plan = planCatalogSearch(cleanQuery, keyStore.getCredentials().hasTmdbKey)
    if (plan is CatalogSearchPlan.Genre) {
        val found = discoverGenreBrowse(plan.browse, page = 1, isKids = isKids)
        return CatalogResults(
            results = listable(found.filterNot { isMetaHidden(it, _hiddenKeys.value) }),
            heading = plan.browse.heading,
            pagination = SearchPaginationSource.Discovery(plan.browse)
        )
    }
    val titleQuery = (plan as CatalogSearchPlan.Titles).query
    val parsedPerson = TmdbClient.parsePersonQuery(cleanQuery)
    val (directRaw, personResult) = coroutineScope {
        val multiDeferred = async(Dispatchers.IO) {
            if (parsedPerson.isExplicitPersonIntent) emptyList()
            else tmdbClient.searchMulti(titleQuery, kidsMode = isKids)
        }
        val personDeferred = async(Dispatchers.IO) {
            runCatching {
                // No type filter here: the screen's Movies/Shows tabs switch within this one answer, and the
                // client caps each type separately, so neither can crowd the other out.
                tmdbClient.searchPersonFilmography(
                    cleanQuery,
                    kidsMode = isKids,
                    minYear = parsedPerson.minYear,
                    maxYear = parsedPerson.maxYear
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }.getOrNull()
        }
        multiDeferred.await() to personDeferred.await()
    }

    val hidden = _hiddenKeys.value
    // Admitted first: the person header, its counts and the "few direct hits" fallback only see what may be shown.
    val directHits = listable(directRaw.filterNot { isMetaHidden(it, hidden) })
    val credits = listable(personResult?.credits?.filterNot { isMetaHidden(it, hidden) }.orEmpty())
    // Asked again: the credits lookup may have outlasted the evidence for the direct hits.
    val directVisible = admittedNow(directHits)
    val kidsViewer = activeProfile.value.isKids
    val films = if (kidsViewer) credits.count { !it.isTv } else personResult?.filmCount ?: 0
    val shows = if (kidsViewer) credits.count { it.isTv } else personResult?.showCount ?: 0
    val isExactPersonName = personResult != null && (
        personResult.personName.equals(cleanQuery, ignoreCase = true) ||
            personResult.personName.equals(parsedPerson.personName, ignoreCase = true)
        )
    // "Tom's movies since 2030" with nothing in range still answers about Tom: header with zero counts.
    val emptyTimeframe = parsedPerson.isExplicitPersonIntent &&
        (parsedPerson.minYear != null || parsedPerson.maxYear != null)
    val shouldShowPersonFilmography = personResult != null &&
        (films + shows > 0 || emptyTimeframe) && (
        parsedPerson.isExplicitPersonIntent ||
            isExactPersonName ||
            directVisible.size < 3
        )

    if (!shouldShowPersonFilmography) {
        return CatalogResults(directVisible, null, SearchPaginationSource.Query(titleQuery))
    }

    val hasTimeframe = parsedPerson.minYear != null || parsedPerson.maxYear != null
    val ordered = if (hasTimeframe) {
        credits.sortedWith(
            compareByDescending<MediaItemMeta> { it.year ?: 0 }
                .thenByDescending { it.rating }
        )
    } else {
        credits
    }

    val merged = LinkedHashMap<String, MediaItemMeta>(ordered.size + directVisible.size)
    for (credit in ordered) {
        merged.putIfAbsent("${credit.mediaType.lowercase()}:${credit.tmdbId}", credit)
    }
    if (!parsedPerson.isExplicitPersonIntent && !hasTimeframe) {
        for (direct in directVisible) {
            merged.putIfAbsent("${direct.mediaType.lowercase()}:${direct.tmdbId}", direct)
        }
    }
    val summary = personSummaryOf(personResult!!, parsedPerson).copy(films = films, shows = shows)
    return CatalogResults(merged.values.toList(), personHeading(summary, summary.requestedType), null, summary)
}

/** How many titles a Smart Brain answer holds; null when the answer is not a search (recap, scene jump, ...). */
internal fun smartBrainResultCount(state: VoiceSessionState): Int? = when (state) {
    is VoiceSessionState.ResolvedPlay -> 1
    is VoiceSessionState.ResolvedRecommendations -> state.results.size
    is VoiceSessionState.ResolvedCuratedList -> state.items.size
    is VoiceSessionState.ResolvedDiscovery -> state.results.size
    else -> null
}

/**
 * Logs a Smart Brain answer. [submitted] is set when [HubViewModel.submitSearch] handed the query over (already in
 * recents, and logged even if nothing came of it); null for a spoken request, which counts only if it was a search.
 */
internal fun HubViewModel.completeSmartBrainSearch(
    askerId: String,
    submitted: SearchTrace?,
    transcript: String,
    startedNs: Long,
    answer: VoiceSessionState
) {
    if (answer == VoiceSessionState.Superseded) return
    val count = smartBrainResultCount(answer)
    if (submitted != null) {
        logSearch(submitted, count ?: 0)
    } else if (count != null) {
        recentSearchStore.add(askerId, transcript)
        logSearch(SearchTrace(transcript, SearchSource.VOICE, startedNs), count)
    }
}

/** Remembers a spoken title request and starts timing it. */
internal fun HubViewModel.newVoiceSearch(query: String): SearchTrace {
    recentSearchStore.add(_activeProfile.value.id, query)
    return SearchTrace(query, SearchSource.VOICE)
}

/** A "Recent" chip was picked. */
fun HubViewModel.searchRecent(query: String) = submitSearch(query, source = SearchSource.CHIP)

/** Forgets the active profile's recent searches only. */
fun HubViewModel.clearRecentSearches() {
    if (!viewerAllows(KidsFeature.RECENT_SEARCHES)) return // hidden from Kids, so not theirs to delete
    recentSearchStore.clear(_activeProfile.value.id)
    showToast(str(R.string.home_toast_recent_cleared))
}
