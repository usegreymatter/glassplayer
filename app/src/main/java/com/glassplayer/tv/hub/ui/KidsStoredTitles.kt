package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Stored titles (Continue Watching, My List, history, Watch Next) carry no rating of their own. A Kids viewer sees one
 * only when its title is admitted for them; with no admission metadata it is hidden. This only filters what is shown or
 * sent out: stored history, watchlist and progress are never rewritten.
 */

/** Main only. [idOf] gives (mediaType, tmdbId). Adults get the same list back. */
internal fun <T> HubViewModel.shownToViewer(entries: List<T>, idOf: (T) -> Pair<String, Int>): List<T> =
    if (!activeProfile.value.isKids) entries else entries.filter { entry ->
        val (mediaType, tmdbId) = idOf(entry)
        admitsTitle(MediaItemMeta(tmdbId = tmdbId, mediaType = mediaType, title = ""))
    }

/** [shownToViewer] from a worker. [kids] was captured with [viewer]; a replaced Kids viewer gets nothing. */
internal suspend fun <T> HubViewModel.shownToViewerOnMain(
    viewer: ViewerStamp,
    kids: Boolean,
    entries: List<T>,
    idOf: (T) -> Pair<String, Int>
): List<T> = if (!kids) entries else withContext(Dispatchers.Main.immediate) {
    if (viewer.isCurrent()) shownToViewer(entries, idOf) else emptyList()
}

/** The stored list a screen may render. [home] is what has been admitted so far, so Kids lists follow it. */
@Composable
internal fun <T> HubViewModel.rememberShownToViewer(
    entries: List<T>,
    home: HubHomeUiState,
    idOf: (T) -> Pair<String, Int>
): List<T> {
    val profile by activeProfile.collectAsState()
    val evidence by kidsRatings.store.revision.collectAsState()
    val retry by kidsRatings.retries.collectAsState()
    // History entries are in no other list, so their ratings are asked for here.
    LaunchedEffect(entries, profile, retry) { if (profile.isKids) lookUpRatings(entries.map(idOf)) }
    return remember(entries, profile, if (profile.isKids) home to evidence else null) { shownToViewer(entries, idOf) }
}
