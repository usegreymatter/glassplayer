package com.glassplayer.tv

import com.glassplayer.tv.hub.data.mpvHdrBadge
import org.junit.Assert.assertEquals
import org.junit.Test

/** HUD / pause-line HDR chip table; routing lives in [DolbyVisionPolicyTest]. */
class DolbyVisionSelectorPolicyTest {
    private fun chip(s: EvidenceSignals, tag: ContentHdrTag = ContentHdrTag.UNKNOWN) = hdrChipOf(evidenceOf(s), tag)

    @Test fun chipTableFollowsTheSingleEvidenceVerdict() {
        assertEquals("HDR10", chip(EvidenceSignals(containerTransfer = Transfer.PQ)))
        // Container carries no colour info: the SPS VUI / decoder output still produce the chip (the real-TV miss).
        assertEquals("HDR10", chip(EvidenceSignals(bitstreamTransfer = Transfer.PQ)))
        assertEquals("HDR10", chip(EvidenceSignals(decoderTransfer = Transfer.PQ)))
        assertEquals("HDR10+", chip(EvidenceSignals(decoderTransfer = Transfer.PQ, decoderHdr10Plus = true)))
        assertEquals("HDR10+", chip(EvidenceSignals(containerTransfer = Transfer.PQ), ContentHdrTag.HDR10_PLUS))
        assertEquals("HLG", chip(EvidenceSignals(bitstreamTransfer = Transfer.HLG)))
        assertEquals("HLG", chip(EvidenceSignals(decoderTransfer = Transfer.HLG)))
        assertEquals("Dolby Vision", chip(EvidenceSignals(nativeDv = true)))
    }

    @Test fun dvBaseLayerNeverClaimsDolbyVision() {
        // containerSignalsOf maps DV played via its HEVC base layer to a PQ transfer, not nativeDv.
        assertEquals("HDR10", chip(EvidenceSignals(containerTransfer = Transfer.PQ)))
    }

    @Test fun sdrAndUnknownShowNoChip() {
        assertEquals("", chip(EvidenceSignals(containerTransfer = Transfer.SDR_EXPLICIT)))
        assertEquals("", chip(EvidenceSignals()))
        assertEquals("", chip(EvidenceSignals(containerTransfer = Transfer.PQ, bitstreamTransfer = Transfer.HLG)))
    }

    @Test fun mpvToneMappedHdrShowsHdrToSdr() {
        assertEquals("HDR→SDR", mpvHdrBadge("pq", "bt.2020", false))
    }
}
