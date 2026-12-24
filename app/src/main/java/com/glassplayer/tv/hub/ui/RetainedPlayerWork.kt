package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/*
 * A player kept across a Kids toggle keeps its request and playback id, so neither says who asked for a piece of work
 * that is still running. The viewer stamp does: a stale result has no effect and no message.
 */

/** Runs [work] for the viewer who asks now. Null once anyone else is watching. Main only. */
internal suspend fun <T> HubViewModel.forCurrentViewer(
    context: CoroutineContext = EmptyCoroutineContext,
    work: suspend CoroutineScope.(ViewerStamp) -> T
): T? {
    val viewer = viewerStamp()
    val result = withContext(context) { work(viewer) }
    return result.takeIf { viewer.isCurrent() }
}

/** Work started for one viewer and one playback ([request] and [sourceId]). */
internal class RetainedWork(
    private val viewer: ViewerStamp,
    private val request: Any,
    private val sourceId: String?,
    private val now: () -> Pair<Any, String?>
) {
    fun samePlayback(): Boolean = now().let { it.first === request && it.second == sourceId }

    fun isCurrent(): Boolean = viewer.isCurrent() && samePlayback()

    /**
     * False when the result is no longer wanted. When only the viewer changed, the playback is still on screen, so
     * [undo] takes back what the work already [applied] to it.
     */
    fun keeps(applied: Boolean, undo: () -> Unit): Boolean {
        if (applied && !viewer.isCurrent() && samePlayback()) undo()
        return isCurrent()
    }
}

internal fun HubViewModel.retainedWork(request: Any, sourceId: String?, now: () -> Pair<Any, String?>): RetainedWork =
    RetainedWork(viewerStamp(), request, sourceId, now)
