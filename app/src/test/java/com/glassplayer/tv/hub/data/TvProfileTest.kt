package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvProfileTest {

    private fun profile(vararg types: Int) = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = TvProfile.hdrTypesFrom(types)
    )

    @Test
    fun samsungTypes234_areHdr10Hlg10Plus_notDolbyVision() {
        val p = profile(2, 3, 4)
        assertTrue(p.supportsHdr10 && p.supportsHlg && p.supportsHdr10Plus)
        assertFalse(p.supportsDolbyVision)
        assertEquals("HDR10+", p.hdrLabel)
    }

    @Test
    fun hdr10OnlyTv_isNotLabelledHdr10Plus() {
        val p = profile(2)
        assertFalse(p.supportsHdr10Plus)
        assertEquals("HDR10", p.hdrLabel)
        assertEquals("HLG", profile(3).hdrLabel)
        assertFalse(TvProfile.resolveHdr10PlusSupport(HdrMode.AUTO, p))
    }

    @Test
    fun unknownProfile_isSdrNoDvNoPassthrough() {
        val p = TvProfile.UNKNOWN
        assertFalse(p.known)
        assertFalse(p.supportsDolbyVision)
        assertFalse(p.supportsHdr10)
        assertFalse(p.supportsHdr10Plus)
        assertTrue(p.acceptedPassthroughFormats.isEmpty())
        assertTrue(p.refreshRatesHz.isEmpty())
        assertEquals("SDR", p.hdrLabel)
    }

    @Test
    fun dolbyVisionTv_supportsDv() {
        val p = profile(1, 2)
        assertTrue(p.supportsDolbyVision)
        assertEquals("Dolby Vision", p.hdrLabel)
    }

    @Test
    fun userOverrideResolvesHdr10Plus() {
        val hdr10Only = profile(2)
        assertTrue(TvProfile.resolveHdr10PlusSupport(HdrMode.HDR10_PLUS, hdr10Only))
        assertFalse(TvProfile.resolveHdr10PlusSupport(HdrMode.SDR, profile(2, 3, 4)))
        assertTrue(TvProfile.resolveHdr10PlusSupport(HdrMode.AUTO, profile(2, 3, 4)))
    }

    @Test
    fun hdrTypesFrom_dropsUnknownAndNull() {
        assertEquals(setOf(2, 4), TvProfile.hdrTypesFrom(intArrayOf(2, 4, 99, 0, -1)))
        assertTrue(TvProfile.hdrTypesFrom(null).isEmpty())
    }

    @Test
    fun refreshRates_distinctSorted() {
        val rates = TvProfile.refreshRatesFrom(listOf(60f, 23.976f, 50f, 60f, 24f, 23.976f, 0f, Float.NaN))
        assertEquals(listOf(23.976f, 24f, 50f, 60f), rates)
    }

    @Test
    fun passthroughFormats_mapEncodingsInStableOrder() {
        assertEquals(
            listOf("ac3", "eac3"),
            TvProfile.passthroughFormatsFrom(listOf(TvProfile.ENCODING_E_AC3, 2, TvProfile.ENCODING_AC3)).toList()
        )
        assertEquals(
            listOf("ac3", "eac3", "eac3-joc", "dts", "dts-hd", "truehd"),
            TvProfile.passthroughFormatsFrom(
                listOf(
                    TvProfile.ENCODING_DOLBY_TRUEHD, TvProfile.ENCODING_DTS_HD, TvProfile.ENCODING_DTS,
                    TvProfile.ENCODING_E_AC3_JOC, TvProfile.ENCODING_AC3
                )
            ).toList()
        )
        assertTrue(TvProfile.passthroughFormatsFrom(listOf(2, 4)).isEmpty())
    }

    @Test
    fun atmosSink_jocEncodingEmitsEac3JocAndCore() {
        assertEquals(
            listOf("ac3", "eac3", "eac3-joc"),
            TvProfile.passthroughFormatsFrom(listOf(TvProfile.ENCODING_E_AC3_JOC, TvProfile.ENCODING_AC3)).toList()
        )
        // Sink reporting only plain E-AC-3 never claims Atmos.
        assertEquals(listOf("eac3"), TvProfile.passthroughFormatsFrom(listOf(TvProfile.ENCODING_E_AC3)).toList())
    }

    @Test
    fun atmosSink_flowsThroughResolverAndMpvList() {
        val jocSink = TvProfile.passthroughFormatsFrom(listOf(TvProfile.ENCODING_E_AC3_JOC, TvProfile.ENCODING_AC3))
        val auto = PassthroughResolver.resolve(PassthroughMode.AUTO, jocSink, false, false, 0)
        assertEquals(setOf("ac3", "eac3", "eac3-joc"), auto)
        assertEquals("ac3,eac3", mpvSpdifList(true, auto))
        val coreSink = TvProfile.passthroughFormatsFrom(listOf(TvProfile.ENCODING_E_AC3))
        val coreAuto = PassthroughResolver.resolve(PassthroughMode.AUTO, coreSink, false, false, 0)
        assertEquals(setOf("eac3"), coreAuto)
        assertEquals("eac3", mpvSpdifList(true, coreAuto))
    }

    @Test
    fun dtsHdMaApi34MapsToDtsHd() {
        assertEquals(listOf("dts-hd"), TvProfile.passthroughFormatsFrom(listOf(TvProfile.ENCODING_DTS_HD_MA)).toList())
    }

    @Test
    fun api33Plus_emptyDirectProfilesIsAuthoritative_noEdidFallback() {
        var legacyCalled = false
        val r = TvProfile.resolvePassthroughEncodings(33, emptyList()) {
            legacyCalled = true
            listOf(TvProfile.ENCODING_AC3, TvProfile.ENCODING_E_AC3)
        }
        assertTrue(r.isEmpty())
        assertFalse(legacyCalled)
    }

    @Test
    fun api33Plus_usesDirectProfiles() {
        val r = TvProfile.resolvePassthroughEncodings(34, listOf(TvProfile.ENCODING_AC3)) { emptyList() }
        assertEquals(listOf("ac3"), r.toList())
    }

    @Test
    fun belowApi33_usesHdmiEdidFormats() {
        val r = TvProfile.resolvePassthroughEncodings(32, emptyList()) {
            listOf(TvProfile.ENCODING_E_AC3, TvProfile.ENCODING_AC3)
        }
        assertEquals(listOf("ac3", "eac3"), r.toList())
    }

    @Test
    fun dolbyVisionDecision_unknownDisplayIsNotDv() {
        // displaySupportsDolbyVision(context) = TvProfile.current(context).supportsDolbyVision;
        // a null/unreadable display yields UNKNOWN.
        assertFalse(TvProfile.UNKNOWN.supportsDolbyVision)
    }
}
