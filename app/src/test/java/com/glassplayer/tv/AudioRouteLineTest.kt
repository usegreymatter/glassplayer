package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioRouteLineTest {

    private fun line(
        codec: String, ch: Int, cls: AudioOutputClass, pt: Set<String>, sink: Int, title: String = ""
    ) = AudioRouteLine.format(codec, ch, title, cls, pt, sink)

    @Test
    fun atmos_toStereoTvSpeakers_isPcmStereo() {
        assertEquals(
            "Source: Atmos 5.1 -> Output: TV speakers (stereo)",
            line("eac3-joc", 6, AudioOutputClass.TV_SPEAKERS, emptySet(), 2)
        )
    }

    @Test
    fun atmos_bitstreamToTv() {
        assertEquals(
            "Source: Atmos 5.1 -> Output: TV (Dolby Atmos bitstream)",
            line("eac3", 6, AudioOutputClass.TV_SPEAKERS, setOf("ac3", "eac3", "eac3-joc"), 8, title = "English Atmos")
        )
    }

    @Test
    fun atmosTrack_eac3OnlySink_bitstreamsCoreAndDoesNotClaimAtmos() {
        assertEquals(
            "Source: Atmos 5.1 -> Output: TV (Dolby Digital Plus bitstream)",
            line("eac3", 6, AudioOutputClass.TV_SPEAKERS, setOf("ac3", "eac3"), 8, title = "English Atmos")
        )
    }

    @Test
    fun atmosTrack_sinkReportingJoc_viaRealMapping_claimsAtmos() {
        val sink = com.glassplayer.tv.hub.data.TvProfile.passthroughFormatsFrom(
            listOf(com.glassplayer.tv.hub.data.TvProfile.ENCODING_E_AC3_JOC, com.glassplayer.tv.hub.data.TvProfile.ENCODING_AC3)
        )
        assertEquals(
            "Source: Atmos 5.1 -> Output: TV (Dolby Atmos bitstream)",
            line("eac3-joc", 6, AudioOutputClass.TV_SPEAKERS, sink, 8)
        )
    }

    @Test
    fun atmosTrack_sinkReportingOnlyEac3_viaRealMapping_isCoreNotAtmos() {
        val sink = com.glassplayer.tv.hub.data.TvProfile.passthroughFormatsFrom(
            listOf(com.glassplayer.tv.hub.data.TvProfile.ENCODING_E_AC3)
        )
        assertEquals(
            "Source: Atmos 5.1 -> Output: TV (Dolby Digital Plus bitstream)",
            line("eac3-joc", 6, AudioOutputClass.TV_SPEAKERS, sink, 8)
        )
    }

    @Test
    fun table() {
        val cases = listOf(
            line("ac3", 6, AudioOutputClass.SOUNDBAR_ARC, setOf("ac3"), 6) to
                "Source: Dolby Digital 5.1 -> Output: Soundbar (Dolby Digital bitstream)",
            line("dts", 6, AudioOutputClass.SOUNDBAR_ARC, setOf("ac3"), 6) to
                "Source: DTS 5.1 -> Output: Soundbar (\u20665.1 PCM\u2069)",
            line("truehd", 8, AudioOutputClass.RECEIVER_EARC, emptySet(), 8) to
                "Source: TrueHD 7.1 -> Output: Receiver (\u20667.1 PCM\u2069)",
            line("aac", 2, AudioOutputClass.BLUETOOTH, emptySet(), 2) to
                "Source: AAC stereo -> Output: Bluetooth (stereo)",
            line("eac3", 6, AudioOutputClass.SOUNDBAR_ARC, emptySet(), 0) to
                "Source: Dolby Digital Plus 5.1 -> Output: Soundbar (\u20665.1 PCM\u2069)",
            line("aac", 0, AudioOutputClass.UNKNOWN, emptySet(), 0) to
                "Source: AAC -> Output: Audio output (PCM)",
        )
        for ((actual, expected) in cases) assertEquals(expected, actual)
    }

    @Test
    fun passthroughKeys_table() {
        assertEquals(listOf("eac3-joc", "eac3"), AudioRouteLine.passthroughKeys("eac3-joc"))
        assertEquals(listOf("eac3"), AudioRouteLine.passthroughKeys("eac3"))
        assertEquals(listOf("ac3"), AudioRouteLine.passthroughKeys("ac3"))
        assertEquals(listOf("dts-hd"), AudioRouteLine.passthroughKeys("dts-hd-ma"))
        assertEquals(emptyList<String>(), AudioRouteLine.passthroughKeys("aac"))
    }

    @Test
    fun sinkMaxChannels_andMpvChannels() {
        // 5.1 mask = 6 bits (0xFC), stereo = 0x0C
        assertEquals(6, AudioRouteLine.sinkMaxChannels(intArrayOf(2), intArrayOf(0xFC)))
        assertEquals(2, AudioRouteLine.sinkMaxChannels(intArrayOf(2), intArrayOf(0x0C)))
        assertEquals(8, AudioRouteLine.sinkMaxChannels(intArrayOf(2, 8), intArrayOf()))
        assertEquals(0, AudioRouteLine.sinkMaxChannels(intArrayOf(), intArrayOf()))

        assertEquals("auto", AudioRouteLine.mpvAudioChannels(0))
        assertEquals("mono", AudioRouteLine.mpvAudioChannels(1))
        assertEquals("stereo", AudioRouteLine.mpvAudioChannels(2))
        assertEquals("stereo", AudioRouteLine.mpvAudioChannels(4))
        assertEquals("5.1", AudioRouteLine.mpvAudioChannels(6))
        assertEquals("5.1", AudioRouteLine.mpvAudioChannels(7))
        assertEquals("7.1", AudioRouteLine.mpvAudioChannels(8))
        assertEquals("7.1", AudioRouteLine.mpvAudioChannels(12))
    }
}
