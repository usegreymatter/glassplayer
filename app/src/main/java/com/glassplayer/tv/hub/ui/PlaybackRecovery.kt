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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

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

/** Same stream attempt, even if the session around it has since gained episode or cast details. */
internal fun isSamePlayback(current: MediaRequest, failed: MediaRequest): Boolean =
    current.url == failed.url && current.retryAttempt == failed.retryAttempt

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
