package com.glassplayer.tv

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

/** HUD badge only; the decoder choice moved to [DvDecoderMimeTest]. */
class DolbyVisionSelectorPolicyTest {
    @Test fun hudBadgeDoesNotClaimDvForHevcBase() {
        assertEquals("DV", dvHdrBadge(DvDecision.PLAY_DV_NATIVE, null))
        assertEquals("HDR10", dvHdrBadge(DvDecision.PLAY_HEVC_BASE, C.COLOR_TRANSFER_ST2084))
        assertEquals("HDR10", dvHdrBadge(DvDecision.PLAY_HEVC_BASE, null))
        assertEquals("HLG", dvHdrBadge(DvDecision.PLAY_HEVC_BASE, C.COLOR_TRANSFER_HLG))
        assertEquals("HDR10", dvHdrBadge(null, C.COLOR_TRANSFER_ST2084))
        assertEquals("", dvHdrBadge(null, null))
    }
}
