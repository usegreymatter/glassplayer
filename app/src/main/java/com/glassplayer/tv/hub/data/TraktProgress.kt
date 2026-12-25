package com.glassplayer.tv.hub.data

/**
 * Trakt `/sync/playback` only reports a percentage; it never knows the real file duration.
 * Pulled entries therefore carry [TRAKT_PERCENT_ONLY_DURATION_MS] (in :shared) with
 * `positionMs = percent * 1000`, and the percentage is converted to real milliseconds only once the
 * player knows the actual duration.
 *
 * Heuristic (also heals data written by v8.9.1 and older, which stored the same marker): an entry whose
 * `durationMs` is exactly 100_000 is percent-only. Real playback entries store the engine duration in
 * ms, and an exactly 100.000 s media file is vanishingly unlikely; the next real save overwrites it.
 */
internal val WatchProgressEntry.isPercentOnly: Boolean
    get() = percentOnly ?: (durationMs == TRAKT_PERCENT_ONLY_DURATION_MS)

/** Where to start playback: an absolute position, or a fraction to apply once the duration is known. */
internal data class ResumePlan(val startPosMs: Long, val fraction: Float?) {
    companion object {
        val NONE = ResumePlan(0L, null)
    }
}

/** Saved positions below this are never rewound (the user barely started). */
internal const val RESUME_REWIND_MIN_POSITION_MS = 10_000L

/** Backs a saved absolute position up by [rewindMs], clamped >= 0; short positions are left alone. */
internal fun rewoundResumePosition(positionMs: Long, rewindMs: Long): Long =
    if (rewindMs <= 0L || positionMs < RESUME_REWIND_MIN_POSITION_MS) positionMs
    else (positionMs - rewindMs).coerceAtLeast(0L)

/** An absolute saved position must be past this to count as "started" (otherwise playback begins at 0:00). */
internal const val RESUME_MIN_POSITION_MS = 15_000L

/**
 * THE one resumability rule, shared by Continue Watching ([WatchProgressStore.isResumable]), the detail
 * Resume label and [planResume]: started, not finished, and playback would really start past 0:00.
 * Absolute entries need a position past [minPositionMs]; Trakt percent-only entries need
 * [WatchProgressStore.MIN_CONTINUE_PERCENT] since they carry no real position.
 */
internal fun isResumableProgress(entry: WatchProgressEntry, minPositionMs: Long = RESUME_MIN_POSITION_MS): Boolean {
    if (entry.durationMs <= 0L || entry.isCompleted) return false
    return if (entry.isPercentOnly) {
        entry.progressPercent >= WatchProgressStore.MIN_CONTINUE_PERCENT
    } else {
        entry.positionMs > minPositionMs
    }
}

/** [rewindMs] applies to the absolute-position path only; Trakt percent-only resumes are not rewound. */
internal fun planResume(saved: WatchProgressEntry?, minPositionMs: Long, rewindMs: Long = 0L): ResumePlan {
    if (saved == null || !isResumableProgress(saved, minPositionMs)) return ResumePlan.NONE
    return if (saved.isPercentOnly) {
        ResumePlan(0L, saved.progressPercent / 100f)
    } else {
        ResumePlan(rewoundResumePosition(saved.positionMs, rewindMs), null)
    }
}

/**
 * Launch-time resume decision. [startFromBeginning] ("Start over") plays from 0:00 for THIS launch only;
 * it never touches the store, so a failed or cancelled resolve leaves the bookmark intact and the
 * entry is only replaced by normal progress saving once playback actually runs.
 */
internal fun resumePlanFor(saved: WatchProgressEntry?, startFromBeginning: Boolean, rewindMs: Long): ResumePlan =
    if (startFromBeginning) ResumePlan.NONE else planResume(saved, RESUME_MIN_POSITION_MS, rewindMs)

internal fun resumePositionForFraction(fraction: Float, realDurationMs: Long): Long =
    if (realDurationMs <= 0L) 0L else (fraction.coerceIn(0f, 1f).toDouble() * realDurationMs).toLong()

/**
 * A TV left paused re-saves the same place with a fresh time; keep the stored `updatedAtMs` so a
 * genuinely newer remote entry (e.g. from the phone) still wins. Any real change keeps the new time.
 */
internal fun keepTimeIfUnmoved(stored: WatchProgressEntry?, entry: WatchProgressEntry): WatchProgressEntry =
    if (stored != null && !stored.isPercentOnly && stored.durationMs == entry.durationMs &&
        kotlin.math.abs(entry.positionMs - stored.positionMs) < 1_000L && !entry.isCompleted
    ) entry.copy(updatedAtMs = stored.updatedAtMs) else entry

/**
 * Trakt may replace a local entry only when it is genuinely newer. Pulled entries without a real
 * `paused_at` carry `updatedAtMs = 0`, so a local entry always wins over them.
 */
internal fun shouldAcceptTraktEntry(local: WatchProgressEntry?, pulled: WatchProgressEntry): Boolean =
    local == null || pulled.updatedAtMs > local.updatedAtMs

/**
 * Enriches Trakt-pulled Continue Watching entries with TMDB artwork. Reuses non-blank art already on
 * [entries] or returned by [existingLookup] first, fetches remaining missing poster/backdrop paths via
 * [fetchArt] deduped by `(mediaType, tmdbId)`, tolerates lookup failures, and never overwrites non-blank art.
 */
suspend fun enrichTraktProgressArt(
    entries: List<WatchProgressEntry>,
    existingLookup: (WatchProgressEntry) -> WatchProgressEntry?,
    fetchArt: suspend (mediaType: String, tmdbId: Int) -> Pair<String?, String?>?
): List<WatchProgressEntry> {
    if (entries.isEmpty()) return entries
    val fetched = HashMap<Pair<String, Int>, Pair<String?, String?>?>()
    return entries.map { entry ->
        val local = try {
            existingLookup(entry)
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        var poster = entry.posterPath?.takeIf { it.isNotBlank() }
            ?: local?.posterPath?.takeIf { it.isNotBlank() }
        var backdrop = entry.backdropPath?.takeIf { it.isNotBlank() }
            ?: local?.backdropPath?.takeIf { it.isNotBlank() }
        if ((poster == null || backdrop == null) && entry.tmdbId > 0 && entry.mediaType.isNotBlank()) {
            val type = entry.mediaType.lowercase()
            val key = type to entry.tmdbId
            val art = if (fetched.containsKey(key)) fetched[key] else {
                val lookedUp = try {
                    fetchArt(type, entry.tmdbId)
                } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                fetched[key] = lookedUp
                lookedUp
            }
            if (poster == null) poster = art?.first?.takeIf { it.isNotBlank() }
            if (backdrop == null) backdrop = art?.second?.takeIf { it.isNotBlank() }
        }
        val finalPoster = poster ?: entry.posterPath
        val finalBackdrop = backdrop ?: entry.backdropPath
        if (finalPoster == entry.posterPath && finalBackdrop == entry.backdropPath) entry
        else entry.copy(posterPath = finalPoster, backdropPath = finalBackdrop)
    }
}
