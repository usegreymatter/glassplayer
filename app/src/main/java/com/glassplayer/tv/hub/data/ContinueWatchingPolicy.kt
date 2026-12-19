package com.glassplayer.tv.hub.data

import kotlin.coroutines.cancellation.CancellationException

/**
 * THE one rule for when a title has been watched enough to count as "in progress": it may enter
 * Continue Watching (and so Android TV Watch Next) and send a Trakt pause/stop only when this holds.
 * Entries already saved are never re-checked.
 */
internal object ContinueWatchingPolicy {
    const val MIN_WATCHED_MS = 3L * 60_000L
    const val MIN_WATCHED_PERCENT = 2L

    /** An unknown [durationMs] (<= 0) leaves only the 3 minute floor. */
    fun qualifies(positionMs: Long, durationMs: Long): Boolean =
        positionMs >= MIN_WATCHED_MS &&
            (durationMs <= 0L || positionMs * 100L >= durationMs * MIN_WATCHED_PERCENT)
}

/**
 * "Remove from Continue Watching": drops the local entries, then hands the Trakt playback delete to
 * [submitTrakt]. A Trakt failure (offline, not linked) is only logged.
 * @return false when nothing was done because the active profile changed.
 */
internal fun removeFromContinueWatchingEverywhere(
    store: WatchProgressStore,
    tmdbId: Int,
    mediaType: String,
    profileId: String,
    submitTrakt: (suspend () -> Unit) -> Unit,
    deleteTraktPlayback: suspend () -> Unit
): Boolean {
    if (!store.removeTitleProgress(tmdbId, mediaType, expectedProfileId = profileId)) return false
    submitTrakt {
        try {
            deleteTraktPlayback()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            runCatching { android.util.Log.w("ContinueWatching", "Trakt playback delete failed: ${e.message}") }
        }
    }
    return true
}
