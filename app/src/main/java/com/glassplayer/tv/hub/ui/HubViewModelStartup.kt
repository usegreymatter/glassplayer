package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.GPStartup
import com.glassplayer.tv.hub.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Anything at or under this is a placeholder-length clip, not a title (matches the player's 3-240 s check). */
private const val LAST_GOOD_MIN_DURATION_MS = 240_000L
private const val MIN_PROBE_BUDGET_MS = 500L

/**
 * Probes the top [StreamProbePolicy.TOP_N] versions in parallel (within [StreamProbePolicy.BUDGET_MS] and
 * what is left of [deadline]) and puts proven ones first. Placeholders (wrong server-reported size) go last;
 * a timeout or an unknown size is not proven but keeps its rank behind proven ones. Never throws on probe
 * trouble: with nothing proven the original order stands and the bounded skip loop is the safety net.
 */
internal suspend fun HubViewModel.proveTopCandidates(
    meta: MediaItemMeta,
    candidates: List<RankedStream>,
    deadline: ResolveDeadline?
): List<RankedStream> {
    val top = candidates.take(StreamProbePolicy.TOP_N)
    if (top.isEmpty()) return candidates
    val budgetMs = minOf(StreamProbePolicy.BUDGET_MS, deadline?.remainingMs() ?: Long.MAX_VALUE)
    if (budgetMs < MIN_PROBE_BUDGET_MS) return candidates

    val startNs = System.nanoTime()
    val jobs = top.map { ranked ->
        val stream = ranked.stream
        val url = stream.directUrl?.takeIf { it.isNotBlank() }
        if (url == null || stream.source == LOCAL_CACHE_SOURCE_LABEL || StreamRanker.isExplicitlyUncachedProxy(stream)) {
            null
        } else {
            scope.async(Dispatchers.IO) {
                val probeStartNs = System.nanoTime()
                val result = DirectStreamProber.probeDirectStream(
                    url = url,
                    expected = ExpectedStream(isMovie = !meta.isTv, sizeBytes = stream.sizeBytes)
                )
                DirectStreamProber.verdictOf(result) to ((System.nanoTime() - probeStartNs) / 1_000_000L)
            }
        }
    }
    val verdicts: List<ProbeVerdict?> = try {
        jobs.mapIndexed { i, job ->
            if (job == null) {
                val stream = top[i].stream
                if (!stream.directUrl.isNullOrBlank() && stream.source != LOCAL_CACHE_SOURCE_LABEL) {
                    ProbeVerdict.NOT_PROVEN // explicit uncached proxy: never counts as proven
                } else {
                    null // resolves through the debrid API (or the LAN cache): keeps its rank
                }
            } else {
                val remainingMs = (budgetMs - (System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val outcome = withTimeoutOrNull(remainingMs) { job.await() }
                val verdict = outcome?.first ?: ProbeVerdict.NOT_PROVEN
                GPStartup.mark("probe", "i" to i, "result" to verdict, "ms" to (outcome?.second ?: remainingMs))
                verdict
            }
        }
    } finally {
        jobs.forEach { it?.cancel() }
    }
    GPStartup.mark("probe_done", "ms" to ((System.nanoTime() - startNs) / 1_000_000L), "proven" to verdicts.count { it == ProbeVerdict.PROVEN })
    return StreamProbePolicy.orderByVerdict(candidates, verdicts)
}

/**
 * Remembers the version that is playing as the last good one for its title, once, after the first
 * progress tick of a real (non-placeholder-length) file. Stores only the stream identity, never a URL.
 */
internal fun HubViewModel.maybeSaveLastGood(session: HubPlaybackSession, posMs: Long, durMs: Long) {
    val meta = session.meta ?: return
    if (session.playbackId == lastGoodSavedPlaybackId) return
    if (posMs <= 0L || durMs <= LAST_GOOD_MIN_DURATION_MS) return
    val activeId = session.activeSourceId ?: return
    // The active stream may have been switched to (in rankedCandidates) or be the launch stream, which can
    // rank outside the top 10 kept for switching.
    val ranked = session.rankedCandidates.firstOrNull { rankedSourceId(it) == activeId }
        ?: session.launchedRanked?.takeIf { rankedSourceId(it) == activeId }
        ?: return
    if (ranked.stream.source == LOCAL_CACHE_SOURCE_LABEL) return
    lastGoodSavedPlaybackId = session.playbackId
    val key = LastGoodStreams.key(meta.mediaType, meta.tmdbId, session.season, session.episode)
    val identity = LastGoodStreams.identityOf(ranked.stream, session.resolvedProvider, System.currentTimeMillis())
    scope.launch(Dispatchers.IO) {
        lastGoodStreamStore.put(key, identity)
        GPStartup.mark("lastgood_saved")
    }
}
