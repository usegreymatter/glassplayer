package com.glassplayer.tv.hub.data

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext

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
 * A Kids viewer ([isKids]) removes locally only and never calls Trakt.
 * @return false when nothing was done because the active profile changed.
 */
internal fun removeFromContinueWatchingEverywhere(
    store: WatchProgressStore,
    tmdbId: Int,
    mediaType: String,
    profileId: String,
    isKids: Boolean,
    submitTrakt: (suspend () -> Unit) -> Unit,
    deleteTraktPlayback: suspend () -> Unit
): Boolean {
    if (!store.removeTitleProgress(tmdbId, mediaType, expectedProfileId = profileId)) return false
    if (isKids) return true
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

/**
 * The screen side of a removal. When [remove] did not apply, nothing is loaded or published. [publish] runs on
 * [publishOn] only while the viewer who asked is still watching ([stillCurrent] is checked there).
 */
internal suspend fun <T> publishContinueWatchingRemoval(
    remove: () -> Boolean,
    load: () -> T,
    publishOn: CoroutineContext,
    stillCurrent: () -> Boolean,
    publish: (T) -> Unit
) {
    if (!remove()) return
    val loaded = load()
    withContext(publishOn) { if (stillCurrent()) publish(loaded) }
}
