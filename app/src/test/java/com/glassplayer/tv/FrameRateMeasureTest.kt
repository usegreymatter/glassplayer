package com.glassplayer.tv

import com.glassplayer.tv.hub.data.TvProfile
import kotlin.math.roundToLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v8.9.12 T4: the rate comes from the container / sample timestamps, never from wall-clock render counts. */
class FrameRateMeasureTest {
    /** PTS of frame [i] at [fps], quantised to 1 ms like a Matroska timecode, in microseconds. */
    private fun ptsUs(i: Int, fps: Double): Long = (i * 1000.0 / fps).roundToLong() * 1000L

    private fun measure(fps: Double, frames: Int = 600): Float? {
        val meter = PtsFrameRateMeter()
        var result: Float? = null
        for (i in 0 until frames) {
            val r = meter.add(ptsUs(i, fps))
            if (r != null && result == null) result = r
        }
        return result
    }

    @Test fun ptsSpan24p() = assertEquals(24.0f, measure(24.0)!!, 0f)

    @Test fun ptsSpan23976() = assertEquals(23.976f, measure(24000.0 / 1001.0)!!, 0f)

    @Test fun ptsSpanOtherTableRates() {
        assertEquals(25.0f, measure(25.0)!!, 0f)
        assertEquals(50.0f, measure(50.0, 900)!!, 0f)
        assertEquals(29.97f, measure(30000.0 / 1001.0)!!, 0f)
        assertEquals(59.94f, measure(60000.0 / 1001.0, 1200)!!, 0f)
    }

    @Test fun needsAtLeast240FramesPastTheDiscardedFirstTwoSeconds() {
        val meter = PtsFrameRateMeter()
        // 2 s @ 24p = 48 discarded frames, then 239 counted frames: still not enough.
        for (i in 0 until 48 + 239) assertNull(meter.add(ptsUs(i, 24.0)))
        assertNotNull(meter.add(ptsUs(48 + 239, 24.0)))
    }

    @Test fun droppedFrameRestartsTheWindowInsteadOfSkewingTheRate() {
        val meter = PtsFrameRateMeter()
        var result: Float? = null
        for (i in 0 until 700) {
            if (i == 200) continue // one skipped frame
            val r = meter.add(ptsUs(i, 24.0))
            if (r != null && result == null) result = r
        }
        assertEquals(24.0f, result!!, 0f)
    }

    @Test fun seekResetDiscardsTheNextTwoSeconds() {
        val meter = PtsFrameRateMeter()
        for (i in 0 until 100) meter.add(ptsUs(i, 24.0))
        meter.reset()
        val base = 3_600_000_000L
        for (i in 0 until 48 + 239) assertNull(meter.add(base + ptsUs(i, 24.0)))
        assertNotNull(meter.add(base + ptsUs(48 + 239, 24.0)))
    }

    @Test fun unknownRateIsNullNotAGuess() {
        assertNull(measure(37.0))
        assertNull(FrameRateSnap.snap(26.5, FrameRateSnap.DECLARED_REL_TOLERANCE))
    }

    @Test fun defaultDurationMapsToExactRates() {
        assertEquals(23.976f, FrameRateSnap.fromDefaultDurationNs(41_708_333L)!!, 0f)
        assertEquals(24.0f, FrameRateSnap.fromDefaultDurationNs(41_666_667L)!!, 0f)
        assertEquals(50.0f, FrameRateSnap.fromDefaultDurationNs(20_000_000L)!!, 0f)
        assertEquals(25.0f, FrameRateSnap.fromDefaultDurationNs(40_000_000L)!!, 0f)
        assertEquals(29.97f, FrameRateSnap.fromDefaultDurationNs(33_366_667L)!!, 0f)
        assertNull(FrameRateSnap.fromDefaultDurationNs(0L))
        assertNull(FrameRateSnap.fromDefaultDurationNs(-5L))
        assertNull(FrameRateSnap.fromDefaultDurationNs(27_000_000L)) // 37.04 fps: not in the table
    }

    @Test fun normalizeSnapsTheMeasuredHlg50() {
        assertEquals(50.0f, normalizeCinemaFrameRate(49.83f)!!, 0f)
        assertEquals(50.0f, normalizeCinemaFrameRate(49.82561f)!!, 0f)
        assertEquals(48.0f, normalizeCinemaFrameRate(48.0f)!!, 0f)
        assertEquals(47.952f, normalizeCinemaFrameRate(47.95f)!!, 0f)
        assertEquals(30.0f, normalizeCinemaFrameRate(30.0f)!!, 0f)
        assertEquals(60.0f, normalizeCinemaFrameRate(60.0f)!!, 0f)
        assertEquals(23.976f, normalizeCinemaFrameRate(23.976f)!!, 0f)
        assertEquals(24.0f, normalizeCinemaFrameRate(24.0f)!!, 0f)
    }

