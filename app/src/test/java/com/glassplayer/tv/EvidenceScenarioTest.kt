package com.glassplayer.tv

import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Test

/** Named real-world cases through static signals -> [evidenceOf] -> [frameRateDecision] on an HDR10+ display with 23.976 / 24 modes. */
class EvidenceScenarioTest {

    private val display = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = setOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS),
        refreshRatesHz = listOf(23.976f, 24f, 60f)
    )

    private fun spsTransfer(code: Int, primaries: Int = 9) =
        transferOfSpsCode(HevcBitstreamProbe.spsTransferFromConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(code, primaries = primaries)))))

    private fun policy(s: EvidenceSignals) =
        frameRateDecision(FrameRateContent(23.976f, evidenceOf(s), 150L * 60_000L), display, MatchFrameRateMode.MOVIES).policy

    @Test
    fun duneDvBaseWithPqVuiStaysSteadyOnAnHdr10PlusDisplay() {
        // DV base layer reads as container PQ; the SPS VUI says PQ too. No static source can rule HDR10+ out.
        val s = EvidenceSignals(containerTransfer = Transfer.PQ, bitstreamTransfer = spsTransfer(HevcTestStreams.T_PQ))
        assertEquals(ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, evidenceOf(s))
        assertEquals(FrameRatePolicy.SEAMLESS_ONLY, policy(s))
    }

    @Test
    fun decoderReportedHdr10PlusIsPresentAndSeamlessOnly() {
        val s = EvidenceSignals(containerTransfer = Transfer.PQ, decoderHdr10Plus = true)
        assertEquals(ContentHdrEvidence.PQ_HDR10PLUS_PRESENT, evidenceOf(s))
        assertEquals(FrameRatePolicy.SEAMLESS_ONLY, policy(s))
    }

    @Test
    fun m1DecoderOutputAloneIsNeverEvidence() {
        for (code in listOf(0, 3)) {
            val s = EvidenceSignals(decoderTransfer = transferOfDecoderOutput(code))
            assertEquals("KEY_COLOR_TRANSFER=$code", ContentHdrEvidence.UNKNOWN, evidenceOf(s))
            assertEquals(FrameRatePolicy.SEAMLESS_ONLY, policy(s))
        }
    }

    @Test
    fun explicitSdrOrHlgInTheSpsVuiWithAbsentContainerColourGets23976() {
        val sdr = EvidenceSignals(bitstreamTransfer = spsTransfer(HevcTestStreams.T_BT709))
        assertEquals(ContentHdrEvidence.SDR_CONFIRMED, evidenceOf(sdr))
        assertEquals(FrameRatePolicy.ALWAYS, policy(sdr))
        val hlg = EvidenceSignals(bitstreamTransfer = spsTransfer(HevcTestStreams.T_HLG))
        assertEquals(ContentHdrEvidence.HLG, evidenceOf(hlg))
        assertEquals(FrameRatePolicy.ALWAYS, policy(hlg))
    }

    @Test
    fun sugahEightBitColorInfoWithEverythingUnsetIsSdrAndGets23976() {
        // space/range/transfer unset (NO_VALUE), 8-bit luma/chroma: transfer reads UNSPECIFIED, bit depth is the only fact.
        val s = EvidenceSignals(
            containerTransfer = transferOfMedia3(androidx.media3.common.Format.NO_VALUE),
            lumaBitDepth = 8
        )
        assertEquals(Transfer.UNSPECIFIED, s.containerTransfer)
        assertEquals(ContentHdrEvidence.SDR_CONFIRMED, evidenceOf(s))
        val d = frameRateDecision(
            FrameRateContent(23.976f, evidenceOf(s), 150L * 60_000L), display.copy(refreshRatesHz = listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)),
            MatchFrameRateMode.MOVIES
        )
        assertEquals(FrameRatePolicy.ALWAYS, d.policy)
        // unknown depth stays UNKNOWN
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(s.copy(lumaBitDepth = null)))
    }

    @Test
    fun bt709PrimariesWithUnspecifiedTransferIsUnknown() {
        val t = spsTransfer(2, primaries = 1)
        assertEquals(Transfer.UNSPECIFIED, t)
        val s = EvidenceSignals(bitstreamTransfer = t)
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(s))
        assertEquals(FrameRatePolicy.SEAMLESS_ONLY, policy(s))
    }
}
