package com.glassplayer.tv

import androidx.media3.exoplayer.SeekParameters

/** The few player calls the resume sequence needs; Media3Engine adapts the real ExoPlayer to it. */
interface ResumeSeekPort {
    /** Sets the media item; [startPositionMs] is null when there is a resume seek to do later. */
    fun setMediaItem(startPositionMs: Long?)
    fun prepare()
    fun setSeekParameters(params: SeekParameters)
    fun seekTo(positionMs: Long)
    fun setPlayWhenReady(playWhenReady: Boolean)
}

/**
 * A real (non-empty, non-placeholder) timeline means the period is prepared and a seek is valid. The duration may
 * legitimately be unset (live / unknown-length streams): requiring it would defer the resume seek to first READY.
 */
fun isTimelinePrepared(isEmpty: Boolean, isPlaceholder: Boolean): Boolean = !isEmpty && !isPlaceholder

/**
 * Call order for resuming playback on the previous keyframe.
 *
 * INVARIANT: while a resume seek is pending, the engine's reported position == the resume target and nothing
 * is rendered or heard at 0. Therefore (a) the port is held at playWhenReady=false from before prepare() until
 * after the deferred seekTo(), and (b) every position read goes through [effectivePositionMs] and every
 * playWhenReady read/write goes through [intent]/[setIntent] (the held player value is not the caller's intent).
 *
 * Media3 applies SeekParameters only through MediaPeriod.getAdjustedSeekPositionUs of an already prepared
 * playing period; a start position given to setMediaItem, or a seekTo issued before prepare(), is an exact
 * initial position. So with a resume point: hold(false) -> setMediaItem(no start) -> prepare() -> once the first
 * real timeline arrives (period prepared; at the latest first READY) setSeekParameters(PREVIOUS_SYNC),
 * seekTo(resume), then restore the caller's playWhenReady. At first READY the scrub tolerance replaces
 * PREVIOUS_SYNC.
 */
class ResumeSeekDriver(
    private val port: ResumeSeekPort,
    private val resumeMs: Long,
    private val scrubParams: SeekParameters,
    initialPlayWhenReady: Boolean = true,
    private val onResumeSeek: (targetMs: Long, landedMs: Long) -> Unit = { _, _ -> }
) {
    private val hasResume = resumeMs > 0L
    private var seeked = false
    private var cancelled = false
    private var readyHandled = false

    /** The caller's latest playWhenReady wish (never the held player value). */
    var intent: Boolean = initialPlayWhenReady
        private set

    /** True from start() until the deferred resume seek is issued or cancelled. */
    val pending: Boolean get() = hasResume && !seeked && !cancelled

    /** The position to report: the resume target while the seek is pending, else the player's own position. */
    fun effectivePositionMs(playerPosMs: Long): Long = if (pending) resumeMs else playerPosMs

    fun start() {
        // With a resume point hold the port silent before prepare so nothing renders/plays at 0.
        port.setPlayWhenReady(if (hasResume) false else intent)
        port.setMediaItem(if (hasResume) null else 0L)
        port.prepare()
    }

    /** Caller intent (play/pause). While the resume seek is pending it is only recorded, never pushed. */
    fun setIntent(playWhenReady: Boolean) {
        intent = playWhenReady
        if (!pending) port.setPlayWhenReady(playWhenReady)
    }

    /** The player changed playWhenReady itself (e.g. audio focus). Recorded unless it is our own hold. */
    fun onPlayerPlayWhenReady(playWhenReady: Boolean) {
        if (!pending) intent = playWhenReady
    }

    /**
     * The user seeks manually while pending: no resume seek, restore the intent. Callers must issue their own
     * seekTo/setMediaItem BEFORE this so the player is never un-held while still positioned at 0.
     * [restoreIntent] is false on release(): a released engine must not start playing again.
     */
    fun cancelPending(restoreIntent: Boolean = true) {
        if (!pending) return
        cancelled = true
        if (restoreIntent) port.setPlayWhenReady(intent)
    }

    /** [prepared]: see [isTimelinePrepared]. */
    fun onTimeline(prepared: Boolean) {
        if (prepared) seekOnce()
    }

    /** First STATE_READY only; later calls are ignored. [positionMs]/[durationMs] are read from the player. */
    fun onReady(positionMs: () -> Long, durationMs: () -> Long) {
        if (readyHandled) return
        readyHandled = true
        seekOnce() // no earlier hook fired
        if (seeked) {
            val landed = positionMs()
            onResumeSeek(resumeMs, landed)
            // Safety net: only when the stream still sits near 0 after the seek
            val dur = durationMs()
            if (resumeMs > SAFETY_MIN_MS && landed < SAFETY_NEAR_ZERO_MS &&
                (dur <= 0L || resumeMs < dur - 5_000L)
            ) {
                port.seekTo(resumeMs)
            }
        }
        port.setSeekParameters(scrubParams)
    }

    private fun seekOnce() {
        if (!hasResume || seeked || cancelled) return
        seeked = true
        port.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
        port.seekTo(resumeMs)
        port.setPlayWhenReady(intent) // the caller's latest intent, e.g. paused while pending stays paused
    }

    private companion object {
        const val SAFETY_MIN_MS = 15_000L
        const val SAFETY_NEAR_ZERO_MS = 5_000L
    }
}
