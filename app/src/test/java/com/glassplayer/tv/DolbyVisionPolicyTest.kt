package com.glassplayer.tv

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DolbyVisionPolicyTest {
    private val DV = MimeTypes.VIDEO_DOLBY_VISION

    /** Fake platform: DV decoder covers [dvProfiles] up to [dvMaxLevel] (1-based codecs level); bases per [bases]. */
    private fun fake(dvProfiles: Set<Int>, dvMaxLevel: Int, bases: Set<String>) = DecoderCapability { mime, profile, level ->
        if (mime == DV) {
            dvProfileLevelSupported(dvProfiles.map { dvProfileBit(it) to dvLevelBit(dvMaxLevel) }, profile, level)
        } else mime in bases
    }

    private val allBases = setOf("video/hevc", "video/avc", "video/av01")

    private fun codecsFor(profile: Int, level: Int, prefix: String = "dvhe") =
        "$prefix.%02d.%02d".format(profile, level)

    @Test fun baseLayerTable() {
        val expected = mapOf(
            1 to DvBase.NONE, 3 to DvBase.NONE, 4 to DvBase.NONE, 5 to DvBase.NONE, 6 to DvBase.NONE,
            7 to DvBase.HEVC, 8 to DvBase.HEVC, 9 to DvBase.AVC, 10 to DvBase.AV1, 0 to DvBase.NONE, 11 to DvBase.NONE
        )
        expected.forEach { (p, b) -> assertEquals("P$p", b, dvBaseLayer(p)) }
        assertEquals("video/hevc", DvBase.HEVC.mime)
        assertEquals("video/avc", DvBase.AVC.mime)
        assertEquals("video/av01", DvBase.AV1.mime)
        assertNull(DvBase.NONE.mime)
    }

    @Test fun fullRoutingTable() {
        val profiles = listOf(1, 3, 5, 7, 8, 9, 10)
        for (profile in profiles) for (level in listOf(6, 9)) for (display in listOf(true, false))
            for (decDv in listOf(true, false)) for (baseDec in listOf(true, false)) {
                val cap = fake(
                    if (decDv) setOf(profile) else emptySet(),
                    dvMaxLevel = 6, // level 9 is over-level
                    bases = if (baseDec) allBases else emptySet()
                )
                val base = dvBaseLayer(profile)
                val native = display && decDv && level <= 6
                val want = when {
                    native -> DvRoute(DvDecision.PLAY_DV_NATIVE)
                    base != DvBase.NONE && baseDec -> DvRoute(DvDecision.PLAY_BASE_LAYER, base)
                    else -> DvRoute(DvDecision.HANDOFF_MPV)
                }
                val label = "P$profile L$level display=$display decDv=$decDv baseDec=$baseDec"
                assertEquals(label, want, DolbyVisionPolicy.route(codecsFor(profile, level), display, cap))
            }
    }

    @Test fun unknownProfileAndUnparseableGoToMpv() {
        val cap = fake(setOf(5, 8, 11), 12, allBases)
        for (codecs in listOf(null, "", "hvc1.2.4.L153.B0", "dvhe.xx.06", "dvhe.08", "dvhe.08.00x")) {
            assertEquals("$codecs", DvDecision.HANDOFF_MPV, DolbyVisionPolicy.route(codecs, true, cap).decision)
        }
        // Unknown profile 11 with no base table entry: native only if the platform says so, never base.
        assertEquals(DvDecision.HANDOFF_MPV, DolbyVisionPolicy.route("dvhe.11.06", false, cap).decision)
        // Level 0 / 14+ are not verifiable levels.
        assertEquals(DvDecision.HANDOFF_MPV, DolbyVisionPolicy.route("dvhe.05.00", true, cap).decision)
    }

    @Test fun p5NeverGetsBaseLayer() {
        val cap = fake(emptySet(), 12, allBases)
        assertEquals(DvDecision.HANDOFF_MPV, DolbyVisionPolicy.route("dvhe.05.06", true, cap).decision)
    }

    @Test fun codecPrefixesAllParse() {
        for (prefix in listOf("dvhe", "dvh1", "dvav", "dva1", "dav1", "DVHE")) {
            assertEquals(prefix, 8, DolbyVisionPolicy.parseProfile("$prefix.08.06"))
            assertEquals(prefix, 6, DolbyVisionPolicy.parseLevel("$prefix.08.06"))
        }
        assertEquals(9, DolbyVisionPolicy.parseProfile("dvav.09.03"))
        assertEquals(10, DolbyVisionPolicy.parseProfile("dav1.10.09"))
        assertEquals(8, DolbyVisionPolicy.parseProfile(" dvh1.08.04 , ec-3"))
        assertNull(DolbyVisionPolicy.parseProfile("hvc1.2.4.L153.B0"))
        assertNull(DolbyVisionPolicy.parseProfile(null))
    }

    @Test fun avcAndAv1BasesRouteToTheirMime() {
        val cap = fake(emptySet(), 12, allBases)
        assertEquals("video/avc", DolbyVisionPolicy.route("dvav.09.03", false, cap).decoderMime)
        assertEquals("video/av01", DolbyVisionPolicy.route("dav1.10.09", false, cap).decoderMime)
        assertEquals("video/hevc", DolbyVisionPolicy.route("dvhe.07.06", false, cap).decoderMime)
        assertEquals(DV, DolbyVisionPolicy.route("dvh1.08.01", true, fake(setOf(8), 12, emptySet())).decoderMime)
        assertNull(DolbyVisionPolicy.route("dvhe.05.06", false, cap).decoderMime)
    }

    @Test fun levelBitsComparedProperly() {
        val entries = listOf(dvProfileBit(8) to dvLevelBit(9)) // up to uhd60 (0x100)
        assertEquals(0x100, dvLevelBit(9))
        assertEquals(0x100, dvProfileBit(8))
        assertTrue(dvProfileLevelSupported(entries, 8, 6))
        assertTrue(dvProfileLevelSupported(entries, 8, 9))
        assertFalse(dvProfileLevelSupported(entries, 8, 10))
        assertFalse(dvProfileLevelSupported(entries, 7, 6))
        assertFalse(dvProfileLevelSupported(entries, 8, 0))
        assertFalse(dvProfileLevelSupported(emptyList(), 8, 6))
    }

    @Test fun hudAndUnsupportedMediaReasonUseTheRendererDecision() {
        val caps = listOf(
            fake(setOf(8), 6, allBases), fake(emptySet(), 6, allBases), fake(setOf(5, 8), 9, emptySet())
        )
        for (cap in caps) for (display in listOf(true, false)) for (profile in listOf(5, 7, 8, 9, 10)) for (level in listOf(6, 9)) {
            val codecs = codecsFor(profile, level)
            val route = DolbyVisionPolicy.route(codecs, display, cap)
            assertEquals(route.decision, dolbyVisionDecision(DV, codecs, { display }, cap))
            val reason = unsupportedMediaReason(
                listOf(VideoTrackProbe(DV, codecs, supported = true, selected = true)),
                emptyList(), setOf("en"), { display }, cap
            )
            assertEquals("$codecs display=$display", route.decision == DvDecision.HANDOFF_MPV, reason != null)
        }
    }

    @Test fun nonDvTrackNeverHandsOff() {
        val r = unsupportedMediaReason(
            videoTracks = listOf(VideoTrackProbe(MimeTypes.VIDEO_H265, "hvc1.2.4.L153.B0", true, true)),
            audioTracks = emptyList(),
            preferredLanguages = setOf("en"),
            displaySupportsDolbyVision = { false },
            decoders = fake(emptySet(), 1, emptySet())
        )
        assertNull(r)
    }
}
