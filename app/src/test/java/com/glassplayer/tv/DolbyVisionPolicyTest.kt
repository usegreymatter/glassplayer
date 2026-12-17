package com.glassplayer.tv

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DolbyVisionPolicyTest {

    @Test
    fun decisionTable() {
        // profile, displayDv, decoderDv, expected
        val rows = listOf(
            Row(5, true, true, DvDecision.PLAY_DV_NATIVE),
            Row(5, true, false, DvDecision.HANDOFF_MPV),
            Row(5, false, true, DvDecision.HANDOFF_MPV),
            Row(5, false, false, DvDecision.HANDOFF_MPV),
            Row(7, true, true, DvDecision.PLAY_DV_NATIVE),
            Row(7, true, false, DvDecision.PLAY_HEVC_BASE),
            Row(7, false, true, DvDecision.PLAY_HEVC_BASE),
            Row(7, false, false, DvDecision.PLAY_HEVC_BASE),
            Row(8, true, true, DvDecision.PLAY_DV_NATIVE), // 8.1 / 8.2 / 8.4 share profile 8
            Row(8, true, false, DvDecision.PLAY_HEVC_BASE),
            Row(8, false, true, DvDecision.PLAY_HEVC_BASE),
            Row(8, false, false, DvDecision.PLAY_HEVC_BASE)
        )
        rows.forEach {
            assertEquals("$it", it.expected, DolbyVisionPolicy.decide(it.profile, it.display, it.decoder))
        }
    }

    private data class Row(val profile: Int, val display: Boolean, val decoder: Boolean, val expected: DvDecision)

    @Test
    fun parsesProfileFromCodecs() {
        assertEquals(7, DolbyVisionPolicy.parseProfile("dvhe.07.06"))
        assertEquals(8, DolbyVisionPolicy.parseProfile("dvh1.08.04"))
        assertEquals(8, DolbyVisionPolicy.parseProfile("DVH1.08.01"))
        assertEquals(5, DolbyVisionPolicy.parseProfile("dvhe.05.06"))
        assertEquals(9, DolbyVisionPolicy.parseProfile("dvav.09.03"))
        assertEquals(8, DolbyVisionPolicy.parseProfile(" dvh1.08.04 , ec-3"))
        assertEquals(4, DolbyVisionPolicy.parseLevel("dvh1.08.04"))
        assertNull(DolbyVisionPolicy.parseProfile("hvc1.2.4.L153.B0"))
        assertNull(DolbyVisionPolicy.parseProfile(""))
        assertNull(DolbyVisionPolicy.parseProfile(null))
    }

    @Test
    fun profileMaskMatchesAndroidConstants() {
        assertEquals(0x20, DolbyVisionCapability.profileMask(5))
        assertEquals(0x80, DolbyVisionCapability.profileMask(7))
        assertEquals(0x100, DolbyVisionCapability.profileMask(8))
        assertEquals(true, DolbyVisionCapability.maskSupportsProfile(listOf(0x100), 8))
        assertEquals(false, DolbyVisionCapability.maskSupportsProfile(listOf(0x100), 7))
    }

    private fun reason(codecs: String?, display: Boolean, decoder: Boolean) = unsupportedMediaReason(
        videoTracks = listOf(VideoTrackProbe(MimeTypes.VIDEO_DOLBY_VISION, codecs, supported = true, selected = true)),
        audioTracks = emptyList(),
        preferredLanguages = setOf("en"),
        displaySupportsDolbyVision = { display },
        decoderSupportsDolbyVision = { decoder }
    )

    @Test
    fun onlyProfile5HandsOffToMpv() {
        assertNull(reason("dvhe.07.06", display = false, decoder = true))
        assertNull(reason("dvh1.08.04", display = false, decoder = false))
        assertNull(reason("dvh1.08.01", display = true, decoder = false))
        assertNull(reason("dvhe.05.06", display = true, decoder = true))
        assertEquals(true, reason("dvhe.05.06", display = false, decoder = true) != null)
        assertEquals(true, reason("dvh1.05.06", display = true, decoder = false) != null)
        // Unparseable DV codecs string is treated conservatively as P5.
        assertEquals(true, reason("", display = false, decoder = false) != null)
    }

    @Test
    fun nonDvTrackNeverHandsOff() {
        val r = unsupportedMediaReason(
            videoTracks = listOf(VideoTrackProbe(MimeTypes.VIDEO_H265, "hvc1.2.4.L153.B0", true, true)),
            audioTracks = emptyList(),
            preferredLanguages = setOf("en"),
            displaySupportsDolbyVision = { false },
            decoderSupportsDolbyVision = { false }
        )
        assertNull(r)
    }
}
