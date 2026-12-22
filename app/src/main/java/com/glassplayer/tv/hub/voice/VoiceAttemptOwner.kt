package com.glassplayer.tv.hub.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Whatever is holding the microphone for us. */
internal interface VoiceMic {
    /** "Done": deliver what was heard so far. */
    fun finishListening()

    /** Gives the microphone up for good. */
    fun release()
}

/**
 * One listen, from the trigger to its outcome. [id] is its token, [profileGeneration] is whose it is, and
 * every coroutine working for it is a child of [job].
 */
internal class VoiceAttempt(
    val id: Long,
    val path: VoicePath,
    val profileGeneration: Long,
    val job: Job,
    private val startMs: Long
) {
    var micOpenedMs: Long? = null
    var speech: Boolean? = if (path == VoicePath.SYSTEM_ACTIVITY) null else false
    var stopRequested = false

    /** Google's screen was opened for this listen. Its result can still arrive while we are paused. */
    var screenShown = false
    internal var reported = false

    var micClosedMs: Long? = null
    var stats: CaptureStats? = null

    /** When the "Speak now" cue went out, and how long the transcription took. Both are timings only. */
    var cueMs: Long? = null
    var sttMs: Long? = null

    fun openForMs(nowMs: Long): Long = (micClosedMs ?: nowMs) - (micOpenedMs ?: startMs)
}

/**
 * The single owner of listening. At most one attempt and one mic exist. Anything that comes back later
 * (a callback, a delayed relisten, a transcript, an activity result) may act only while [owns] is true.
 * Main thread only.
 */
internal class VoiceAttemptOwner(
    private val profileGeneration: () -> Long,
    private val clock: () -> Long,
    private val parent: Job? = null,
    private val report: (VoiceAttempt, openForMs: Long, error: String?) -> Unit
) {
    var current: VoiceAttempt? = null
        private set
    private var mic: VoiceMic? = null
    private var lastId = 0L

    /** Ends whatever was listening, then starts a new attempt for the active profile. */
    fun begin(path: VoicePath): VoiceAttempt {
        end("superseded")
        return VoiceAttempt(++lastId, path, profileGeneration(), SupervisorJob(parent), clock()).also { current = it }
    }

    fun owns(attempt: VoiceAttempt): Boolean =
        current === attempt && attempt.profileGeneration == profileGeneration()

    /** For callbacks of one particular mic: a replaced recognizer of the same attempt is stale too. */
    fun owns(attempt: VoiceAttempt, from: VoiceMic): Boolean = mic === from && owns(attempt)

    /** The attempt [token] stands for, or null once it is over or belongs to another viewer. */
    fun attempt(token: Long): VoiceAttempt? = current?.takeIf { it.id == token && owns(it) }

    /** Releases any earlier mic first. Null when [attempt] is stale or nothing could be opened. */
    fun <M : VoiceMic> open(attempt: VoiceAttempt, create: () -> M?): M? {
        if (!owns(attempt)) return null
        releaseMic()
        return create()?.also { mic = it }
    }

    fun finishListening() {
        current?.stopRequested = true
        mic?.finishListening()
    }

    /** Listening is over but the answer is still being worked on: mic off, outcome logged, job kept. */
    fun heard(attempt: VoiceAttempt, error: String? = null) {
        if (!owns(attempt)) return
        releaseMic()
        reportOnce(attempt, error)
    }

    /** Mic off now, outcome logged later (by [heard] or [finish]) once it is known. */
    fun micOff(attempt: VoiceAttempt) {
        if (!owns(attempt)) return
        attempt.micClosedMs = clock()
        releaseMic()
    }

    /** True once, for the attempt that still owns the listen; only then may its outcome be acted on. */
    fun finish(attempt: VoiceAttempt, error: String? = null): Boolean {
        if (!owns(attempt)) return false
        end(error)
        return true
    }

    /** Ends the current attempt: mic released, its coroutines cancelled, later results dropped. */
    fun end(error: String?) {
        val attempt = current ?: return
        current = null
        releaseMic()
        attempt.job.cancel()
        reportOnce(attempt, error)
    }

    /** We were paused. Google's screen pauses us just by opening, so a listen it holds stays. */
    fun endForBackground(error: String?) {
        if (current?.screenShown != true) end(error)
    }

    /** Releases the mic, waits [pause], then reopens only if [attempt] still owns the listen. */
    fun relisten(
        scope: CoroutineScope,
        attempt: VoiceAttempt,
        pause: suspend () -> Unit,
        reopen: () -> Unit,
        stopped: () -> Unit
    ) {
        if (!owns(attempt)) return
        releaseMic()
        scope.launch(attempt.job) {
            pause()
            if (!owns(attempt)) return@launch
            if (attempt.stopRequested) stopped() else reopen()
        }
    }

    private fun releaseMic() {
        val open = mic
        mic = null
        open?.release()
    }

    private fun reportOnce(attempt: VoiceAttempt, error: String?) {
        if (attempt.reported) return
        attempt.reported = true
        report(attempt, attempt.openForMs(clock()), error)
    }
}
