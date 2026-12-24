package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.home.titleKey
import com.glassplayer.tv.hub.policy.admit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Continue Watching and My List cards are built from stored entries, which carry no year, rating or overview, so
// their hero had nothing to say but "Movie". The focused title's details are fetched once and merged in.

internal fun needsHeroFacts(meta: MediaItemMeta): Boolean = meta.tmdbId > 0 && meta.overview.isBlank()

/** Fills only what [this] is missing; its own title, artwork and other values win. */
internal fun MediaItemMeta.withHeroFacts(details: MediaItemMeta): MediaItemMeta = copy(
    year = year ?: details.year,
    overview = overview.ifBlank { details.overview },
    rating = if (rating > 0.1) rating else details.rating,
    runtimeMin = runtimeMin ?: details.runtimeMin,
    genres = genres.ifEmpty { details.genres },
    logoPath = logoPath ?: details.logoPath,
    backdropPath = backdropPath ?: details.backdropPath
)

/** [hero] with any facts already fetched for it. */
internal fun HubViewModel.withCachedHeroFacts(hero: MediaItemMeta): MediaItemMeta =
    heroDetails[titleKey(hero.mediaType, hero.tmdbId)]?.let { hero.withHeroFacts(it) } ?: hero

internal fun HubViewModel.fetchHeroFactsIfNeeded(hero: MediaItemMeta) {
    heroFactsJob?.cancel()
    if (!needsHeroFacts(hero)) return
    val key = titleKey(hero.mediaType, hero.tmdbId)
    if (key in heroDetails) return
    val gen = profileGeneration.get()
    heroFactsJob = scope.launch {
        val details = try {
            if (hero.isTv) tmdbClient.tvSummary(hero.tmdbId).meta else tmdbClient.movieSummary(hero.tmdbId).meta
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return@launch // best effort: the hero keeps what it has
        }
        if (profileGeneration.get() != gen) return@launch
        heroDetails[key] = details
        _homeState.update { state ->
            val current = state.heroMeta
            if (current == null || titleKey(current.mediaType, current.tmdbId) != key) return@update state
            state.copy(heroMeta = admit(kidsStamped(listOf(current.withHeroFacts(details))), _activeProfile.value, trendingAdmitSource(tmdbClient.hasApiKey())).firstOrNull() ?: current)
        }
    }
}
