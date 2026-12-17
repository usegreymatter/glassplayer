package com.glassplayer.tv

/**
 * The screen is held awake only while video is actually advancing. Paused, finished and failed
 * sessions release it so Google TV's ambient mode can protect an OLED panel from static frames.
 * Buffering counts as playing, so a network stall never drops into the screensaver.
 */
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

/** Replay after the end must leave the player playing, not paused at 0:00. */
internal fun shouldResumePlayAfterEndedSeek(hasEnded: Boolean): Boolean = hasEnded

internal fun shouldKeepScreenOn(isPaused: Boolean, hasEnded: Boolean, errorMessage: String?): Boolean =
    !isPaused && !hasEnded && errorMessage.isNullOrBlank()
