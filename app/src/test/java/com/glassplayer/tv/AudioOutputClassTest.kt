package com.glassplayer.tv

import android.media.AudioDeviceInfo as D
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioOutputClassTest {

    private fun c(types: List<Int>, cec: Boolean = false) = AudioOutputClass.classify(types, cec)

    @Test
    fun classify_table() {
        val cases = listOf(
            Triple(listOf(D.TYPE_HDMI_ARC), false, AudioOutputClass.SOUNDBAR_ARC),
            Triple(listOf(D.TYPE_HDMI_EARC), false, AudioOutputClass.RECEIVER_EARC),
            Triple(listOf(D.TYPE_HDMI_ARC, D.TYPE_HDMI_EARC), false, AudioOutputClass.RECEIVER_EARC),
            Triple(listOf(D.TYPE_HDMI), false, AudioOutputClass.TV_SPEAKERS),
            Triple(listOf(D.TYPE_HDMI), true, AudioOutputClass.SOUNDBAR_ARC),
            Triple(listOf(D.TYPE_BUILTIN_SPEAKER), false, AudioOutputClass.TV_SPEAKERS),
            Triple(listOf(D.TYPE_BUILTIN_SPEAKER, D.TYPE_HDMI), false, AudioOutputClass.TV_SPEAKERS),
            Triple(listOf(D.TYPE_BLUETOOTH_A2DP, D.TYPE_HDMI_ARC), false, AudioOutputClass.BLUETOOTH),
            Triple(listOf(D.TYPE_BLE_HEADSET), false, AudioOutputClass.BLUETOOTH),
            Triple(listOf(D.TYPE_USB_DEVICE, D.TYPE_HDMI), false, AudioOutputClass.USB),
            Triple(listOf(D.TYPE_USB_HEADSET), false, AudioOutputClass.USB),
            Triple(listOf(D.TYPE_WIRED_HEADPHONES), false, AudioOutputClass.WIRED_HEADPHONES),
            Triple(emptyList<Int>(), false, AudioOutputClass.TV_SPEAKERS),
            Triple(listOf(D.TYPE_TELEPHONY), false, AudioOutputClass.UNKNOWN),
        )
        for ((types, cec, expected) in cases) assertEquals("$types cec=$cec", expected, c(types, cec))
    }

    @Test
    fun plainHdmi_isNeverSoundbar() {
        assertEquals(AudioOutputType.TV_SPEAKERS, AudioSyncHelper.classifyOutputDeviceTypes(listOf(D.TYPE_HDMI)))
        assertEquals(0, AudioSyncHelper.classifyOutputDeviceTypes(listOf(D.TYPE_HDMI)).presetDelayMs)
    }

    @Test
    fun presets_perClass() {
        assertEquals(0, AudioOutputClass.TV_SPEAKERS.toOutputType().presetDelayMs)
        assertEquals(-80, AudioOutputClass.SOUNDBAR_ARC.toOutputType().presetDelayMs)
        assertEquals(-80, AudioOutputClass.RECEIVER_EARC.toOutputType().presetDelayMs)
        assertEquals(-150, AudioOutputClass.BLUETOOTH.toOutputType().presetDelayMs)
        assertEquals(0, AudioOutputClass.USB.toOutputType().presetDelayMs)
    }
}
