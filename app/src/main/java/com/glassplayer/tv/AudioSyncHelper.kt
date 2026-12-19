package com.glassplayer.tv

import android.content.Context
import android.media.AudioManager
import kotlin.math.roundToInt

/**
 * Coarse audio output route categories used to remember per-output lip-sync offsets
 * and offer sensible one-tap delay presets.
 */
enum class AudioOutputType(val displayName: String, val presetDelayMs: Int) {
    TV_SPEAKERS("TV Speakers", 0),
    BLUETOOTH("Bluetooth", -150),
    HDMI_AVR("Soundbar / HDMI", -80),
    WIRED_HEADPHONES("Headphones", 0),
    USB_AUDIO("USB Audio", 0),
}

/**
 * Pure, JVM-testable helpers for audio output detection, delay clamping/rounding,
 * 2-tap lip-sync calibration math, and plain-English status badges.
 */
object AudioSyncHelper {

    const val MIN_DELAY_MS = -5000
    const val MAX_DELAY_MS = 5000

    /**
     * Detects the highest-priority connected audio output route.
     * Priority: Bluetooth (A2DP/SCO/BLE) > eARC / ARC (plain HDMI alone is the TV itself, not a soundbar) > USB Audio > Wired Headphones > TV Speakers.
     * Falls back safely to [AudioOutputType.TV_SPEAKERS] if the audio service is unavailable.
     */
    fun detectOutputType(context: Context): AudioOutputType {
        return try {
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return AudioOutputType.TV_SPEAKERS
            val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            classifyOutputDeviceTypes(devices.map { it.type })
        } catch (_: Throwable) {
            AudioOutputType.TV_SPEAKERS
        }
    }

    /**
     * Pure classification of [AudioDeviceInfo] type codes into an [AudioOutputType].
     * Exposed separately so output priority rules can be unit-tested on JVM.
     */
    fun classifyOutputDeviceTypes(deviceTypes: Iterable<Int>, cecPresent: Boolean = false): AudioOutputType =
        AudioOutputClass.classify(deviceTypes, cecPresent).toOutputType()

    /**
     * Clamps [delayMs] to [[MIN_DELAY_MS], [MAX_DELAY_MS]] and rounds to the nearest [stepMs] increment.
     */
    fun clampAndRoundDelayMs(delayMs: Int, stepMs: Int = 25): Int {
        val clamped = delayMs.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
        if (stepMs <= 1) return clamped
        val rounded = (clamped.toDouble() / stepMs).roundToInt() * stepMs
        return rounded.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
    }

    /**
     * Computes the audio delay adjustment (in ms) from a 2-tap calibration:
     * - [visualTapMs]: timestamp when the user saw lips move / a clap.
     * - [audioTapMs]: timestamp when the user heard the matching sound.
     *
     * If sound arrived late (`audioTapMs > visualTapMs`), returns a negative delta to pull audio earlier.
     * If sound arrived early (`audioTapMs < visualTapMs`), returns a positive delta to push audio later.
     * Result is clamped to [[MIN_DELAY_MS], [MAX_DELAY_MS]] and rounded to the nearest 25ms.
     */
    fun computeTapSyncDeltaMs(visualTapMs: Long, audioTapMs: Long): Int {
        val rawDelta = visualTapMs - audioTapMs
        val bounded = rawDelta.coerceIn(MIN_DELAY_MS.toLong(), MAX_DELAY_MS.toLong()).toInt()
        return clampAndRoundDelayMs(bounded)
    }

    /**
     * Formats a plain-English status badge for the active audio output and saved delay.
     */
    fun formatAutoSyncBadge(outputType: AudioOutputType, delayMs: Int, words: AudioWords = AudioWords()): String {
        return if (delayMs == 0) {
            String.format(words.badgeInSync, words.outputName(outputType))
        } else {
            val direction = if (delayMs < 0) String.format(words.msEarlier, -delayMs) else String.format(words.msLater, delayMs)
            String.format(words.badgeAutoSaved, words.outputName(outputType), direction)
        }
    }
}
