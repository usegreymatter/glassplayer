package com.glassplayer.tv

/** Same threshold as `WatchProgressEntry.isCompleted` (>= 90 %). */
internal const val COMPLETION_THRESHOLD_PERCENT = 90.0

/**
 * Pressing Next only counts the current episode as finished when it really is: the engine reached the
 * end, or playback is past the normal completion threshold. Skipping early leaves progress as saved.
 */
internal fun nextPressMarksComplete(positionMs: Long, durationMs: Long, hasEnded: Boolean): Boolean =
    hasEnded || (durationMs > 0L && positionMs.toDouble() / durationMs * 100.0 >= COMPLETION_THRESHOLD_PERCENT)

/** The 15 s progress tick saves only while actually playing; pause is flushed by lifecycle events. */
internal fun shouldSaveOnProgressTick(isPaused: Boolean, positionMs: Long, durationMs: Long): Boolean =
    !isPaused && durationMs > 0L && positionMs > 0L

/** Watch Next is republished only on a real position change (or the first time). */
internal fun shouldPublishWatchNext(lastPublishedPosMs: Long?, positionMs: Long): Boolean =
    lastPublishedPosMs == null || kotlin.math.abs(positionMs - lastPublishedPosMs) >= 5_000L

internal enum class ScrobbleAction(val wire: String) { START("start"), PAUSE("pause"), STOP("stop") }
internal enum class ScrobbleEvent { PLAYING, PAUSED, ENDED, EXIT }

/** Pure Trakt scrobble state machine: returns the action to send, or null to send nothing. */
internal fun decideScrobbleAction(event: ScrobbleEvent, last: ScrobbleAction?): ScrobbleAction? = when (event) {
    ScrobbleEvent.PLAYING -> if (last == ScrobbleAction.START) null else ScrobbleAction.START
    ScrobbleEvent.PAUSED -> if (last == ScrobbleAction.START) ScrobbleAction.PAUSE else null
    ScrobbleEvent.ENDED, ScrobbleEvent.EXIT ->
        if (last == null || last == ScrobbleAction.STOP) null else ScrobbleAction.STOP
}

/** Trakt marks an item watched (instead of keeping paused progress) on a stop at or past this. */
private const val TRAKT_STOP_WATCHED_PERCENT = 80.0

/**
 * A pause/stop below [ContinueWatchingPolicy] would create Trakt progress for a title barely sampled,
 * so it is not sent. `start` creates none, and a stop that marks the title watched still goes out.
 */
internal fun shouldSendScrobble(action: ScrobbleAction, positionMs: Long, durationMs: Long): Boolean =
    action == ScrobbleAction.START ||
        com.glassplayer.tv.hub.data.ContinueWatchingPolicy.qualifies(positionMs, durationMs) ||
        (action == ScrobbleAction.STOP && durationMs > 0L &&
            positionMs * 100.0 / durationMs >= TRAKT_STOP_WATCHED_PERCENT)

/**
 * Sends pause/stop scrobbles, remembering the last position `post` sent successfully so a TV left
 * paused never re-posts the same place and overwrites newer progress. Used only from the serial
 * scrobble queue, so it needs no lock.
 */
internal class ScrobbleSender {
    private var lastSentPositionMs: Long? = null

    suspend fun send(action: ScrobbleAction, positionMs: Long, durationMs: Long, post: suspend () -> Boolean): Boolean {
        if (action == ScrobbleAction.START) {
            lastSentPositionMs = null
            return post()
        }
        val last = lastSentPositionMs
        val samePlace = last != null && kotlin.math.abs(positionMs - last) < 1_000L
        val watchedStop = action == ScrobbleAction.STOP && durationMs > 0L &&
            positionMs * 100.0 / durationMs >= TRAKT_STOP_WATCHED_PERCENT
        if (samePlace && !watchedStop) return true
        val ok = post()
        lastSentPositionMs = if (ok) positionMs else null
        return ok
    }
}

/** How long "Press Back again to exit" stays armed. */
internal const val EXIT_CONFIRM_WINDOW_MS = 3_500L

/**
 * True when this Back press leaves the player: paused playback exits at once, otherwise it must follow
 * the press that armed the hint ([armedAtMs]) within [EXIT_CONFIRM_WINDOW_MS]. False means (re)arm.
 */
internal fun backExitsNow(isPaused: Boolean, armedAtMs: Long?, nowMs: Long): Boolean =
    isPaused || (armedAtMs != null && nowMs - armedAtMs <= EXIT_CONFIRM_WINDOW_MS)

/** Replay after the end must leave the player playing, not paused at 0:00. */
internal fun shouldResumePlayAfterEndedSeek(hasEnded: Boolean): Boolean = hasEnded

/**
 * A replacement session (source switch / reconnect) that carries a real live position must not also
 * carry the old percent-only resume fraction, or the fraction seek would rewind it.
 */
internal fun resumeFractionForReplacement(currentFraction: Float?, newStartPosMs: Long): Float? =
    if (newStartPosMs > 0L) null else currentFraction

