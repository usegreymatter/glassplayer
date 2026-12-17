package com.glassplayer.tv

import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The evidence lattice, exhaustively: every combination of raw signals goes through the REAL policy
 * ([evidenceOf] -> [frameRateDecision]) on an HDR10+ display that has a 23.976 mode. ALWAYS may only come out of an
 * explicit SDR / HLG chain; PQ, unspecified and absent signals can never lift the guard.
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
        if (s.nativeDv || s.decoderHdr10Plus) return false
        return when {
            pq -> false
            hlg -> !sdr
            else -> sdr
        }
    }

    @Test
    fun alwaysIsReachableOnlyThroughAnExplicitSdrOrHlgChain_fullCartesianProduct() {
        var combos = 0
        var always = 0
        for (c in Transfer.entries) for (b in Transfer.entries) for (d in Transfer.entries) for (plus in listOf(false, true)) {
            val s = EvidenceSignals(c, b, d, plus, nativeDv = false)
            val policy = policyOf(s)
            combos++
            if (policy == FrameRatePolicy.ALWAYS) always++
            assertEquals("$s", alwaysAllowed(s), policy == FrameRatePolicy.ALWAYS)
            // the named never-conditions, stated directly
            if (Transfer.PQ in listOf(c, b, d)) assertTrue("PQ must not be ALWAYS on an HDR10+ display: $s", policy != FrameRatePolicy.ALWAYS)
            if (c in setOf(Transfer.UNSPECIFIED, Transfer.ABSENT) && b in setOf(Transfer.UNSPECIFIED, Transfer.ABSENT) && d != Transfer.HLG && d != Transfer.PQ) {
                assertTrue("no positive colour signal at all must not be ALWAYS: $s", policy != FrameRatePolicy.ALWAYS)
            }
            if (plus) assertTrue("decoder HDR10+ blocks: $s", policy != FrameRatePolicy.ALWAYS)
        }
        assertEquals(5 * 5 * 5 * 2, combos)
        assertTrue("the lattice must still be able to say ALWAYS", always > 0)
    }

    @Test
    fun eightBitLumaIsSdrOnlyWhenNoTransferSignalExistsAnywhere_fullCartesianProduct() {
        for (c in Transfer.entries) for (b in Transfer.entries) for (d in Transfer.entries) for (plus in listOf(false, true)) for (bits in listOf(null, 8, 10, 12)) {
            val s = EvidenceSignals(c, b, d, plus, nativeDv = false, lumaBitDepth = bits)
            val bare = EvidenceSignals(c, b, d, plus, nativeDv = false)
            val unset = listOf(c, b, d).all { it == Transfer.ABSENT || it == Transfer.UNSPECIFIED }
            if (bits == 8 && unset && !plus) {
                assertEquals("$s", ContentHdrEvidence.SDR_CONFIRMED, evidenceOf(s))
                assertEquals("$s", FrameRatePolicy.ALWAYS, policyOf(s))
            } else {
                // bit depth never changes any other verdict (explicit PQ/HLG/SDR/HDR10+ win; unknown or >8 stays as before)
                assertEquals("$s", evidenceOf(bare), evidenceOf(s))
            }
        }
    }

    @Test
    fun nativeDvWinsOverEveryOtherSignal() {
        for (c in Transfer.entries) for (b in Transfer.entries) for (d in Transfer.entries) {
            assertEquals(ContentHdrEvidence.DV, evidenceOf(EvidenceSignals(c, b, d, true, nativeDv = true)))
        }
    }
}