    private fun tv(vararg hz: Float) = TvProfile(
        known = true, hdrTypes = emptySet(), refreshRatesHz = hz.toList(), currentRefreshHz = 60f,
        supportsAllm = false, brandPnpId = null, manufactureYear = null, acceptedPassthroughFormats = emptySet()
    )

    @Test fun hlg50fps21MinuteAutoPicksA50HzMode() {
        val fps = normalizeCinemaFrameRate(49.83f)!!
        val tv = tv(24f, 50f, 60f)
        val decision = frameRateDecision(
            FrameRateContent(fps, evidenceOf(EvidenceSignals(bitstreamTransfer = Transfer.HLG)), 21 * 60_000L),
            tv, MatchFrameRateMode.MOVIES
        )
        assertEquals(FrameRatePolicy.ALWAYS, decision.policy)
        assertEquals(50f, FrameRatePolicyRules.requestRateFor(fps, tv.refreshRatesHz)!!, 0f)
    }

    @Test fun fiftyFpsOnA60HzOnlyDisplayStaysSeamless() {
        val decision = frameRateDecision(
            FrameRateContent(50f, ContentHdrEvidence.HLG, 21 * 60_000L), tv(60f), MatchFrameRateMode.MOVIES
        )
        assertEquals(FrameRatePolicy.SEAMLESS_ONLY, decision.policy)
    }

    // ---- fix round: scope-4 gate, early gaps, one snap table, DV 8.4 ----

    @Test fun ntscAndIntegerSixtyFamilyNeverGetAlwaysInAuto() {
        val tv = tv(24f, 25f, 30f, 50f, 60f, 29.97f, 59.94f)
        for (fps in listOf(29.97f, 30f, 59.94f, 60f)) {
            val d = frameRateDecision(FrameRateContent(fps, ContentHdrEvidence.SDR_CONFIRMED, 21 * 60_000L), tv, MatchFrameRateMode.MOVIES)
            assertEquals("fps=$fps", FrameRatePolicy.SEAMLESS_ONLY, d.policy)
        }
        for (fps in listOf(23.976f, 24f, 25f, 47.952f, 48f, 50f)) {
            val d = frameRateDecision(
                FrameRateContent(fps, ContentHdrEvidence.SDR_CONFIRMED, 21 * 60_000L),
                tv(23.976f, 24f, 25f, 47.952f, 48f, 50f, 60f), MatchFrameRateMode.MOVIES
            )
            assertEquals("fps=$fps", FrameRatePolicy.ALWAYS, d.policy)
        }
    }

    @Test fun dropAtFirstFramesDoesNotPoisonTheWindow() {
        for (k in listOf(1, 2, 3, 49, 50, 51)) {
            val meter = PtsFrameRateMeter()
            var result: Float? = null
            for (i in 0 until 1200) {
                if (i == k) continue
                val r = meter.add(ptsUs(i, 24.0))
                if (r != null && result == null) result = r
            }
            assertEquals("drop at $k", 24.0f, result!!, 0f)
        }
    }

    @Test fun dropAtFrame49On23976StaysExact() {
        val meter = PtsFrameRateMeter()
        var result: Float? = null
        for (i in 0 until 1200) {
            if (i == 49) continue
            val r = meter.add(ptsUs(i, 24000.0 / 1001.0))
            if (r != null && result == null) result = r
        }
        assertEquals(23.976f, result!!, 0f)
    }

    @Test fun normalizeUsesTheSingleSnapTable() {
        assertEquals(24.0f, normalizeCinemaFrameRate(23.99f)!!, 0f)
        assertEquals(60.0f, normalizeCinemaFrameRate(59.98f)!!, 0f)
        assertEquals(48.0f, normalizeCinemaFrameRate(47.98f)!!, 0f)
        assertEquals(59.94f, normalizeCinemaFrameRate(59.94f)!!, 0f)
        assertEquals(29.97f, normalizeCinemaFrameRate(29.97f)!!, 0f)
        assertNull(normalizeCinemaFrameRate(37.0f))
        assertNull(normalizeCinemaFrameRate(0f))
        assertNull(normalizeCinemaFrameRate(Float.NaN))
    }

