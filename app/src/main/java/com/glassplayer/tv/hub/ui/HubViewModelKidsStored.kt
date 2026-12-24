package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchNextPublisher
import com.glassplayer.tv.hub.data.WatchProgressEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Full Watch Next reconcile of [profileId] with what [viewer] may see. It runs even when that is nothing, which removes
 * every launcher row. A viewer replaced while this waited writes nothing. A locked launch reconciles to nothing; a
 * result computed under the other lock state is dropped, so every lock change must start its own reconcile.
 *
 * Kids get two passes. The first runs on stored evidence, so every other row leaves at once: a rating lookup can take
 * long or never answer. The second adds what the lookups admitted. Workers only.
 */
internal suspend fun HubViewModel.syncWatchNext(
    profileId: String,
    viewer: ViewerStamp,
    kids: Boolean,
    entries: List<WatchProgressEntry>
) {
    val locked = continueRequiresPin()
    if (kids && !locked) {
        kidsRatings.store.load()
        publishWatchNextRows(profileId, viewer, kids, locked, entries)
        lookUpRatings(entries.map { it.mediaType to it.tmdbId })
    }
    publishWatchNextRows(profileId, viewer, kids, locked, entries)
}

private suspend fun HubViewModel.publishWatchNextRows(
    profileId: String,
    viewer: ViewerStamp,
    kids: Boolean,
    locked: Boolean,
    entries: List<WatchProgressEntry>
) {
    val shown = if (locked) emptyList() else shownToViewerOnMain(viewer, kids, entries) { it.mediaType to it.tmdbId }
    WatchNextPublisher.syncAllContinueWatching(appContext, profileId, shown) {
        // Asked again when the publisher gets to it: evidence may have run out while it waited.
        viewer.isCurrent() && activeProfile.value.id == profileId && continueRequiresPin() == locked &&
            (!kids || shown.all { admitsTitle(MediaItemMeta(tmdbId = it.tmdbId, mediaType = it.mediaType, title = "")) })
    }
}

/** A followed change of viewer: progress is read and written under [profileId] from here on. */
internal fun HubViewModel.moveProgressTo(profileId: String) {
    watchProgressStore.setActiveProfileId(profileId)
}

/** For every viewer boundary: Kids lose the rows they are not admitted to, an adult gets theirs back from history. */
internal fun HubViewModel.reconcileWatchNext() {
    val viewer = viewerStamp()
    val profile = activeProfile.value
    watchNextJob = scope.launch(Dispatchers.IO) {
        syncWatchNext(profile.id, viewer, profile.isKids, watchProgressStore.getContinueWatching())
    }
}
