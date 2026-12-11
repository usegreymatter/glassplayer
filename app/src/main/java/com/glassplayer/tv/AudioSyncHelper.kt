package com.glassplayer.tv

import android.content.Context
import android.media.AudioDeviceInfo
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
     * Priority: Bluetooth (A2DP/SCO/BLE) > HDMI / ARC / eARC > USB Audio > Wired Headphones > TV Speakers.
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
    fun classifyOutputDeviceTypes(deviceTypes: Iterable<Int>): AudioOutputType {
        var hasBluetooth = false
        var hasHdmi = false
        var hasUsb = false
        var hasWiredHeadphones = false

        for (type in deviceTypes) {
            when (type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> hasBluetooth = true

                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC -> hasHdmi = true

                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY -> hasUsb = true

                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> hasWiredHeadphones = true
            }
        }

        return when {
            hasBluetooth -> AudioOutputType.BLUETOOTH
            hasHdmi -> AudioOutputType.HDMI_AVR
            hasUsb -> AudioOutputType.USB_AUDIO
            hasWiredHeadphones -> AudioOutputType.WIRED_HEADPHONES
            else -> AudioOutputType.TV_SPEAKERS
        }
    }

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
    fun formatAutoSyncBadge(outputType: AudioOutputType, delayMs: Int): String {
        return if (delayMs == 0) {
            "${outputType.displayName} · In Sync"
        } else {
            val direction = if (delayMs < 0) "${-delayMs}ms earlier" else "${delayMs}ms later"
            "Auto-saved for ${outputType.displayName} ($direction)"
        }
    }
}
