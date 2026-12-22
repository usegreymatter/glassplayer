package com.glassplayer.tv.hub.voice

import android.media.AudioDeviceInfo
import com.glassplayer.tv.hub.voice.VoiceAudioCapture.CaptureResult
import java.io.ByteArrayOutputStream
import kotlin.math.max

/** What the capture loop needs from an open, recording microphone. */
internal interface MicSource {
    /** Non-blocking: samples read, 0 when nothing is buffered, negative on error. */
    fun read(buf: ShortArray): Int

    /** [AudioDeviceInfo] type of the routed input, or null while unknown. */
    fun routedDeviceType(): Int?

    fun release()

    /** Opens and starts a replacement recorder; false if that failed. */
    fun recreate(): Boolean
}

internal interface CaptureClock {
    fun nowMs(): Long
    fun sleep(ms: Long)
}

/**
 * Diagnostics for one capture. [firstAudioMs] is the time from the start of the read loop to the first
 * recorded frame that was not all zero, [firstSpeechMs] to the first such frame at or above the speech
 * threshold; both restart when a late remote replaces the built-in mic.
 */
data class CaptureStats(
    val routedDeviceType: Int?,
    val connectWaitMs: Long,
    val peakRms: Double,
    val firstAudioMs: Long? = null,
    val firstSpeechMs: Long? = null
)

/**
 * The capture read loop: mic-ready gate, speech VAD, watchdogs and WAV encoding.
 *
 * On a TV the capture is "connecting" until the routed device is known and is not the built-in mic;
 * audio read while connecting is discarded. After [connectTimeoutMs] without a switch it goes live
 * on the built-in mic, where speech must exceed 1.5 x the noise floor (a low percentile of the frame
 * levels) heard while connecting. A capture that leaves the remote drops what it reads, and gives up
 * if it stays away for [zeroFrameWatchdogMs] before any speech.
 *
 * [onMicLive] fires at most once per capture. Off a TV, and on the built-in-mic fallback, that is at
 * the switch. On a TV that switched to the remote the loop is live at the switch (the watchdogs keep
 * their timing) but the cue waits for the first frame that is not all zero, which a Bluetooth remote
 * may delay by seconds; that frame is kept in the recording.
 */
