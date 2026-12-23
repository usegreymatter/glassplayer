package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.isFailedTorrentStatus
import kotlinx.coroutines.CancellationException

/**
 * Consecutive inconclusive lookups after which an unlisted order is no longer tracked. Some providers
 * report an unknown id the same way as a failure, so without a limit the poller could run for ever.
 */
internal const val MAX_FAILED_ORDER_LOOKUPS = 30

/**
 * A list page only holds the newest rows, so a tracked id missing from it is not necessarily gone:
 * ask for each of [ids] alone. Only an answer about that id, or a 404, ends its tracking early.
 */
internal suspend fun HubViewModel.lookUpUnlistedOrders(ids: List<String>, owner: Long) {
    for (id in ids) {
        // Re-checked for every id: the previous lookup suspended
        if (appInBackground || !ownsCloud(owner)) return
        if (id !in trackedOrderingIds) continue
        val mark = deletedCloudIds.size
        val result = activeDebridProvider.getTorrentDetails(id)
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw error
        if (appInBackground || !ownsCloud(owner)) return
        if (id !in trackedOrderingIds || id in deletedCloudIds.subList(mark, deletedCloudIds.size)) continue

        // An answer naming another torrent, or with no status, says nothing about this one
        val details = result.getOrNull()?.takeIf { (it.id.isBlank() || it.id == id) && it.status.isNotBlank() }
        when {
            details != null -> {
                cloudLookupFailures.remove(id)
                when (details.status.lowercase()) {
                    "downloaded" -> {
                        trackedOrderingIds.remove(id)
                        val name = details.filename.takeIf { it.isNotBlank() } ?: str(R.string.home_your_torrent)
                        showToast(str(R.string.home_toast_ready_to_play, name), 5_500L)
                    }
                }
                if (isFailedTorrentStatus(details.status)) trackedOrderingIds.remove(id)
            }
            error is DebridException && error.httpCode == 404 -> trackedOrderingIds.remove(id)
            else -> {
                val failed = (cloudLookupFailures[id] ?: 0) + 1
                cloudLookupFailures[id] = failed
                if (failed >= MAX_FAILED_ORDER_LOOKUPS) trackedOrderingIds.remove(id)
            }
        }
    }
}
