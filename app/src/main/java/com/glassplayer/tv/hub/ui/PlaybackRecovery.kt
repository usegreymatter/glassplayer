package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.INTERACTIVE_RESOLVE_TIMEOUT_MS
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.resolveWithDeadline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The automatic reconnect after a playback error. It never cancels what the viewer asked for: it
 * waits for that action to settle and only runs if the failed stream is still the one playing.
 */
internal class NetworkRecovery {
    private var job: Job? = null

    fun schedule(
        scope: CoroutineScope,
        viewerAction: Job?,
        stillFailing: () -> Boolean,
        recover: suspend () -> Unit
    ) {
        job?.cancel()
        job = scope.launch {
            viewerAction?.join()
            if (stillFailing()) recover()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}

/**
 * Gives every playback the player is sent to its own [HubPlaybackSession.playbackId], so an error can
 * say which one raised it, and holds that playback's single automatic reconnect.
 */
internal class PlaybackGeneration {
    private var current = 0L

    var retryUsed = false
        private set

    /** True when [next] is what [previous] already plays, whatever id it was built with. */
    fun isAlreadyBound(previous: HubPlaybackSession?, next: HubPlaybackSession): Boolean =
        previous != null &&
            next.copy(playbackId = previous.playbackId, inheritsSubtitle = previous.inheritsSubtitle) == previous

    /**
     * [next] as a new playback with a fresh reconnect. An unchanged request is re-keyed, because the
     * player would otherwise keep the old engine and its error callback.
     */
    fun bind(previous: HubPlaybackSession?, next: HubPlaybackSession): HubPlaybackSession {
        retryUsed = false
        val request = if (next.request == previous?.request) {
            next.request.copy(retryAttempt = next.request.retryAttempt + 1)
        } else {
            next.request
        }
        return next.copy(request = request, playbackId = ++current)
    }

    fun spendRetry() {
        retryUsed = true
    }
}

/** [session] if it is still the playback the failing player was bound to, else null. */
internal fun failedPlaybackFor(
    session: HubPlaybackSession?,
    boundPlaybackId: Long,
    streamUrl: String
): HubPlaybackSession? = session?.takeIf { it.playbackId == boundPlaybackId && it.request.url == streamUrl }

/**
 * One automatic reconnect: resolve a replacement, then replay only if the failed playback is still
 * on screen. A reconnect that is cancelled or superseded spends nothing.
 */
internal suspend fun <T : Any> reconnect(
    playback: PlaybackGeneration,
    live: () -> HubPlaybackSession?,
    replay: (HubPlaybackSession, T?) -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) },
    resolve: suspend () -> T
) {
    val resolved = replacementOrSameUrl(wait, resolve)
    live()?.let {
        replay(it, resolved)
        // After the replay: binding the replayed playback hands out a fresh reconnect
        playback.spendRetry()
    }
}

internal const val SAME_URL_RETRY_BACKOFF_MS = 1_500L

/**
 * The replacement stream, or null when none can be had and the same URL should be played once more.
 * That second chance waits [SAME_URL_RETRY_BACKOFF_MS] so a short outage can pass.
 */
internal suspend fun <T : Any> replacementOrSameUrl(
    wait: suspend (Long) -> Unit = { delay(it) },
    resolve: suspend () -> T
): T? = try {
    resolve()
} catch (ce: CancellationException) {
    throw ce
} catch (_: Exception) {
    wait(SAME_URL_RETRY_BACKOFF_MS)
    null
}

/** Runs [block] on what is left of this budget; with no budget it simply runs. */
internal suspend fun <T> ResolveDeadline?.bound(block: suspend () -> T): T =
    if (this == null) block() else this.run { Boxed(block()) }.value

private class Boxed<T>(val value: T)

/**
 * What [pending] yields within [maxWaitMs] and what is left of [deadline], else null. A value that has
 * already arrived is taken even on a spent budget; one that has not is cancelled.
 */
internal suspend fun <T : Any> awaitWithinBudget(pending: Deferred<T?>, deadline: ResolveDeadline?, maxWaitMs: Long): T? {
    val waitMs = minOf(maxWaitMs, deadline?.remainingMs() ?: maxWaitMs)
    val value = if (pending.isCompleted) pending.await() else withTimeoutOrNull(waitMs) { pending.await() }
    if (value == null) pending.cancel()
    return value
}

/** True once the playback a request was made over is no longer on screen. Null: made outside the player. */
internal fun playbackReplaced(boundPlaybackId: Long?, onScreen: HubPlaybackSession?): Boolean =
    boundPlaybackId != null && onScreen?.playbackId != boundPlaybackId

/** Same stream attempt, even if the session around it has since gained episode or cast details. */
internal fun isSamePlayback(current: MediaRequest, failed: MediaRequest): Boolean =
    current.url == failed.url && current.retryAttempt == failed.retryAttempt

/** Fetches, then finds and lands a scene, stopping as soon as the bound playback is gone. */
internal suspend fun <T : Any> jumpToPendingScene(
    fetchSubtitle: suspend () -> Unit,
    findScene: suspend () -> T?,
    stillPlaying: () -> Boolean,
    land: (T) -> Unit
) {
    fetchSubtitle()
    if (!stillPlaying()) return
    val scene = findScene()
    if (scene == null || !stillPlaying()) return
    land(scene)
}

/**
 * Resolves a replacement for [failedUrl]. A provider can hand back an addon's own link unchanged, so
 * a result equal to the dead one is refused: that candidate is retried through its torrent hash, or
 * dropped when it has none. Each pass removes a link or a candidate, so the loop is bounded.
 */
internal suspend fun resolveReplacement(
    candidates: List<RankedStream>,
    failedUrl: String,
    resolve: suspend (List<RankedStream>) -> ResolvedStreamResult
): ResolvedStreamResult {
    var remaining = candidates
    while (remaining.isNotEmpty()) {
        val result = resolve(remaining)
        if (result.unrestrictedLink.downloadUrl != failedUrl) return result
        val deadId = rankedSourceId(result.rankedStream)
        val next = remaining.mapNotNull { candidate ->
            val stream = candidate.stream
            when {
                rankedSourceId(candidate) != deadId -> candidate
                stream.directUrl != null && stream.infoHash.isNotBlank() ->
                    candidate.copy(stream = stream.copy(directUrl = null))
                else -> null
            }
        }
        if (next == remaining) break
        remaining = next
    }
    throw DebridException(404, false, "No other working copy of this stream was found.")
}

/** One budget for everything the viewer waits on after a request, however many steps it takes. */
internal class ResolveDeadline(
    timeoutMs: Long = INTERACTIVE_RESOLVE_TIMEOUT_MS,
    private val nanoTime: () -> Long = System::nanoTime
) {
    private val endNs = nanoTime() + timeoutMs * 1_000_000L

    fun remainingMs(): Long = ((endNs - nanoTime()) / 1_000_000L).coerceAtLeast(0L)

    suspend fun <T : Any> run(block: suspend () -> T): T = resolveWithDeadline(remainingMs(), block)

    /**
     * The prefetched value if it arrives within the budget, or null if the prefetch failed. Running
     * out of time cancels it and throws.
     */
    suspend fun <T : Any> reuse(pending: Deferred<T?>): T? = try {
        run {
            Reused(
                try {
                    pending.await()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                } catch (_: Exception) {
                    null
                }
            )
        }.value
    } finally {
        if (!pending.isCompleted) pending.cancel()
    }

    private class Reused<T>(val value: T?)
}