internal class MicCaptureLoop(
    private val source: MicSource,
    private val clock: CaptureClock,
    private val isTv: Boolean,
    private val rmsSpeechThreshold: Double,
    private val silenceVadMs: Long,
    private val maxCaptureMs: Long,
    private val zeroFrameWatchdogMs: Long,
    private val connectTimeoutMs: Long = CONNECT_TIMEOUT_MS
) {
    private val buf = ShortArray(VoiceAudioCapture.SAMPLE_RATE_HZ / 25)
    private val pcm = ByteArrayOutputStream()
    private var liveMs: Long? = null
    private var fallbackLive = false
    private var threshold = rmsSpeechThreshold
    private val connectRms = mutableListOf<Double>()
    private var connectWaitMs = 0L
    private var peakRms = 0.0
    private var routeType: Int? = null
    private var routeRetries = 0
    private var nonZeroFrameSeen = false
    private var cueSent = false
    private var cuePending = false
    private var speechStarted = false
    private var firstAudioMs: Long? = null
    private var firstSpeechMs: Long? = null
    private var lastSpeechMs = 0L
    private var offRemoteSinceMs: Long? = null
    private var backOnRemoteMs = 0L

    fun run(
        isActive: () -> Boolean,
        stopRequested: () -> Boolean,
        onAmplitude: ((Double) -> Unit)?,
        onMicLive: (() -> Unit)?
    ): CaptureResult {
        val startMs = clock.nowMs()
        try {
            while (isActive() && !stopRequested()) {
                routeType = source.routedDeviceType()
                val now = clock.nowMs()
                val remote = routeType.isRemote()
                val since = liveMs

                if (since == null) {
                    connectWaitMs = now - startMs
                    val switched = isTv && remote
                    val timedOut = isTv && !remote && connectWaitMs >= connectTimeoutMs
                    if (!isTv || switched || timedOut) {
                        if (switched) drain()
                        if (timedOut) {
                            fallbackLive = true
                            threshold = fallbackThreshold()
                        }
                        liveMs = clock.nowMs()
                        // A remote may deliver all-zero frames for a while: the cue waits for real sound.
                        if (isTv && switched) cuePending = true else sendCue(onMicLive)
                        continue
                    }
                } else {
                    if (fallbackLive && remote && !speechStarted) {
                        // The remote arrived late: forget the built-in mic and start over.
                        drain()
                        pcm.reset()
                        peakRms = 0.0
                        firstAudioMs = null
                        firstSpeechMs = null
                        nonZeroFrameSeen = false
                        fallbackLive = false
                        threshold = rmsSpeechThreshold
                        liveMs = clock.nowMs()
                        continue
                    }
                    if (now - since >= maxCaptureMs) break
                    if (fallbackLive && !speechStarted && now - since >= FALLBACK_NO_SPEECH_MS) break
                    if (offRemoteSinceMs != null && remote) {
                        // Back on the remote: what is still buffered was heard on the other input.
                        drain()
                        offRemoteSinceMs = null
                        backOnRemoteMs = now
                        continue
                    }
                }

                val count = source.read(buf)
                val readMs = clock.nowMs()
                val live = liveMs

                if (count < 0) {
                    val canRetry = routeRetries < VoiceAudioCapture.MAX_ROUTE_RETRIES &&
                        (live == null || readMs - live < zeroFrameWatchdogMs)
                    if (canRetry) {
                        routeRetries++
                        source.release()
                        clock.sleep(120)
                        if (!isActive() || stopRequested()) break
                        if (source.recreate()) continue
                    }
                    return CaptureResult.FallbackToSpeechRecognizer("AudioRecord read error ($count)")
                }

                if (live == null) {
                    if (count == 0) clock.sleep(15)
                    // Mic-open zeros say nothing about the room.
                    else if (!VoiceAudioCapture.isAllZero(buf, count)) connectRms.add(VoiceAudioCapture.computeRms(buf, count))
                    continue
                }

                // On a TV a recreated recorder may be back on the built-in input: drop what is not the remote's.
                // This comes first: a dropped frame must not count as audio for the watchdog below.
                if (isTv && !fallbackLive && !(remote && source.routedDeviceType().isRemote())) {
                    val offSince = offRemoteSinceMs ?: readMs.also { offRemoteSinceMs = it }
                    if (speechStarted) {
                        if (count > 0 && readMs - lastSpeechMs >= silenceVadMs) break
                    } else if (readMs - offSince >= zeroFrameWatchdogMs) {
                        return CaptureResult.FallbackToSpeechRecognizer(
                            "Input stayed off the remote mic for ${zeroFrameWatchdogMs}ms"
                        )
                    }
                    if (count == 0) clock.sleep(15)
                    continue
                }

                val watchdogExpired = !nonZeroFrameSeen && readMs - max(live, backOnRemoteMs) >= zeroFrameWatchdogMs
                if (count == 0) {
                    if (watchdogExpired) {
                        return CaptureResult.FallbackToSpeechRecognizer(
                            "No audio frames delivered within ${zeroFrameWatchdogMs}ms"
                        )
                    }
                    clock.sleep(15)
                    continue
                }
                val audible = !VoiceAudioCapture.isAllZero(buf, count)
                if (audible) {
                    nonZeroFrameSeen = true
                    if (firstAudioMs == null) firstAudioMs = readMs - startMs
                    if (cuePending) sendCue(onMicLive)
                } else if (watchdogExpired) {
                    return CaptureResult.FallbackToSpeechRecognizer(
                        "Only silent/zero frames delivered within ${zeroFrameWatchdogMs}ms (BLE remote watchdog)"
                    )
                }

                pcm.write(VoiceAudioCapture.shortsToLittleEndianBytes(buf, count))
                val rms = VoiceAudioCapture.computeRms(buf, count)
                peakRms = max(peakRms, rms)
                onAmplitude?.invoke(rms)

                if (rms >= threshold) {
                    speechStarted = true
                    lastSpeechMs = readMs
                    if (firstSpeechMs == null) firstSpeechMs = readMs - startMs
                } else if (speechStarted && readMs - lastSpeechMs >= silenceVadMs) {
                    break
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            return CaptureResult.FallbackToSpeechRecognizer("Capture error: ${e.message ?: e.javaClass.simpleName}")
        }
        return result(stopRequested())
    }

    private fun Int?.isRemote() =
        this != null && this != AudioDeviceInfo.TYPE_UNKNOWN && this != AudioDeviceInfo.TYPE_BUILTIN_MIC

    val stats: CaptureStats get() = CaptureStats(routeType, connectWaitMs, peakRms, firstAudioMs, firstSpeechMs)

    /** The cue, once per capture: never twice, and never when the remote only ever delivered zeros. */
    private fun sendCue(onMicLive: (() -> Unit)?) {
        if (cueSent) return
        cueSent = true
        cuePending = false
        onMicLive?.invoke()
    }

    /** From the noise floor, not the peak: one click or early words must not put speech out of reach. */
    private fun fallbackThreshold(): Double {
        val sorted = connectRms.sorted()
        if (sorted.isEmpty()) return rmsSpeechThreshold
        val floor = sorted[sorted.size * FALLBACK_FLOOR_PERCENTILE / 100]
        return max(rmsSpeechThreshold, Math.nextUp(floor * FALLBACK_PEAK_FACTOR))
    }

    /** Discards everything already buffered: it may predate the route switch. */
    private fun drain() {
        var reads = 0
        while (reads++ < MAX_DRAIN_READS && source.read(buf) == buf.size) Unit
    }

    private fun result(stopped: Boolean): CaptureResult {
        val bytes = pcm.toByteArray()
        val noSpeech = CaptureResult.Failed("Didn't catch any speech. Speak clearly and try again.", stats)
        if (stopped && bytes.isEmpty()) return CaptureResult.StoppedBeforeAudio
        if (fallbackLive && !speechStarted) return noSpeech
        if (bytes.isEmpty() || !nonZeroFrameSeen) {
            return CaptureResult.FallbackToSpeechRecognizer("Captured audio contained no speech frames")
        }
        if (durationMs(bytes) < VoiceAudioCapture.MIN_CAPTURE_MS || !speechStarted) return noSpeech

        // Every word counts: only the end is trimmed, with a wider lead-in/lead-out padding.
        val trimmed = VoiceAudioCapture.trimSilence(
            pcmBytes = bytes,
            rmsThreshold = threshold,
            paddingMs = TRIM_PADDING_MS,
            trimStart = false
        )
// TRIM_PADDING_MS is declared in the companion object below.
        return CaptureResult.AudioWav(
            wavBytes = VoiceAudioCapture.encodeWav(trimmed),
            durationMs = durationMs(trimmed),
            peakRms = peakRms,
            stats = stats
        )
    }

    private fun durationMs(bytes: ByteArray): Long =
        (bytes.size.toLong() / VoiceAudioCapture.BYTES_PER_SAMPLE) * 1000L / VoiceAudioCapture.SAMPLE_RATE_HZ

    companion object {
        const val CONNECT_TIMEOUT_MS = 3_000L
        const val FALLBACK_NO_SPEECH_MS = 5_000L
        const val FALLBACK_PEAK_FACTOR = 1.5
        private const val FALLBACK_FLOOR_PERCENTILE = 20
        private const val MAX_DRAIN_READS = 64

        /** Lead-in and lead-out padding kept around the heard speech when only the end is trimmed. */
        private const val TRIM_PADDING_MS = 400
    }
}
