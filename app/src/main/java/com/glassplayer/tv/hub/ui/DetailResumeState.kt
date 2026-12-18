package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry

/**
 * The detail page's resume state, derived purely from data the ViewModel already loaded (no store
 * access here, so it is unit-testable and the UI never reads the store itself).
 * Movies use [titleEntry]; episodes use [episodeProgress] (keyed by episode number for the selected
 * season) and only an entry of the same season counts. The result passes the one shared resumability
 * rule, so a Resume label is never offered where playback would start at 0:00.
 */
internal fun resumableForSelection(
    meta: MediaItemMeta?,
    episode: TvEpisodeMeta?,
    episodeProgress: Map<Int, WatchProgressEntry>,
    titleEntry: WatchProgressEntry?
): WatchProgressEntry? = when {
    meta == null -> null
    meta.isTv -> episode?.let { ep ->
        resumableProgressOrNull(episodeProgress[ep.episodeNumber]?.takeIf { it.season == ep.seasonNumber })
    }
    else -> resumableProgressOrNull(titleEntry)
}
