package com.glassplayer.tv

import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Named real-world cases through scanner -> [evidenceOf] -> [frameRateDecision] on an HDR10+ display with 23.976 / 24 modes. */
class EvidenceScenarioTest {

    private val display = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = setOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS),
        refreshRatesHz = listOf(23.976f, 24f, 60f)
    )
    private val annexB = HevcBitstreamProbe.ANNEX_B
    private val auUs = 41_708L

    private fun idrAu(vararg extra: ByteArray) = HevcTestStreams.annexB(*extra, HevcTestStreams.idr())
    private fun sliceAu() = HevcTestStreams.annexB(HevcTestStreams.slice())

    private fun signalsOf(base: EvidenceSignals, r: HevcScanResult?, timeoutSnapshot: HevcScanResult? = null): EvidenceSignals {
        val res = r ?: timeoutSnapshot!!
        return base.copy(bitstreamTransfer = res.transfer, hdr10Plus = res.hdr10Plus, scan = res.outcome, scanAuCount = res.auCount)
    }

    private fun policy(s: EvidenceSignals) =
        frameRateDecision(FrameRateContent(23.976f, evidenceOf(s), 150L * 60_000L), display, MatchFrameRateMode.MOVIES).policy

    @Test
    fun duneDvP7BaseWithPqVuiAnd48AusWithoutSeiGets23976() {
        val scanner = HevcStreamScanner()
        scanner.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(HevcTestStreams.T_PQ))))
        assertNull(scanner.result())
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = scanner.feed(if (i == 0) idrAu() else sliceAu(), annexB, 1_000_000_050_000L + i * auUs)
        val s = signalsOf(EvidenceSignals(containerTransfer = Transfer.PQ), r) // DV base layer reads as container PQ
        assertEquals(ContentHdrEvidence.PQ_HDR10PLUS_ABSENT, evidenceOf(s))
        assertEquals(FrameRatePolicy.ALWAYS, policy(s))
        // the identical stream a moment earlier (47 AUs / timed out) must stay steady
        val early = signalsOf(EvidenceSignals(containerTransfer = Transfer.PQ), null, scanner.snapshot(ScanOutcome.TIMEOUT).copy(auCount = 47))
        assertEquals(ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, evidenceOf(early))
        assertEquals(FrameRatePolicy.SEAMLESS_ONLY, policy(early))
    }

    @Test
    fun hdr10PlusRemuxIsSeamlessOnlyAsSoonAsTheSeiIsSeen() {
        val scanner = HevcStreamScanner()
        scanner.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(HevcTestStreams.T_PQ))))
        val r = scanner.feed(idrAu(HevcTestStreams.hdr10PlusSei()), annexB, 0)
        assertNotNull(r)
        val s = signalsOf(EvidenceSignals(containerTransfer = Transfer.PQ), r)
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
    fun m2TwoAusThenAHalfHourJumpIsNotComplete() {
        val scanner = HevcStreamScanner()
        scanner.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(HevcTestStreams.T_PQ))))
        assertNull(scanner.feed(idrAu(), annexB, 0))
        assertNull(scanner.feed(sliceAu(), annexB, auUs))
        assertNull(scanner.feed(idrAu(), annexB, 30L * 60_000_000L))
        assertNull(scanner.result())
        val s = signalsOf(EvidenceSignals(containerTransfer = Transfer.PQ), null, scanner.snapshot(ScanOutcome.TIMEOUT))
        assertEquals(ScanOutcome.TIMEOUT, s.scan)
        assertEquals(FrameRatePolicy.SEAMLESS_ONLY, policy(s))
    }

    @Test
    fun bt709PrimariesWithUnspecifiedTransferIsUnknown() {
        val sps = HevcTestStreams.sps(2, primaries = 1)
        assertEquals(2, HevcBitstreamProbe.spsTransferCode(sps))
        val scanner = HevcStreamScanner()
        scanner.feedConfig(listOf(HevcTestStreams.hvcC(4, sps)))
        assertNull("unspecified transfer cannot settle early", scanner.result())
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = scanner.feed(if (i == 0) idrAu() else sliceAu(), annexB, i * auUs)
        assertEquals(Transfer.UNSPECIFIED, r?.transfer)
        val s = signalsOf(EvidenceSignals(), r)
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(s))
        assertEquals(FrameRatePolicy.SEAMLESS_ONLY, policy(s))
    }
}
