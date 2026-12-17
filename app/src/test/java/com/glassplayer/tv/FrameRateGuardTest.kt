package com.glassplayer.tv

import com.glassplayer.tv.ContentHdrEvidence.*
import com.glassplayer.tv.FrameRatePolicy.ALWAYS
import com.glassplayer.tv.FrameRatePolicy.OFF
import com.glassplayer.tv.FrameRatePolicy.SEAMLESS_ONLY
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v8.9.10 "24 Hz for good": evidence combine, bitstream-informed policy table, nearest-rate matching, HUD line. */
class FrameRateGuardTest {

    private val movie = 150L * 60_000L

    private fun tv(hdr10Plus: Boolean, vararg rates: Float) = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = if (hdr10Plus) setOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS) else emptySet(),
        refreshRatesHz = rates.toList()
    )

    private fun decide(
        ev: ContentHdrEvidence,
        tv: TvProfile,
        fps: Float = 23.976f,
        tag: ContentHdrTag = ContentHdrTag.UNKNOWN,
        durationMs: Long = movie
    ) = frameRateDecision(FrameRateContent(fps, ev, durationMs, tag), tv, MatchFrameRateMode.MOVIES)

    // ---- evidenceOf: the single verdict function over raw signals ----------------------------------

    private fun sig(
        container: Transfer = Transfer.ABSENT,
        bitstream: Transfer = Transfer.ABSENT,
        decoder: Transfer = Transfer.ABSENT,
        sei: Hdr10PlusSei = Hdr10PlusSei.NOT_SCANNED,
        scan: ScanOutcome = ScanOutcome.SKIPPED,
        au: Int = 0,
        dv: Boolean = false
    ) = EvidenceSignals(container, bitstream, decoder, sei, scan, au, dv)

    private val completeNone = sig(sei = Hdr10PlusSei.SCANNED_NONE, scan = ScanOutcome.COMPLETE, au = 48)

    @Test
    fun nativeDvIsDvAndNothingLiftsOrLowersIt() {
        assertEquals(DV, evidenceOf(sig(dv = true)))
        assertEquals(DV, evidenceOf(sig(container = Transfer.PQ, bitstream = Transfer.PQ, sei = Hdr10PlusSei.SEEN, dv = true)))
    }

    @Test
    fun containerPqStaysPossibleUntilACompleteScanSawNoSei() {
        val pq = sig(container = Transfer.PQ)
        assertEquals(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, evidenceOf(pq))
        for (o in listOf(ScanOutcome.TIMEOUT, ScanOutcome.ERROR, ScanOutcome.SKIPPED)) {
            assertEquals("$o", PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, evidenceOf(pq.copy(scan = o, hdr10Plus = Hdr10PlusSei.SCANNED_NONE, scanAuCount = 200)))
        }
        assertEquals("47 AUs", PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, evidenceOf(completeNone.copy(containerTransfer = Transfer.PQ, scanAuCount = 47)))
        assertEquals(PQ_HDR10PLUS_ABSENT, evidenceOf(completeNone.copy(containerTransfer = Transfer.PQ)))
        assertEquals(PQ_HDR10PLUS_ABSENT, evidenceOf(completeNone.copy(bitstreamTransfer = Transfer.PQ)))
        assertEquals(PQ_HDR10PLUS_PRESENT, evidenceOf(pq.copy(hdr10Plus = Hdr10PlusSei.SEEN)))
    }

    @Test
    fun conflictsAndUnspecifiedFailClosed() {
        assertEquals(UNKNOWN, evidenceOf(sig()))
        assertEquals(UNKNOWN, evidenceOf(sig(container = Transfer.UNSPECIFIED, bitstream = Transfer.UNSPECIFIED, decoder = Transfer.UNSPECIFIED)))
        // SDR vs PQ / HLG vs PQ / SDR vs HLG across any sources: no verdict
        assertEquals(UNKNOWN, evidenceOf(sig(container = Transfer.SDR_EXPLICIT, bitstream = Transfer.PQ)))
        assertEquals(UNKNOWN, evidenceOf(sig(container = Transfer.SDR_EXPLICIT, decoder = Transfer.PQ)))
        assertEquals(UNKNOWN, evidenceOf(sig(container = Transfer.HLG, bitstream = Transfer.SDR_EXPLICIT)))
        assertEquals(SDR_CONFIRMED, evidenceOf(sig(container = Transfer.SDR_EXPLICIT, decoder = Transfer.UNSPECIFIED)))
        assertEquals(SDR_CONFIRMED, evidenceOf(sig(bitstream = Transfer.SDR_EXPLICIT)))
        assertEquals(HLG, evidenceOf(sig(bitstream = Transfer.HLG)))
    }

    @Test
    fun positiveHdr10PlusSightingAlwaysBlocksEvenAgainstSdrContainer() {
        for (t in Transfer.entries) {
            assertEquals("container $t", PQ_HDR10PLUS_PRESENT, evidenceOf(sig(container = t, sei = Hdr10PlusSei.SEEN)))
            assertEquals("bitstream $t", PQ_HDR10PLUS_PRESENT, evidenceOf(sig(bitstream = t, sei = Hdr10PlusSei.SEEN)))
        }
    }

    @Test
    fun hevcScanResultMapsToSignalsWithoutAVerdict() {
        // a result is raw data; only evidenceOf turns it into evidence
        val r = HevcScanResult(Transfer.PQ, Hdr10PlusSei.SCANNED_NONE, ScanOutcome.COMPLETE, 48)
        assertEquals(PQ_HDR10PLUS_ABSENT, evidenceOf(sig(bitstream = r.transfer, sei = r.hdr10Plus, scan = r.outcome, au = r.auCount)))
        val timedOut = HevcScanResult(Transfer.PQ, Hdr10PlusSei.NOT_SCANNED, ScanOutcome.TIMEOUT, 12)
        assertEquals(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, evidenceOf(sig(bitstream = timedOut.transfer, sei = timedOut.hdr10Plus, scan = timedOut.outcome, au = timedOut.auCount)))
        assertEquals(UNKNOWN, evidenceOf(sig(bitstream = Transfer.UNSPECIFIED, sei = Hdr10PlusSei.SCANNED_NONE, scan = ScanOutcome.COMPLETE, au = 48)))
    }

    @Test
    fun scanIsOnlyNeededWhereItCanChangeTheVerdict() {
        val hevc = "video/hevc"
        assertTrue(hevcScanNeeded(hevc, null, UNKNOWN, displaySupportsHdr10Plus = false))
        assertTrue(hevcScanNeeded(hevc, null, UNKNOWN, displaySupportsHdr10Plus = true))
        assertTrue(hevcScanNeeded(hevc, null, PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, displaySupportsHdr10Plus = true))
        assertFalse("plain display treats PQ as eligible already", hevcScanNeeded(hevc, null, PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, displaySupportsHdr10Plus = false))
        for (settled in listOf(SDR_CONFIRMED, HLG, DV, PQ_HDR10PLUS_ABSENT, PQ_HDR10PLUS_PRESENT)) {
            assertFalse("$settled", hevcScanNeeded(hevc, null, settled, displaySupportsHdr10Plus = true))
        }
        // non-HEVC: no scan, container evidence only
        for (mime in listOf("video/avc", "video/x-vnd.on2.vp9", "video/av01", "video/mp4v-es", null)) {
            assertFalse("$mime", hevcScanNeeded(mime, null, UNKNOWN, displaySupportsHdr10Plus = true))
        }
        // DV with an HEVC base layer (dvhe) is scanned, AVC-based DV (dvav) is not
        assertTrue(hevcScanNeeded("video/dolby-vision", "dvhe.08.06", PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, displaySupportsHdr10Plus = true))
        assertFalse(hevcScanNeeded("video/dolby-vision", "dvav.09.06", PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, displaySupportsHdr10Plus = true))
    }

    // ---- policy table -----------------------------------------------------------------------------

    @Test
    fun duneBaseLayerWithoutHdr10PlusSeiGets23976OnAnHdr10PlusDisplay() {
        val display = tv(true, 23.976f, 24f, 29.97f, 30f, 59.94f, 60f)
        // DV P7/P8.1 base layer -> unscanned PQ; the scan found no HDR10+ SEI -> ABSENT -> ALWAYS at 23.976
        val evidence = evidenceOf(completeNone.copy(containerTransfer = Transfer.PQ))
        val d = decide(evidence, display)
        assertEquals(ALWAYS, d.policy)
        assertFalse(d.hdrBlocked)
        assertEquals(23.976f, FrameRatePolicyRules.requestRateFor(23.976f, display.refreshRatesHz))
        // before the scan decides (or if it times out) the same title is held steady
        assertEquals(SEAMLESS_ONLY, decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, display).policy)
        assertTrue(decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, display).hdrBlocked)
    }

    @Test
    fun untaggedHdr10PlusRemuxIsSeamlessOnlyOnceTheScanSeesIt() {
        val display = tv(true, 23.976f, 24f, 60f)
        val evidence = evidenceOf(sig(container = Transfer.PQ, sei = Hdr10PlusSei.SEEN, scan = ScanOutcome.COMPLETE, au = 3))
        val d = decide(evidence, display, tag = ContentHdrTag.UNKNOWN)
        assertEquals(SEAMLESS_ONLY, d.policy)
        assertTrue(d.hdrBlocked)
        // the same stream on a display that has no HDR10+ is not blocked
        assertEquals(ALWAYS, decide(evidence, tv(false, 23.976f, 60f)).policy)
    }

    @Test
    fun hdrTagOnlyBlocksNeverLifts() {
        val display = tv(true, 23.976f, 24f)
        // tag + positive ABSENT -> still blocked
        assertEquals(SEAMLESS_ONLY, decide(PQ_HDR10PLUS_ABSENT, display, tag = ContentHdrTag.HDR10_PLUS).policy)
        assertEquals(SEAMLESS_ONLY, decide(SDR_CONFIRMED, display, tag = ContentHdrTag.HDR10_PLUS).policy)
        // no tag + unknown / unscanned PQ -> still blocked (an absent tag proves nothing)
        for (ev in listOf(UNKNOWN, PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, DV, PQ_HDR10PLUS_PRESENT)) {
            assertEquals("$ev", SEAMLESS_ONLY, decide(ev, display, tag = ContentHdrTag.UNKNOWN).policy)
        }
        assertEquals(ALWAYS, decide(PQ_HDR10PLUS_ABSENT, display).policy)
    }

    @Test
    fun alwaysStillNeedsTwentyMinutesAndAMatchingMode() {
        val display = tv(true, 23.976f, 24f)
        assertEquals(SEAMLESS_ONLY, decide(PQ_HDR10PLUS_ABSENT, display, durationMs = 20L * 60_000L - 1).policy)
        assertEquals(ALWAYS, decide(PQ_HDR10PLUS_ABSENT, display, durationMs = 20L * 60_000L).policy)
        assertEquals(SEAMLESS_ONLY, decide(PQ_HDR10PLUS_ABSENT, tv(true, 60f)).policy)
        // prefs still win
        assertEquals(OFF, frameRateDecision(FrameRateContent(23.976f, SDR_CONFIRMED, movie), display, MatchFrameRateMode.OFF).policy)
    }

    // ---- nearest rate: 23.976<->24, 29.97<->30, 59.94<->60 ---------------------------------------------

    @Test
    fun content23976UsesTheDisplays24WhenThereIsNo23976Mode() {
        val rates = listOf(24f, 30f, 60f)
        assertEquals(24f, FrameRatePolicyRules.requestRateFor(23.976f, rates))
        assertEquals(ALWAYS, decide(SDR_CONFIRMED, tv(false, 24f, 60f)).policy)
        assertTrue(FrameRatePolicyRules.hasMatchingRate(23.976f, rates))
        assertFalse("strict check (used once the rate is resolved) does not relax", FrameRatePolicyRules.hasMatchingRate(23.976f, rates, relaxed = false))
        assertTrue(FrameRatePolicyRules.hasMatchingRate(24f, rates, relaxed = false))
    }

    @Test
    fun pairsAreRelaxedBothWaysAndForTheirMultiples() {
        assertEquals(30f, FrameRatePolicyRules.requestRateFor(29.97f, listOf(30f, 60f)))
        assertEquals(60f, FrameRatePolicyRules.requestRateFor(59.94f, listOf(24f, 60f)))
        // multiples: the requested rate is the content rate (partner), the display runs it at k x
        assertEquals(30f, FrameRatePolicyRules.requestRateFor(29.97f, listOf(60f))) // 30 x 2
        assertEquals(24f, FrameRatePolicyRules.requestRateFor(23.976f, listOf(48f))) // 24 x 2
        assertEquals(23.976f, FrameRatePolicyRules.requestRateFor(24f, listOf(23.976f)))
        assertEquals(29.97f, FrameRatePolicyRules.requestRateFor(30f, listOf(29.97f, 59.94f)))
        assertEquals(60f, FrameRatePolicyRules.requestRateFor(59.94f, listOf(120f))) // 60 x 2
    }

    @Test
    fun exactModeIsPreferredAndOtherRatesAreNeverRelaxed() {
        assertEquals(23.976f, FrameRatePolicyRules.requestRateFor(23.976f, listOf(24f, 23.976f, 60f)))
        assertEquals(59.94f, FrameRatePolicyRules.requestRateFor(59.94f, listOf(60f, 59.94f)))
        assertNull(FrameRatePolicyRules.requestRateFor(25f, listOf(24f, 30f, 60f)))
        assertNull(FrameRatePolicyRules.requestRateFor(24f, listOf(25f, 50f)))
        assertNull(FrameRatePolicyRules.requestRateFor(23.976f, listOf(25f, 60f)))
        assertNull(FrameRatePolicyRules.requestRateFor(0f, listOf(24f)))
        assertNull(FrameRatePolicyRules.requestRateFor(Float.NaN, listOf(24f)))
        assertNull(FrameRatePolicyRules.requestRateFor(23.976f, emptyList()))
    }

    // ---- HUD line ---------------------------------------------------------------------------------------

    private fun hud(fps: Float, hz: Float, d: FrameRateDecision?) = frameRateHudLine(fps, hz, d)

    @Test
    fun hudShowsTheMatchedRateInPlainWords() {
        val d = decide(PQ_HDR10PLUS_ABSENT, tv(true, 23.976f, 60f))
        assertEquals("23.976 · TV 23.976 Hz", hud(23.976f, 23.976f, d))
        assertEquals("24 · TV 24 Hz", hud(24f, 24f, decide(SDR_CONFIRMED, tv(false, 24f), fps = 24f)))
        // 23.976 content running on the display's 24 Hz mode counts as matched
        assertEquals("23.976 · TV 24 Hz", hud(23.976f, 24f, decide(SDR_CONFIRMED, tv(false, 24f))))
    }

    @Test
    fun hudSaysWhyTheRateWasKeptSteady() {
        val display = tv(true, 24f, 60f)
        assertEquals("TV 60 Hz (HDR10+ — kept steady)", hud(23.976f, 60f, decide(PQ_HDR10PLUS_PRESENT, display)))
        assertEquals("TV 60 Hz (HDR10+ — kept steady)", hud(23.976f, 60f, decide(SDR_CONFIRMED, display, tag = ContentHdrTag.HDR10_PLUS)))
        assertEquals("TV 60 Hz (colour unknown — kept steady)", hud(23.976f, 60f, decide(UNKNOWN, display)))
        assertEquals("TV 60 Hz (HDR10+ not ruled out — kept steady)", hud(23.976f, 60f, decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, display)))
        assertEquals("TV 60 Hz (Dolby Vision — kept steady)", hud(23.976f, 60f, decide(DV, display)))
    }

    @Test
    fun hudDoesNotBlameHdrWhenTheDisplayOrDurationDecided() {
        val shortClip = decide(SDR_CONFIRMED, tv(true, 24f, 60f), durationMs = 60_000L)
        assertEquals("TV 60 Hz (kept steady)", hud(23.976f, 60f, shortClip))
        val off = frameRateDecision(FrameRateContent(23.976f, SDR_CONFIRMED, movie), tv(true, 24f), MatchFrameRateMode.OFF)
        assertEquals("TV 60 Hz (match off)", hud(23.976f, 60f, off))
        val pending = decide(SDR_CONFIRMED, tv(false, 24f, 60f))
        assertEquals("23.976 · TV 60 Hz (switch requested)", hud(23.976f, 60f, pending))
    }

    @Test
    fun hudFallsBackWithoutADecisionAndIsBlankWithoutContentRate() {
        assertEquals("23.976 content · TV 60 Hz", hud(23.976f, 60f, null))
        assertEquals("", hud(0f, 60f, null))
        val d = decide(UNKNOWN, tv(true, 24f))
        assertEquals("", hud(0f, 60f, d))
        assertEquals("", hud(Float.NaN, 60f, d))
        assertEquals("23.976 content", hud(23.976f, 0f, d))
    }
}