/**
 * Position/duration to scrobble, or null to send nothing. A valid live reading always wins. Without
 * one, start/pause may fall back to the saved entry; ENDED/EXIT never do (a stale or 0 % stop would
 * be wrong) and are skipped instead.
 */
internal fun scrobblePositionFor(
    event: ScrobbleEvent,
    livePosMs: Long,
    liveDurMs: Long,
    savedPosMs: Long?,
    savedDurMs: Long?
): Pair<Long, Long>? {
    if (liveDurMs > 0L && livePosMs > 0L) return livePosMs to liveDurMs
    if (event == ScrobbleEvent.ENDED || event == ScrobbleEvent.EXIT) return null
    if (savedDurMs != null && savedDurMs > 0L && savedPosMs != null) return savedPosMs to savedDurMs
    return null
}

/** Next-episode progress held back until the next episode actually resolves. */
internal data class StagedNextProgress(
    val tmdbId: Int,
    val season: Int?,
    val episode: Int?,
    val nextSeason: Int,
    val nextEpisode: Int,
    val positionMs: Long,
    val durationMs: Long,
    val markComplete: Boolean,
    val stagedAtMs: Long
)

internal const val STAGED_NEXT_TTL_MS = 120_000L

/** Commit only when the session being launched is exactly the staged next episode, and not stale. */
internal fun shouldCommitStagedNext(
    staged: StagedNextProgress?,
    targetTmdbId: Int?,
    targetSeason: Int?,
    targetEpisode: Int?,
    nowMs: Long
): Boolean = staged != null &&
    targetTmdbId == staged.tmdbId &&
    targetSeason == staged.nextSeason &&
    targetEpisode == staged.nextEpisode &&
    nowMs - staged.stagedAtMs in 0..STAGED_NEXT_TTL_MS

/**
 * The screen is held awake only while video is actually advancing. Paused, finished and failed
 * sessions release it so Google TV's ambient mode can protect an OLED panel from static frames.
 * Buffering counts as playing, so a network stall never drops into the screensaver.
 */
internal fun shouldKeepScreenOn(isPaused: Boolean, hasEnded: Boolean, errorMessage: String?): Boolean =
    !isPaused && !hasEnded && errorMessage.isNullOrBlank()

/**
 * Tracks the newest engine of one playback request so the exit scrobble never reads a released
 * engine after a Media3<->MPV handoff. [capture] stores a snapshot taken just before an engine is
 * released; it only counts while that engine is still the current one.
 */
internal class EngineExitProbe<E : Any> {
    private var current: E? = null
    private var snapshotOwner: E? = null
    private var snapshot: Pair<Long, Long>? = null

    @Synchronized fun attach(engine: E) {
        if (engine !== current) {
            current = engine
            snapshotOwner = null
            snapshot = null
        }
    }

    @Synchronized fun capture(engine: E, positionMs: Long, durationMs: Long) {
        if (engine !== current) return
        val existing = snapshot
        if (snapshotOwner === engine && existing != null &&
            existing.first > 0L && existing.second > 0L &&
            (positionMs <= 0L || durationMs <= 0L)
        ) {
            return
        }
        snapshotOwner = engine
        snapshot = positionMs to durationMs
    }

    /**
     * Atomically reads the live position, records it when positive, and only then releases [engine].
     * [release] runs in a `finally` block so the engine is never leaked if [readLive] throws.
     */
    @Synchronized fun captureBeforeRelease(
        engine: E,
        readLive: (E) -> Pair<Long, Long>,
        release: (E) -> Unit
    ): Pair<Long, Long>? {
        var captured: Pair<Long, Long>? = null
        try {
            if (engine === current) {
                val live = readLive(engine)
                if (live.first > 0L && live.second > 0L) {
                    capture(engine, live.first, live.second)
                    captured = live
                } else {
                    val snap = snapshot
                    captured = if (snap != null && snapshotOwner === engine &&
                        snap.first > 0L && snap.second > 0L
                    ) {
                        snap
                    } else {
                        null
                    }
                }
            }
        } finally {
            release(engine)
        }
        return captured
    }

    @Synchronized fun read(live: (E) -> Pair<Long, Long>): Pair<Long, Long>? {
        val cur = current ?: return null
        val snap = snapshot
        return if (snap != null && snapshotOwner === cur) snap else live(cur)
    }
}

/** A loaded live duration that looks like a debrid placeholder must not be masked by a saved entry. */
internal fun liveDurationIsPlaceholder(isMovie: Boolean, runtimeMin: Int?, durMs: Long): Boolean =
    durMs > 0L && isSuspectedDebridPlaceholderClip(isMovie, runtimeMin, durMs / 1000.0, 1280)

/**
 * Bounded retry for the scrobble start: [attempt] returns true when handled (sent / nothing to do),
 * false when only blocked by missing measurements. Returns whether it was ever handled.
 */
internal suspend fun retryScrobbleUntilHandled(
    maxAttempts: Int,
    delayMs: Long,
    attempt: () -> Boolean
): Boolean {
    repeat(maxAttempts) {
        if (attempt()) return true
        kotlinx.coroutines.delay(delayMs)
    }
    return false
}
