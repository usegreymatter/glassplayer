package com.glassplayer.tv.hub.data

/** A resumable bookmark may only be replaced by a LOWER position after this much real played time in the session. */
internal const val MIN_SESSION_WATCHED_MS = 30_000L

/**
 * THE one rule for whether a playback outcome may be written to Continue Watching (every playback write goes through here).
 *
 * - Never write from a short debrid caching/placeholder slate (it would overwrite the bookmark or mark the title watched).
 * - A stored RESUMABLE bookmark ([isResumableProgress]) is never replaced by a LOWER position unless this session really
 *   played >= [MIN_SESSION_WATCHED_MS] of video ([watchedMs] is accumulated play time, never the position) or the item [ended].
 *   This covers Start over / seek-not-settled / exit-while-buffering without any per-case flags.
 * - A title with no resumable bookmark only ENTERS Continue Watching once [ContinueWatchingPolicy.qualifies]
 *   (completion still writes, so short items can be marked watched).
 * - Otherwise (a resumable bookmark and a higher position) writing is allowed.
 */
internal fun shouldWriteProgress(
    stored: WatchProgressEntry?,
    positionMs: Long,
    durationMs: Long,
    watchedMs: Long,
    ended: Boolean,
    isMovie: Boolean = true,
    expectedRuntimeMin: Int? = null
): Boolean {
    if (durationMs <= 0L) return false
    if (com.glassplayer.tv.isSuspectedDebridPlaceholderClip(isMovie, expectedRuntimeMin, durationMs / 1000.0, videoWidth = 1280)) {
        return false
    }
    if (ended) return true
    if (stored == null || !isResumableProgress(stored)) {
        return ContinueWatchingPolicy.qualifies(positionMs, durationMs) ||
            positionMs * 100.0 / durationMs >= com.glassplayer.tv.COMPLETION_THRESHOLD_PERCENT
    }
    val lower = if (stored.isPercentOnly) {
        positionMs * 100f / durationMs < stored.progressPercent
    } else {
        positionMs < stored.positionMs
    }
    return !lower || watchedMs >= MIN_SESSION_WATCHED_MS
}

/**
 * Accumulates REAL playback time for the current title (only while actually playing: not paused, buffering or seeking).
 * Fed by a 1 s sampler; time counts only between two consecutive "playing" samples, so a gap (app suspended) adds at most
 * [MAX_SAMPLE_GAP_MS]. [beginSession] with the same key keeps accumulating (remount / source switch of one title); a different
 * key resets. The lifecycle owner calls [reset] at player exit (after the exit save read [watchedMs]), profile switch and
 * profile delete, so the next session of the same title starts from zero.
 */
class PlaybackWatchClock {
    private var key: String? = null
    private var watchedMs = 0L
    private var lastSampleMs = -1L
    private var lastPlaying = false

    /** Same key = same session (keeps accumulating); a different key starts fresh. */
    @Synchronized
    fun beginSession(sessionKey: String) {
        if (sessionKey == key) return
        reset()
        key = sessionKey
    }

    /** Clears time AND key, so the next [beginSession] (even of the same title) starts from zero. */
    @Synchronized
    fun reset() {
        key = null
        watchedMs = 0L
        lastSampleMs = -1L
        lastPlaying = false
    }

    @Synchronized
    fun sample(nowMs: Long, playing: Boolean) {
        if (lastSampleMs >= 0L && lastPlaying && playing) {
            watchedMs += (nowMs - lastSampleMs).coerceIn(0L, MAX_SAMPLE_GAP_MS)
        }
        lastSampleMs = nowMs
        lastPlaying = playing
    }

    @Synchronized
    fun watchedMs(): Long = watchedMs

    companion object {
        const val MAX_SAMPLE_GAP_MS = 2_500L
    }
}
