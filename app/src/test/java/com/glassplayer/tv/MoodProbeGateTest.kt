package com.glassplayer.tv

import com.glassplayer.tv.hub.data.DisplayCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Root cause: the PixelCopy mood probe was gated on the display-capped hdrBadge, so a known-SDR display playing an
 * HDR Media3 stream (empty badge) was probed every 2.5 s. The gate now uses uncapped content evidence.
 */
class MoodProbeGateTest {
    private val sdrDisplay: Set<Int> = emptySet()
    private val hdrDisplay = setOf(DisplayCapabilities.HDR_TYPE_HDR10, DisplayCapabilities.HDR_TYPE_HLG)
    private val hdrEvidence = listOf(
        ContentHdrEvidence.DV,
        ContentHdrEvidence.HLG,
        ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE,
        ContentHdrEvidence.PQ_HDR10PLUS_PRESENT
    )

    /** What MainActivity does: one probe attempt per tick, so "schedules" = allowed ? 1 : 0. */
    private fun probeSchedules(engine: String, evidence: ContentHdrEvidence): Int =
        if (moodProbeAllowed(engine, isHdrContentEvidence(evidence))) 1 else 0

    @Test
    fun `evidence verdicts map to content hdr without any display input`() {
        hdrEvidence.forEach { assertTrue("$it", isHdrContentEvidence(it)) }
        assertFalse(isHdrContentEvidence(ContentHdrEvidence.SDR_CONFIRMED))
        assertFalse(isHdrContentEvidence(ContentHdrEvidence.UNKNOWN))
    }

    @Test
    fun `known SDR display with an HDR stream has an empty badge but schedules no probe`() {
        hdrEvidence.forEach { ev ->
            // The old gate read this capped badge: blank on an SDR display, so it wrongly allowed the probe.
            assertEquals("", hdrChipOf(ev, hdrTypes = sdrDisplay))
            assertEquals("$ev", 0, probeSchedules(ENGINE_MEDIA3, ev))
        }
    }

    @Test
    fun `HDR display with an HDR stream keeps the no-probe behaviour of a non-blank badge`() {
        hdrEvidence.forEach { ev ->
            assertTrue(hdrChipOf(ev, hdrTypes = hdrDisplay).isNotBlank())
            assertEquals("$ev", 0, probeSchedules(ENGINE_MEDIA3, ev))
        }
    }

    @Test
    fun `unknown display is not capped`() {
        hdrEvidence.forEach { ev ->
            assertTrue(hdrChipOf(ev, hdrTypes = null).isNotBlank())
            assertEquals("$ev", 0, probeSchedules(ENGINE_MEDIA3, ev))
        }
    }

    @Test
    fun `SDR or unknown stream on Media3 still probes`() {
        assertEquals(1, probeSchedules(ENGINE_MEDIA3, ContentHdrEvidence.SDR_CONFIRMED))
        assertEquals(1, probeSchedules(ENGINE_MEDIA3, ContentHdrEvidence.UNKNOWN))
    }

    @Test
    fun `non Media3 engine always probes whatever the stream`() {
        hdrEvidence.forEach { assertEquals("$it", 1, probeSchedules(ENGINE_MPV, it)) }
        assertTrue(moodProbeAllowed(ENGINE_MPV, contentHdr = true))
    }
}
