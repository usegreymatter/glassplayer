package com.glassplayer.tv

import com.glassplayer.tv.ContentHdrEvidence.*
import com.glassplayer.tv.FrameRatePolicy.*
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameRatePolicyTest {

    private fun tv(vararg rates: Float) = TvProfile.UNKNOWN.copy(known = true, refreshRatesHz = rates.toList())

    private val movie = 100L * 60_000L
    private val short = 20L * 60_000L - 1
    private val exact20 = 20L * 60_000L
    private val film = tv(24f, 48f, 60f)
    private val ntsc = tv(23.976f, 29.97f, 47.952f, 59.94f)
    private val hdr10PlusTv = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = setOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS),
        refreshRatesHz = listOf(24f, 48f, 60f)
    )

    private fun policy(
        ev: ContentHdrEvidence,
        tv: TvProfile,
        durationMs: Long = movie,
        fps: Float = 24f,
        tag: ContentHdrTag = ContentHdrTag.UNKNOWN,
        mode: MatchFrameRateMode = MatchFrameRateMode.MOVIES
    ) = frameRatePolicy(FrameRateContent(fps, ev, durationMs, tag), tv, mode)

    @Test
    fun evidenceByDisplayTable() {
        // evidence x (hdr10+ display?) -> policy for a long movie with a matching mode
        val expectOnHdr10Plus = mapOf(
            SDR_CONFIRMED to ALWAYS, HLG to ALWAYS, DV to SEAMLESS_ONLY,
            PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE to SEAMLESS_ONLY, UNKNOWN to SEAMLESS_ONLY,
            PQ_HDR10PLUS_PRESENT to SEAMLESS_ONLY, PQ_HDR10PLUS_ABSENT to ALWAYS
        )
        val expectOnPlain = mapOf(
            SDR_CONFIRMED to ALWAYS, HLG to ALWAYS, DV to SEAMLESS_ONLY,
            PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE to ALWAYS, UNKNOWN to SEAMLESS_ONLY,
            PQ_HDR10PLUS_PRESENT to ALWAYS, PQ_HDR10PLUS_ABSENT to ALWAYS
        )
        for (ev in ContentHdrEvidence.entries) {
            assertEquals("hdr10+ tv $ev", expectOnHdr10Plus[ev], policy(ev, hdr10PlusTv))
            assertEquals("plain tv $ev", expectOnPlain[ev], policy(ev, film))
        }
    }

    @Test
    fun durationGateTable() {
        for (ev in listOf(SDR_CONFIRMED, HLG)) {
            assertEquals(SEAMLESS_ONLY, policy(ev, hdr10PlusTv, durationMs = short))
            assertEquals(SEAMLESS_ONLY, policy(ev, hdr10PlusTv, durationMs = 0L))
            assertEquals(ALWAYS, policy(ev, hdr10PlusTv, durationMs = exact20))
        }
        assertEquals(SEAMLESS_ONLY, policy(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, film, durationMs = short))
        assertEquals(ALWAYS, policy(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, film, durationMs = exact20))
    }

    @Test
    fun matchingRateGateTable() {
        assertEquals(ALWAYS, policy(SDR_CONFIRMED, ntsc, fps = 23.976f))
        assertEquals(ALWAYS, policy(SDR_CONFIRMED, tv(47.952f, 60f), fps = 23.976f))
        assertEquals(ALWAYS, policy(HLG, tv(50f, 60f), fps = 25f))
        assertEquals(ALWAYS, policy(SDR_CONFIRMED, tv(23.985f), fps = 23.976f))
        // 24.000 content on a display with only 23.976 is an allowed NTSC/integer pair (v8.9.10); other near misses are not
        assertEquals(ALWAYS, policy(SDR_CONFIRMED, tv(23.976f, 60f), fps = 24f))
        assertEquals(SEAMLESS_ONLY, policy(SDR_CONFIRMED, tv(24.5f, 60f), fps = 24f))
        assertEquals(SEAMLESS_ONLY, policy(SDR_CONFIRMED, tv(60f), fps = 24f))
        assertEquals(SEAMLESS_ONLY, policy(SDR_CONFIRMED, film, fps = 25f))
        assertEquals(SEAMLESS_ONLY, policy(SDR_CONFIRMED, TvProfile.UNKNOWN))
        assertEquals(SEAMLESS_ONLY, policy(SDR_CONFIRMED, film, fps = 0f))
        assertEquals(SEAMLESS_ONLY, policy(SDR_CONFIRMED, film, fps = Float.NaN))
        // matching rate must not lift an unknown/PQ-on-HDR10+ verdict
        assertEquals(SEAMLESS_ONLY, policy(UNKNOWN, hdr10PlusTv, fps = 24f))
    }

    @Test
    fun containerNullOnHdr10PlusTvIsSeamlessOnly() {
        // null container colour info -> ABSENT -> UNKNOWN (never SDR)
        val ev = evidenceOf(EvidenceSignals(containerTransfer = transferOfMedia3(null)))
        assertEquals(UNKNOWN, ev)
        assertEquals(SEAMLESS_ONLY, policy(ev, hdr10PlusTv))
        assertEquals(SEAMLESS_ONLY, policy(ev, film))
    }

    @Test
    fun prefsWin() {
        assertEquals(OFF, policy(SDR_CONFIRMED, film, mode = MatchFrameRateMode.OFF))
        assertEquals(OFF, policy(UNKNOWN, film, mode = MatchFrameRateMode.OFF))
        assertEquals(SEAMLESS_ONLY, policy(SDR_CONFIRMED, film, mode = MatchFrameRateMode.SEAMLESS_ONLY))
    }

    @Test
    fun tagNeverLiftsGuardButCanBlock() {
        for (tag in ContentHdrTag.entries) {
            for (tvp in listOf(hdr10PlusTv, film)) {
                assertEquals("UNKNOWN+$tag", SEAMLESS_ONLY, policy(UNKNOWN, tvp, tag = tag))
            }
            assertEquals("PQ on hdr10+ tv + $tag", SEAMLESS_ONLY, policy(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, hdr10PlusTv, tag = tag))
        }
        // tag can only block
        for (ev in listOf(SDR_CONFIRMED, HLG, PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, PQ_HDR10PLUS_ABSENT, PQ_HDR10PLUS_PRESENT)) {
            assertEquals("tag blocks $ev", SEAMLESS_ONLY, policy(ev, film, tag = ContentHdrTag.HDR10_PLUS))
        }
        assertEquals(ALWAYS, policy(SDR_CONFIRMED, film, tag = ContentHdrTag.UNKNOWN))
    }

    @Test
    fun hdr10PlusDetectionTable() {
        val positives = listOf(
            "HDR10+", "HDR10Plus", "HDR10P", "HDR10.Plus", "HDR10 Plus", "HDR10-Plus", "HDR10_Plus", "HDR10+DV",
            "hdr10plus", "Dune.2160p.HDR10.Plus.mkv", "Dune 2160p HDR10 Plus x265", "Movie.2160p.HDR10+DV.mkv",
            "Movie.2160p.HDR10+x265.mkv", "Movie.2160p.HDR10P.mkv", "Movie 2160p HDR10+ x265",
            "http://h/Movie.HDR10%2BDV.mkv", "http://h/Movie.HDR10%20Plus.mkv"
        )
        for (t in positives) {
            assertTrue("text: $t", isHdr10PlusText(t))
            assertEquals("tag: $t", ContentHdrTag.HDR10_PLUS, contentHdrTagOf(null, t))
        }
        val negatives = listOf("", "HDR10", "Movie.HDR10.mkv", "Movie.HDR10Pro.mkv", "DV", "HDR+DV", "HDR10Plain", "xHDR10+")
        for (t in negatives) assertFalse("text: $t", isHdr10PlusText(t))
        assertFalse(isHdr10PlusText(null))
        assertEquals(ContentHdrTag.HDR10_PLUS, contentHdrTagOf("HDR10+"))
        assertEquals(ContentHdrTag.HDR10_PLUS, contentHdrTagOf("HDR10", "Movie 2160p HDR10+ x265"))
        // plain-HDR tags no longer exist as a lifting signal
        for (t in listOf("HDR10", "DV", "HDR+DV")) assertEquals(ContentHdrTag.UNKNOWN, contentHdrTagOf(t, "Movie.mkv"))
        assertEquals(ContentHdrTag.UNKNOWN, contentHdrTagOf(null))
        assertEquals(ContentHdrTag.UNKNOWN, contentHdrTagOf(null, null, "Movie.HDR10.mkv"))
    }

    @Test
    fun colorTransferEvidenceTable() {
        fun ev(t: Int?) = evidenceOf(EvidenceSignals(containerTransfer = transferOfMedia3(t)))
        assertEquals(Transfer.ABSENT, transferOfMedia3(null))
        assertEquals(Transfer.UNSPECIFIED, transferOfMedia3(androidx.media3.common.Format.NO_VALUE))
        assertEquals(Transfer.UNSPECIFIED, transferOfMedia3(androidx.media3.common.C.COLOR_TRANSFER_LINEAR))
        assertEquals(UNKNOWN, ev(null))
        assertEquals(UNKNOWN, ev(androidx.media3.common.Format.NO_VALUE))
        assertEquals(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, ev(androidx.media3.common.C.COLOR_TRANSFER_ST2084))
        assertEquals(HLG, ev(androidx.media3.common.C.COLOR_TRANSFER_HLG))
        assertEquals(SDR_CONFIRMED, ev(androidx.media3.common.C.COLOR_TRANSFER_SDR))
        assertEquals(SDR_CONFIRMED, ev(androidx.media3.common.C.COLOR_TRANSFER_SRGB))
    }

    @Test
    fun mpvGammaEvidenceTable() {
        fun ev(g: String?) = evidenceOf(EvidenceSignals(containerTransfer = transferOfMpvGamma(g)))
        assertEquals(UNKNOWN, ev(null))
        assertEquals(UNKNOWN, ev(""))
        assertEquals(UNKNOWN, ev("auto"))
        assertEquals(UNKNOWN, ev("weird"))
        assertEquals(UNKNOWN, ev("linear"))
        assertEquals(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, ev("pq"))
        assertEquals(HLG, ev("hlg"))
        assertEquals(SDR_CONFIRMED, ev("bt.1886"))
        assertEquals(SDR_CONFIRMED, ev("srgb"))
    }

    @Test
    fun decoderOutputTransferIsNeverPositiveSdrEvidence() {
        // KEY_COLOR_TRANSFER 3 (SDR_VIDEO) is the codec default for "unspecified": no information
        for (code in listOf(null, 0, 1, 2, 3, 4)) {
            assertEquals("code $code", UNKNOWN, evidenceOf(EvidenceSignals(decoderTransfer = transferOfDecoderOutput(code))))
        }
        assertEquals(Transfer.PQ, transferOfDecoderOutput(6))
        assertEquals(Transfer.HLG, transferOfDecoderOutput(7))
        assertEquals(HLG, evidenceOf(EvidenceSignals(decoderTransfer = transferOfDecoderOutput(7))))
    }

    @Test
    fun cinemaStrategyConstantUntouched() {
        assertEquals(android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS, CINEMA_FRAME_RATE_CHANGE_STRATEGY)
    }
}
