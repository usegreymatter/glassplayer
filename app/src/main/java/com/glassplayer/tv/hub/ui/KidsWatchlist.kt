package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchlistItem

/*
 * The Watchlist tap for a Kids viewer. Main only: what the store later checks is captured from here.
 */

/**
 * Asked at tap time: may this viewer add [item]? Adults always. Kids only an admitted title, judged on the
 * open Detail's metadata when it is the same title; a bare tap carries no rating and needs the shelf.
 */
internal fun HubViewModel.admitsWatchlistAdd(item: WatchlistItem): Boolean = admitsTitle(
    _detailState.value.meta?.takeIf { it.tmdbId == item.tmdbId && it.mediaType.equals(item.mediaType, ignoreCase = true) }
        ?: MediaItemMeta(tmdbId = item.tmdbId, mediaType = item.mediaType, title = item.title)
)

/** A tap that wrote nothing: the early Detail flip goes back, and a refused Kids add says so. */
internal fun HubViewModel.watchlistTapUnchanged(admitted: Boolean) {
    refreshDetailWatchlistAndProgress()
    if (!admitted) showToast(str(R.string.viewer_title_unavailable))
}
