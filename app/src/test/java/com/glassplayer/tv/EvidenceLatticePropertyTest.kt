package com.glassplayer.tv

import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The evidence lattice, exhaustively: every combination of raw signals goes through the REAL policy
 * ([evidenceOf] -> [frameRateDecision]) on an HDR10+ display that has a 23.976 mode. ALWAYS may only come out of a
 * complete positive chain; unspecified / absent / timed-out / short scans can never lift the guard.
 */
class EvidenceLatticePropertyTest {

    private val display = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = setOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS),
        refreshRatesHz = listOf(23.976f, 24f, 60f)
    )

    private fun policyOf(s: EvidenceSignals): FrameRatePolicy =
        frameRateDecision(FrameRateContent(23.976f, evidenceOf(s), 150L * 60_000L), display, MatchFrameRateMode.MOVIES).policy

    /** Independent oracle: the only chains that may produce ALWAYS on an HDR10+ display. */
    private fun alwaysAllowed(s: EvidenceSignals): Boolean {
        val all = listOf(s.containerTransfer, s.bitstreamTransfer, s.decoderTransfer)
        val pq = Transfer.PQ in all
        val hlg = Transfer.HLG in all
        val sdr = s.containerTransfer == Transfer.SDR_EXPLICIT || s.bitstreamTransfer == Transfer.SDR_EXPLICIT
        if (s.nativeDv || s.hdr10Plus == Hdr10PlusSei.SEEN) return false
        return when {
            pq -> !hlg && !sdr && s.scan == ScanOutcome.COMPLETE && s.hdr10Plus == Hdr10PlusSei.SCANNED_NONE &&
                s.scanAuCount >= HevcStreamScanner.MIN_ACCESS_UNITS
            hlg -> !sdr
            else -> sdr
        }
    }

    @Test
    fun alwaysIsReachableOnlyThroughACompletePositiveChain_fullCartesianProduct() {
        var combos = 0
        var always = 0
        for (c in Transfer.entries) for (b in Transfer.entries) for (d in Transfer.entries)
            for (sei in Hdr10PlusSei.entries) for (o in ScanOutcome.entries) for (n in intArrayOf(0, 1, 47, 48, 200)) {
                val s = EvidenceSignals(c, b, d, sei, o, n, nativeDv = false)
                val policy = policyOf(s)
                combos++
                if (policy == FrameRatePolicy.ALWAYS) always++
                assertEquals("$s", alwaysAllowed(s), policy == FrameRatePolicy.ALWAYS)
                // the named never-conditions, stated directly
                val anyPq = Transfer.PQ in listOf(c, b, d)
                if (anyPq && (o != ScanOutcome.COMPLETE || n < HevcStreamScanner.MIN_ACCESS_UNITS || sei != Hdr10PlusSei.SCANNED_NONE)) {
                    assertTrue("PQ without a complete clean scan must not be ALWAYS: $s", policy != FrameRatePolicy.ALWAYS)
                }
                if (c in setOf(Transfer.UNSPECIFIED, Transfer.ABSENT) && b in setOf(Transfer.UNSPECIFIED, Transfer.ABSENT) && d != Transfer.HLG && d != Transfer.PQ) {
                    assertTrue("no positive colour signal at all must not be ALWAYS: $s", policy != FrameRatePolicy.ALWAYS)
                }
                if (sei == Hdr10PlusSei.SEEN) assertTrue("SEEN is sticky and blocks: $s", policy != FrameRatePolicy.ALWAYS)
            }
        assertEquals(5 * 5 * 5 * 3 * 4 * 5, combos)
        assertTrue("the lattice must still be able to say ALWAYS", always > 0)
    }

    @Test
    fun nativeDvWinsOverEveryOtherSignal() {
        for (c in Transfer.entries) for (b in Transfer.entries) for (d in Transfer.entries) {
            assertEquals(ContentHdrEvidence.DV, evidenceOf(EvidenceSignals(c, b, d, Hdr10PlusSei.SCANNED_NONE, ScanOutcome.COMPLETE, 200, nativeDv = true)))
        }
    }

    /** Model of the scanner contract: COMPLETE only after 48 fresh consecutive AUs of one run that started at an IRAP. */
    @Test
    fun randomFeedSeekResetSequencesNeverCompleteBeforeFortyEightFreshIrapStartedAus() {
        val rnd = java.util.Random(0xC0FFEE)
        val auUs = 41_708L
        repeat(200) { run ->
            val s = HevcStreamScanner()
            s.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(HevcTestStreams.T_PQ)))) // PQ: never settles early
            var count = 0
            var inRun = false
            var lastUs = -1L
            var done = false
            var ts = 0L
            repeat(400) { step ->
                val label = "run $run step $step"
                when (rnd.nextInt(20)) {
                    0 -> { s.reset(); count = 0; inRun = false; lastUs = -1L; done = false }
                    1 -> ts += 1_800_000_000L // unannounced +30 min jump
                    2 -> ts = maxOf(0L, ts - 600_000_000L) // unannounced backwards jump
                    else -> ts += auUs
                }
                val irap = rnd.nextInt(6) == 0
                val flagged = rnd.nextInt(25) == 0
                val nal = if (irap) HevcTestStreams.idr() else HevcTestStreams.slice()
                val r = s.feed(HevcTestStreams.annexB(nal), HevcBitstreamProbe.ANNEX_B, ts, flagged)
                if (!done) {
                    if (flagged || (lastUs >= 0L && kotlin.math.abs(ts - lastUs) > HevcStreamScanner.MAX_PTS_JUMP_US)) { count = 0; inRun = false }
                    lastUs = ts
                    if (inRun) count++ else if (irap) { inRun = true; count = 1 }
                    if (r != null) {
                        assertTrue("$label completed with only $count fresh AUs", count >= HevcStreamScanner.MIN_ACCESS_UNITS)
                        assertEquals(label, ScanOutcome.COMPLETE, r.outcome)
                        done = true
                    } else {
                        assertTrue("$label should have completed at $count AUs", count < HevcStreamScanner.MIN_ACCESS_UNITS)
                    }
                }
            }
        }
    }

    @Test
    fun feedingOnlyNonIrapAusNeverCompletes() {
        val s = HevcStreamScanner()
        s.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(HevcTestStreams.T_PQ))))
        for (i in 0 until 1000) assertNull(s.feed(HevcTestStreams.annexB(HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, i * 41_708L))
        assertNotNull(s.snapshot(ScanOutcome.TIMEOUT))
        assertNull(s.result())
    }
}
