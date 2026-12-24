package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.arabicDiscover
import com.glassplayer.tv.hub.data.kidsDiscover
import com.glassplayer.tv.hub.data.nextInSeriesAfter
import com.glassplayer.tv.hub.home.ARABIC_PICKS_DECK
import com.glassplayer.tv.hub.home.BYW_DECK_PREFIX
import com.glassplayer.tv.hub.home.NEXT_IN_SERIES_PREFIX
import com.glassplayer.tv.hub.home.NEXT_IN_SERIES_SEED_PREFIX
import com.glassplayer.tv.hub.home.parseTitleKey
import com.glassplayer.tv.hub.home.titleKey
import com.glassplayer.tv.hub.policy.admit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update

/** Newly finished collection films examined per home load (each costs one cached details + one cached collection call). */
internal const val NEXT_IN_SERIES_MAX_PER_LOAD = 3

/** Stores [items] under a synthetic [HubHomeUiState.spatialDeckItems] key; dropped if the viewer changed meanwhile. */
internal fun HubViewModel.publishHomeDeck(gen: Long, key: String, items: List<MediaItemMeta>) {
    if (profileGeneration.get() != gen) return
    val admitted = admit(items, _activeProfile.value, deckAdmitSource(key, tmdbClient.hasApiKey())) // choke point: nothing reaches deck state un-admitted
    _homeState.update { it.copy(spatialDeckItems = it.spatialDeckItems + (key to admitted)) }
}

/** Per-seed recommendations the For You fetch already made: becomes a "Because you watched" row. No extra call. */
internal suspend fun HubViewModel.publishSeedRecs(gen: Long, seed: MediaItemMeta, recs: List<MediaItemMeta>) {
    val items = recs.filterNot { it.tmdbId == seed.tmdbId && it.mediaType.equals(seed.mediaType, true) }
    if (items.isEmpty()) return
    val key = titleKey(seed.mediaType, seed.tmdbId)
    // A finished seed is in neither Continue Watching nor My List: keep it, or its row has no title and is skipped.
    publishHomeDeck(gen, NEXT_IN_SERIES_SEED_PREFIX + key, rated(listOf(seed)))
    publishHomeDeck(gen, BYW_DECK_PREFIX + key, rated(items))
}

/**
 * Lazy, background (runs inside the preload job, see preloadHomeDecks): Arabic picks and next-in-series candidates
 * for newly finished collection films. Kids get Arabic picks only through the rating-capped kids discover.
 * A key present in the deck map (even with an empty list) means "already looked up" - nothing is re-fetched.
 */
internal suspend fun HubViewModel.loadHomeExtras(gen: Long) {
    val kids = _activeProfile.value.isKids
    try {
        if (!_homeState.value.spatialDeckItems.containsKey(ARABIC_PICKS_DECK)) {
            val raw = if (kids) tmdbClient.kidsDiscover("all", 1, originalLanguage = "ar") else tmdbClient.arabicDiscover(1)
            publishHomeDeck(gen, ARABIC_PICKS_DECK, rated(raw.filterNot { isMetaHidden(it, _hiddenKeys.value) }))
        }
        val watched = _watchedKeys.value
        // Kids: next-in-series data is unrated/uncapped, so it never enters the deck map for them.
        val pending = (if (kids) emptyList() else watched.mapNotNull { k -> parseTitleKey(k)?.takeIf { it.first == "movie" }?.second })
            .distinct()
            .filter { !_homeState.value.spatialDeckItems.containsKey(NEXT_IN_SERIES_PREFIX + titleKey("movie", it)) }
            .takeLast(NEXT_IN_SERIES_MAX_PER_LOAD)
        for (id in pending) {
            if (profileGeneration.get() != gen) return
            val key = titleKey("movie", id)
            val found = tmdbClient.nextInSeriesAfter(id, watched)
            found?.finished?.let { publishHomeDeck(gen, NEXT_IN_SERIES_SEED_PREFIX + key, rated(listOf(it))) }
            publishHomeDeck(gen, NEXT_IN_SERIES_PREFIX + key, rated(listOfNotNull(found?.next)))
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        // Best effort: rows simply stay absent.
    }
}
