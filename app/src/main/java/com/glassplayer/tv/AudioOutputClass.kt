package com.glassplayer.tv

import android.media.AudioDeviceInfo

/**
 * Honest classification of where audio actually goes.
 *
 * Root cause this fixes: a plain `TYPE_HDMI` output is just the TV's own HDMI sink (the display),
 * not an external soundbar. Only ARC/eARC (or a CEC audio system) proves an external device.
 */
enum class AudioOutputClass {
    TV_SPEAKERS,
    SOUNDBAR_ARC,
    RECEIVER_EARC,
    BLUETOOTH,
    USB,
    WIRED_HEADPHONES,
    UNKNOWN;

    /** Legacy per-output key/preset type (persisted by name, so its names must not change). */
    fun toOutputType(): AudioOutputType = when (this) {
        TV_SPEAKERS, UNKNOWN -> AudioOutputType.TV_SPEAKERS
        SOUNDBAR_ARC, RECEIVER_EARC -> AudioOutputType.HDMI_AVR
        BLUETOOTH -> AudioOutputType.BLUETOOTH
        USB -> AudioOutputType.USB_AUDIO
        WIRED_HEADPHONES -> AudioOutputType.WIRED_HEADPHONES
    }

    companion object {
        /**
         * Priority: Bluetooth > eARC > ARC > HDMI-with-CEC-audio-system > USB > wired > TV.
         * Plain HDMI with no ARC/eARC type and no CEC audio system is the TV itself -> [TV_SPEAKERS].
         * An empty device list means nothing reported -> [TV_SPEAKERS] (built-in default route).
         */
        fun classify(deviceTypes: Iterable<Int>, cecPresent: Boolean): AudioOutputClass {
            var bt = false; var earc = false; var arc = false; var hdmi = false
            var usb = false; var wired = false; var builtin = false; var any = false
            for (type in deviceTypes) {
                any = true
                when (type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER,
                    AudioDeviceInfo.TYPE_BLE_BROADCAST -> bt = true
                    AudioDeviceInfo.TYPE_HDMI_EARC -> earc = true
                    AudioDeviceInfo.TYPE_HDMI_ARC -> arc = true
                    AudioDeviceInfo.TYPE_HDMI -> hdmi = true
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_USB_ACCESSORY -> usb = true
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET -> wired = true
                    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> builtin = true
                }
            }
            return when {
                bt -> BLUETOOTH
                earc -> RECEIVER_EARC
                arc -> SOUNDBAR_ARC
                hdmi && cecPresent -> SOUNDBAR_ARC
                usb -> USB
                wired -> WIRED_HEADPHONES
                hdmi || builtin || !any -> TV_SPEAKERS
                else -> UNKNOWN
            }
        }
    }
}