    @Test fun dolbyVisionProfile84BaseLayerIsHlg() {
        assertEquals(Transfer.HLG, dvBaseLayerTransfer(androidx.media3.common.C.COLOR_TRANSFER_HLG))
        assertEquals(Transfer.PQ, dvBaseLayerTransfer(androidx.media3.common.C.COLOR_TRANSFER_ST2084))
        assertEquals(Transfer.PQ, dvBaseLayerTransfer(null))
        val evidence = evidenceOf(EvidenceSignals(containerTransfer = dvBaseLayerTransfer(androidx.media3.common.C.COLOR_TRANSFER_HLG)))
        assertEquals(ContentHdrEvidence.HLG, evidence)
        assertEquals("HLG", hdrChipOf(evidence))
    }

    // ---- MkvProbe: DefaultDuration of the video track ----

    private fun el(id: ByteArray, payload: ByteArray): ByteArray = id + byteArrayOf((0x80 or payload.size).toByte()) + payload
    private fun uint(v: Long, bytes: Int) = ByteArray(bytes) { ((v shr (8 * (bytes - 1 - it))) and 0xFF).toByte() }
    private fun track(number: Long, type: Long, durationNs: Long?): ByteArray {
        var body = el(byteArrayOf(0xD7.toByte()), uint(number, 1)) + el(byteArrayOf(0x83.toByte()), uint(type, 1))
        if (durationNs != null) body += el(byteArrayOf(0x23, 0xE3.toByte(), 0x83.toByte()), uint(durationNs, 4))
        return el(byteArrayOf(0xAE.toByte()), body)
    }

