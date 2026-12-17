package com.glassplayer.tv

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DolbyVisionSelectorPolicyTest {
    private fun supports(vararg p: Int): (Int) -> Boolean = { it in p }

    @Test fun p7OnDvTvWithP5P8OnlyDecoderUsesHevcBase() {
        val c = DolbyVisionSelectorPolicy.choose(7, displayDv = true, decoderSupports = supports(5, 8), anyDecoderDv = true)
        assertEquals(DvDecoderChoice.HEVC, c)
    }

    @Test fun p8OnDvTvWithP5P8DecoderStaysNative() {
        val c = DolbyVisionSelectorPolicy.choose(8, true, supports(5, 8), true)
        assertEquals(DvDecoderChoice.DV, c)
    }

    @Test fun p5OnNonDvDisplayGetsNoDecoderNeverHevc() {
        val c = DolbyVisionSelectorPolicy.choose(5, displayDv = false, decoderSupports = supports(5, 8), anyDecoderDv = true)
        assertEquals(DvDecoderChoice.NONE, c)
    }

    @Test fun p5OnDvTvWithoutP5DecoderGetsNone() {
        assertEquals(DvDecoderChoice.NONE, DolbyVisionSelectorPolicy.choose(5, true, supports(8), true))
    }

    @Test fun selectorAlwaysAgreesWithPolicyForEveryKnownProfile() {
        for (profile in listOf(5, 7, 8)) for (display in listOf(true, false)) for (dec in listOf(true, false)) {
            val decision = DolbyVisionPolicy.decide(profile, display, dec)
            val choice = DolbyVisionSelectorPolicy.choose(profile, display, { dec }, anyDecoderDv = dec)
            assertFalse("$profile $display $dec", DolbyVisionSelectorPolicy.contradicts(choice, decision))
        }
    }

    @Test fun unknownProfileIsConservative() {
        // decoder lacks P7: a mime-only choice must not hand out the DV decoder
        assertEquals(DvDecoderChoice.HEVC, DolbyVisionSelectorPolicy.choose(null, true, supports(5, 8), true))
        assertEquals(DvDecoderChoice.DV, DolbyVisionSelectorPolicy.choose(null, true, supports(5, 7, 8), true))
        assertEquals(DvDecoderChoice.HEVC, DolbyVisionSelectorPolicy.choose(null, false, supports(5, 7, 8), true))
        assertEquals(DvDecoderChoice.HEVC, DolbyVisionSelectorPolicy.choose(null, true, supports(), false))
    }

    @Test fun contradictionDetectedOnlyWhenChoiceWasMadeAndDiffers() {
        assertTrue(DolbyVisionSelectorPolicy.contradicts(DvDecoderChoice.HEVC, DvDecision.PLAY_DV_NATIVE))
        assertTrue(DolbyVisionSelectorPolicy.contradicts(DvDecoderChoice.DV, DvDecision.PLAY_HEVC_BASE))
        assertFalse(DolbyVisionSelectorPolicy.contradicts(null, DvDecision.PLAY_DV_NATIVE))
        assertFalse(DolbyVisionSelectorPolicy.contradicts(DvDecoderChoice.DV, DvDecision.PLAY_DV_NATIVE))
    }

    @Test fun hudBadgeDoesNotClaimDvForHevcBase() {
        assertEquals("DV", dvHdrBadge(DvDecision.PLAY_DV_NATIVE, null))
        assertEquals("HDR10", dvHdrBadge(DvDecision.PLAY_HEVC_BASE, C.COLOR_TRANSFER_ST2084))
        assertEquals("HDR10", dvHdrBadge(DvDecision.PLAY_HEVC_BASE, null))
        assertEquals("HLG", dvHdrBadge(DvDecision.PLAY_HEVC_BASE, C.COLOR_TRANSFER_HLG))
        assertEquals("HDR10", dvHdrBadge(null, C.COLOR_TRANSFER_ST2084))
        assertEquals("", dvHdrBadge(null, null))
    }
}
