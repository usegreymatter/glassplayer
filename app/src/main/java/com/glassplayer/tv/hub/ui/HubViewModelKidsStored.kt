package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.WatchNextPublisher
import com.glassplayer.tv.hub.data.WatchProgressEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Full Watch Next reconcile of [profileId] with what [viewer] may see. It runs even when that is nothing, which removes
 * every launcher row. A viewer replaced while this waited writes nothing.
 */
internal suspend fun HubViewModel.syncWatchNext(
    profileId: String,
    viewer: ViewerStamp,
    kids: Boolean,
    entries: List<WatchProgressEntry>
) {
    val shown = shownToViewerOnMain(viewer, kids, entries) { it.mediaType to it.tmdbId }
    WatchNextPublisher.syncAllContinueWatching(appContext, profileId, shown) {
        viewer.isCurrent() && activeProfile.value.id == profileId
    }
}

/** For every viewer boundary: Kids lose the rows they are not admitted to, an adult gets theirs back from history. */
internal fun HubViewModel.reconcileWatchNext() {
    val viewer = viewerStamp()
    val profile = activeProfile.value
    watchNextJob = scope.launch(Dispatchers.IO) {
        syncWatchNext(profile.id, viewer, profile.isKids, watchProgressStore.getContinueWatching())
    }
}