    @Test fun mkvProbeReadsVideoDefaultDurationsOnly() {
        val tracks = el(
            byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B),
            track(1, 1, 41_708_333L) + track(2, 2, 21_333_333L) + track(3, 1, null)
        )
        val parsed = MkvProbe.videoDefaultDurationsOf(tracks)
        assertEquals(mapOf(1L to 41_708_333L), parsed)
        assertEquals(23.976f, FrameRateSnap.fromDefaultDurationNs(parsed.getValue(1L))!!, 0f)
    }

    @Test fun mkvProbeKeepsTracksApartByNumber() {
        val tracks = el(byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B), track(1, 1, 41_666_667L) + track(4, 1, 20_000_000L))
        val parsed = MkvProbe.videoDefaultDurationsOf(tracks)
        assertEquals(24.0f, FrameRateSnap.fromDefaultDurationNs(parsed.getValue(1L))!!, 0f)
        assertEquals(50.0f, FrameRateSnap.fromDefaultDurationNs(parsed.getValue(4L))!!, 0f)
        assertTrue(MkvProbe.videoDefaultDurationsOf(ByteArray(3)).isEmpty())
    }

    // ---- Format.id <-> Matroska TrackNumber ----

    @Test fun formatIdPicksTheMatchingVideoTrackNotTheFirst() {
        val tracks = el(
            byteArrayOf(0x16, 0x54, 0xAE.toByte(), 0x6B),
            track(1, 1, 41_708_333L) + track(2, 2, 21_333_333L) + track(7, 1, 20_000_000L)
        )
        val durations = MkvProbe.videoDefaultDurationsOf(tracks)
        assertEquals(23.976f, FrameRateSnap.fromDefaultDurationNs(selectedDefaultDurationNs(durations, "1")!!)!!, 0f)
        assertEquals(50.0f, FrameRateSnap.fromDefaultDurationNs(selectedDefaultDurationNs(durations, "7")!!)!!, 0f)
        assertNull(selectedDefaultDurationNs(durations, "2")) // an audio track number is not a video track
    }

    @Test fun nonNumericOrUnknownIdAmongSeveralYieldsNone() {
        val durations = mapOf(1L to 41_708_333L, 7L to 20_000_000L)
        assertNull(selectedDefaultDurationNs(durations, "video-1"))
        assertNull(selectedDefaultDurationNs(durations, "9"))
        assertNull(selectedDefaultDurationNs(durations, ""))
        assertEquals(20_000_000L, selectedDefaultDurationNs(mapOf(7L to 20_000_000L), null)) // lone track, no selection yet
        assertNull(selectedDefaultDurationNs(durations, null)) // ambiguous without a selection
    }

    // ---- PTS meter: seek race (stale pre-seek frame lands after reset) ----

    /** Models the playback looper: posted tasks run in order, interleaved with frames fed on the same "thread". */
    private class FakeLooper {
        val queue = ArrayDeque<Runnable>()
        fun post(r: Runnable) { queue.addLast(r) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    /** Seek from [fromUs] to [toUs]: one stale frame at the old position is already in flight when the reset is posted. */
    private fun assertDiscardIsAFull2sAfterSeek(fromUs: Long, toUs: Long) {
        val meter = PtsFrameRateMeter()
        val looper = FakeLooper()
        for (i in 0 until 100) meter.add(fromUs + ptsUs(i, 24.0))
        postMeterReset(looper::post, meter)       // main thread: onPositionDiscontinuity(SEEK)
        meter.add(fromUs + ptsUs(100, 24.0))      // playback thread: stale frame, ordered BEFORE the reset
        looper.drain()                            // playback thread runs the reset
        for (i in 0 until 48 + 239) assertNull("frame $i", meter.add(toUs + ptsUs(i, 24.0)))
        assertEquals(24.0f, meter.add(toUs + ptsUs(48 + 239, 24.0))!!, 0f)
    }

    @Test fun forwardSeekDiscardsAFull2sFromTheFirstPostResetFrame() =
        assertDiscardIsAFull2sAfterSeek(0L, 3_600_000_000L)

    @Test fun shortForwardSeekOf400msDiscardsAFull2s() {
        // 400 ms was below the old 500 ms SEEK_GAP heuristic and was missed.
        val from = 0L
        assertDiscardIsAFull2sAfterSeek(from, from + ptsUs(100, 24.0) + 400_000L)
    }

    @Test fun backwardSeekDiscardsAFull2sFromTheFirstPostResetFrame() =
        assertDiscardIsAFull2sAfterSeek(3_600_000_000L, 0L)

    @Test fun resetIsDeferredToThePostedThreadNotRunInline() {
        val meter = PtsFrameRateMeter()
        val looper = FakeLooper()
        for (i in 0 until 60) meter.add(ptsUs(i, 24.0))
        postMeterReset(looper::post, meter)
        assertEquals(1, looper.queue.size) // nothing reset on the caller's thread
    }

    @Test fun backwardSeekWithoutResetReseedsTheDiscard() {
        val meter = PtsFrameRateMeter()
        val old = 3_600_000_000L
        for (i in 0 until 400) meter.add(old + ptsUs(i, 24.0))
        for (i in 0 until 48 + 239) assertNull(meter.add(ptsUs(i, 24.0)))
        assertNotNull(meter.add(ptsUs(48 + 239, 24.0)))
    }

    // ---- override replay: the first fps to arrive applies the current override ----

    @Test fun overrideOnOrOffAppliesWithoutEvidenceButAutoWaits() {
        for (o in listOf(TitleFrameRateOverride.ON, TitleFrameRateOverride.OFF)) {
            assertTrue(canApplyFrameRate(o, formatEvidenceReady = false, fps = 23.976f))
            assertTrue(canApplyFrameRate(o, formatEvidenceReady = true, fps = 23.976f))
        }
        assertTrue(!canApplyFrameRate(TitleFrameRateOverride.AUTO, false, 23.976f))
        assertTrue(canApplyFrameRate(TitleFrameRateOverride.AUTO, true, 23.976f))
    }

    @Test fun unknownFpsNeverApplies() {
        for (o in TitleFrameRateOverride.values()) for (ready in listOf(false, true)) {
            assertTrue(!canApplyFrameRate(o, ready, 0f))
        }
    }

    @Test fun overrideSetBeforeFpsAndEvidenceAppliesTheMomentFpsArrives() {
        // ON chosen first; fps (DefaultDuration) arrives while evidence is not ready: the gate is open, the latch (0f, null) fires.
        assertTrue(canApplyFrameRate(TitleFrameRateOverride.ON, false, 23.976f))
        assertTrue(shouldReapplyFrameRate(23.976f, 0f, ContentHdrEvidence.UNKNOWN, null))
        // once applied it is latched; late evidence or a changed rate re-runs the decision.
        val ev = ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
        assertTrue(!shouldReapplyFrameRate(23.976f, 23.976f, ev, ev))
        assertTrue(shouldReapplyFrameRate(23.976f, 23.976f, ContentHdrEvidence.HLG, ev))
        assertTrue(shouldReapplyFrameRate(24f, 23.976f, ev, ev))
    }

    @Test fun evidenceReadyFlipReplaysAKnownRateExactlyOnce() {
        // trace B: DefaultDuration (23.976) arrived first; applyFormatSignals then flips ready.
        assertTrue(shouldReplayOnEvidenceReady(wasReady = false, nowReady = true, detectedFps = 23.976f))
        assertTrue(!shouldReplayOnEvidenceReady(true, true, 23.976f))   // already ready: no replay
        assertTrue(!shouldReplayOnEvidenceReady(false, false, 23.976f)) // still not ready
        assertTrue(!shouldReplayOnEvidenceReady(false, true, 0f))       // no fps yet: the fps arrival applies it
        // and the replayed call passes the AUTO gate that previously dropped it
        assertTrue(canApplyFrameRate(TitleFrameRateOverride.AUTO, true, 23.976f))
    }
}
