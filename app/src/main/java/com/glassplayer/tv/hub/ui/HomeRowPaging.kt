package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.home.shouldLoadMoreRow

/**
 * Focus callback of a home row poster: asks for the next page when focus is within 6 of the row end.
 * Trending rows reuse [HubViewModel.loadMoreTrending]; lazy decks reuse [HubViewModel.loadSpatialDeck] (loadMore).
 * Rows that cannot paginate (Continue watching, My List, Pick up again, Because-you-watched, ...) never request.
 * Returns true when a request was issued. The view-model keeps one in-flight page per row.
 */
internal fun requestRowPageIfNeeded(
    deckKey: String,
    index: Int,
    size: Int,
    isLazyRemote: Boolean,
    loadTrending: ((String) -> Unit)?,
    loadDeck: ((String, Boolean) -> Unit)?
): Boolean {
    if (!homeDeckPaginates(deckKey) || !shouldLoadMoreRow(index, size)) return false
    return when {
        deckKey == "trending_movies" -> loadTrending?.also { it("movie") } != null
        deckKey == "trending_shows" -> loadTrending?.also { it("tv") } != null
        isLazyRemote -> loadDeck?.also { it(deckKey, true) } != null
        else -> false
    }
}
