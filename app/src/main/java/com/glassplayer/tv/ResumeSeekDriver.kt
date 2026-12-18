package com.glassplayer.tv

import androidx.media3.exoplayer.SeekParameters

/** The few player calls the resume sequence needs; Media3Engine adapts the real ExoPlayer to it. */
interface ResumeSeekPort {
    /** Sets the media item; [startPositionMs] is null when there is a resume seek to do later. */
    fun setMediaItem(startPositionMs: Long?)
    fun prepare()
    fun setSeekParameters(params: SeekParameters)
    fun seekTo(positionMs: Long)
}

/**
 * Call order for resuming playback on the previous keyframe.
 *
 * Media3 applies SeekParameters only through MediaPeriod.getAdjustedSeekPositionUs of an already prepared
 * playing period; a start position given to setMediaItem, or a seekTo issued before prepare(), is an exact
 * initial position. So with a resume point: setMediaItem(no start) -> prepare() -> once the first real
 * timeline arrives (period prepared; at the latest first READY) setSeekParameters(PREVIOUS_SYNC) and one
 * seekTo(resume). At first READY the scrub tolerance replaces PREVIOUS_SYNC.
 */
class ResumeSeekDriver(
    private val port: ResumeSeekPort,
    private val resumeMs: Long,
    private val scrubParams: SeekParameters,
    private val onResumeSeek: (targetMs: Long, landedMs: Long) -> Unit = { _, _ -> }
) {
    private val hasResume = resumeMs > 0L
    private var seeked = false
    private var readyHandled = false

    fun start() {
        port.setMediaItem(if (hasResume) null else 0L)
        port.prepare()
    }

    /** [prepared]: the timeline is non-empty, not a placeholder and its duration is known. */
    fun onTimeline(prepared: Boolean) {
        if (prepared) seekOnce()
    }

    /** First STATE_READY only; later calls are ignored. [positionMs]/[durationMs] are read from the player. */
    fun onReady(positionMs: () -> Long, durationMs: () -> Long) {
        if (readyHandled) return
        readyHandled = true
        seekOnce() // no earlier hook fired
        val landed = positionMs()
        if (hasResume) onResumeSeek(resumeMs, landed)
        // Safety net: only when the stream still sits near 0 after the seek
        val dur = durationMs()
        if (hasResume && resumeMs > SAFETY_MIN_MS && landed < SAFETY_NEAR_ZERO_MS &&
            (dur <= 0L || resumeMs < dur - 5_000L)
        ) {
            port.seekTo(resumeMs)
        }
        port.setSeekParameters(scrubParams)
    }

    private fun seekOnce() {
        if (!hasResume || seeked) return
        seeked = true
        port.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
        port.seekTo(resumeMs)
    }

    private companion object {
        const val SAFETY_MIN_MS = 15_000L
        const val SAFETY_NEAR_ZERO_MS = 5_000L
    }
}
