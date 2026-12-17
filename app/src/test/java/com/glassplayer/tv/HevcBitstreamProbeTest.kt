package com.glassplayer.tv

import com.glassplayer.tv.HevcTestStreams.T_BT709
import com.glassplayer.tv.HevcTestStreams.T_HLG
import com.glassplayer.tv.HevcTestStreams.T_PQ
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcBitstreamProbeTest {

    private fun code(sps: ByteArray) = HevcBitstreamProbe.spsTransferCode(sps)

    // ---- SPS -> transfer_characteristics -------------------------------------------------------

    @Test
    fun spsTransferCodesAreReadFromTheVui() {
        assertEquals(16, code(HevcTestStreams.sps(T_PQ)))
        assertEquals(18, code(HevcTestStreams.sps(T_HLG)))
        assertEquals(1, code(HevcTestStreams.sps(T_BT709)))
    }

    @Test
    fun transferMappingTable() {
        for (c in listOf(1, 6, 14, 15)) assertEquals("code $c", Transfer.SDR_EXPLICIT, transferOfSpsCode(c))
        assertEquals(Transfer.PQ, transferOfSpsCode(16))
        assertEquals(Transfer.HLG, transferOfSpsCode(18))
        // 2 = unspecified; every other code is not an explicit SDR/PQ/HLG claim
        for (c in listOf(0, 2, 4, 5, 8, 17, 19, 255)) assertEquals("code $c", Transfer.UNSPECIFIED, transferOfSpsCode(c))
        assertEquals(Transfer.ABSENT, transferOfSpsCode(null))
    }

    @Test
    fun spsWithoutVuiOrColourDescriptionIsAbsent() {
        assertNull(code(HevcTestStreams.sps(T_PQ, vui = false)))
        assertNull(code(HevcTestStreams.sps(null)))
    }

    @Test
    fun spsWithRefPicSetsLongTermAspectAndSubLayersStillParses() {
        assertEquals(16, code(HevcTestStreams.sps(T_PQ, interRps = true)))
        assertEquals(18, code(HevcTestStreams.sps(T_HLG, longTerm = true)))
        assertEquals(16, code(HevcTestStreams.sps(T_PQ, aspect255 = true)))
        assertEquals(1, code(HevcTestStreams.sps(T_BT709, maxSubLayersMinus1 = 2)))
        assertEquals(16, code(HevcTestStreams.sps(T_PQ, interRps = true, longTerm = true, aspect255 = true, maxSubLayersMinus1 = 1)))
    }

    @Test
    fun spsEmulationPreventionIsRemovedBeforeParsing() {
        val escaped = HevcTestStreams.sps(T_PQ)
        // The 96-bit profile_tier_level is mostly zeros, so an encoder must have inserted 00 00 03 here.
        var found = false
        for (i in 0 until escaped.size - 2) {
            if (escaped[i] == 0.toByte() && escaped[i + 1] == 0.toByte() && escaped[i + 2] == 3.toByte()) found = true
        }
        assertTrue("fixture must contain emulation prevention", found)
        assertEquals(16, code(escaped))
        val plain = HevcBitstreamProbe.unescape(escaped)
        assertTrue(plain.size < escaped.size)
    }

    @Test
    fun unescapeOnlyDropsThreeAfterTwoZeros() {
        val raw = byteArrayOf(1, 0, 0, 3, 0, 0, 3, 3, 0, 3, 5)
        assertArrayEquals(byteArrayOf(1, 0, 0, 0, 0, 3, 0, 3, 5), HevcBitstreamProbe.unescape(raw))
    }

    @Test
    fun truncatedSpsNeverThrowsAndIsAbsentBeforeTheColourDescription() {
        val sps = HevcTestStreams.sps(T_PQ, interRps = true, longTerm = true)
        for (len in 0..sps.size) {
            val cut = sps.copyOf(len)
            val c = code(cut) // must not throw
            if (len < sps.size - 3) assertNull("len $len", c)
        }
    }

    @Test
    fun garbageNeverThrows() {
        val rnd = java.util.Random(7)
        repeat(300) {
            val b = ByteArray(rnd.nextInt(200))
            rnd.nextBytes(b)
            if (b.size >= 2) { b[0] = 0x42; b[1] = 0x01 }
            code(b)
            HevcBitstreamProbe.isHdr10PlusSei(b)
            HevcBitstreamProbe.splitAnnexB(b)
            HevcBitstreamProbe.splitLengthPrefixed(b, 4)
            HevcBitstreamProbe.splitSample(b, 4)
            HevcBitstreamProbe.splitSample(b, HevcBitstreamProbe.ANNEX_B)
            HevcBitstreamProbe.nalsFromConfig(listOf(b))
        }
        assertNull(code(ByteArray(0)))
        assertNull(code(byteArrayOf(0x42)))
        assertNull(code(HevcTestStreams.slice())) // not an SPS
    }

    // ---- HDR10+ SEI -----------------------------------------------------------------------------

    @Test
    fun hdr10PlusSeiIsDetected() {
        assertTrue(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.hdr10PlusSei()))
        // preceded by another message in the same SEI NAL (payloadType 1, size 2)
        assertTrue(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.sei(4, HevcTestStreams.hdr10PlusPayload(), before = byteArrayOf(1, 2, 9, 9))))
    }

    @Test
    fun nonHdr10PlusSeiIsRejected() {
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.otherSei()))
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.sei(4, HevcTestStreams.hdr10PlusPayload(country = 0xB4))))
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.sei(4, HevcTestStreams.hdr10PlusPayload(provider = 0x003B))))
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.sei(4, HevcTestStreams.hdr10PlusPayload(oriented = 0x0002))))
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.sei(4, HevcTestStreams.hdr10PlusPayload(appId = 3))))
        // same bytes under another payloadType, and a Dolby Vision RPU-style NAL (type 62) are not HDR10+
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.sei(5, HevcTestStreams.hdr10PlusPayload())))
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(HevcTestStreams.sps(T_PQ)))
    }

    @Test
    fun truncatedSeiNeverThrows() {
        val sei = HevcTestStreams.hdr10PlusSei()
        for (len in 0..sei.size) HevcBitstreamProbe.isHdr10PlusSei(sei.copyOf(len))
        assertFalse(HevcBitstreamProbe.isHdr10PlusSei(sei.copyOf(5)))
    }

    // ---- NAL splitting --------------------------------------------------------------------------

    @Test
    fun annexBSplitsThreeAndFourByteStartCodesAndTrimsZeros() {
        val a = HevcTestStreams.sps(T_PQ)
        val b = HevcTestStreams.hdr10PlusSei()
        val three = HevcTestStreams.annexB(a, b, fourByte = false)
        val four = HevcTestStreams.annexB(a, b, fourByte = true)
        for (stream in listOf(three, four, four + byteArrayOf(0, 0, 0))) {
            val nals = HevcBitstreamProbe.splitAnnexB(stream)
            assertEquals(2, nals.size)
            assertArrayEquals(a, nals[0])
            assertArrayEquals(b, nals[1])
            assertEquals(HevcBitstreamProbe.NAL_SPS, HevcBitstreamProbe.nalType(nals[0]))
            assertEquals(HevcBitstreamProbe.NAL_PREFIX_SEI, HevcBitstreamProbe.nalType(nals[1]))
        }
        assertTrue(HevcBitstreamProbe.looksLikeAnnexB(four))
        assertTrue(HevcBitstreamProbe.looksLikeAnnexB(three))
        assertFalse(HevcBitstreamProbe.looksLikeAnnexB(HevcTestStreams.lengthPrefixed(4, a)))
    }

    @Test
    fun lengthPrefixedSplitsForEveryLengthSizeAndKeepsATruncatedTail() {
        val a = HevcTestStreams.sps(T_HLG)
        val b = HevcTestStreams.hdr10PlusSei()
        for (size in 1..4) {
            if (size == 1 && (a.size > 255 || b.size > 255)) continue
            val nals = HevcBitstreamProbe.splitLengthPrefixed(HevcTestStreams.lengthPrefixed(size, a, b), size)
            assertEquals("size $size", 2, nals.size)
            assertArrayEquals(a, nals[0])
            assertArrayEquals(b, nals[1])
        }
        val full = HevcTestStreams.lengthPrefixed(4, a, b)
        val cut = HevcBitstreamProbe.splitLengthPrefixed(full.copyOf(full.size - 3), 4)
        assertEquals(2, cut.size) // the SEI is kept truncated, not dropped or thrown on
        assertTrue(HevcBitstreamProbe.splitLengthPrefixed(full, 0).isEmpty())
        assertTrue(HevcBitstreamProbe.splitLengthPrefixed(full, 5).isEmpty())
        assertTrue(HevcBitstreamProbe.splitLengthPrefixed(byteArrayOf(0, 0, 0, 0, 1, 2), 4).isEmpty())
    }

    @Test
    fun sampleFramingPrefersAProvenLengthChainOverAStartCodeLookalike() {
        // A 4-byte length 0x00000140 (320) reads like "00 00 01 40 ..." but the chain covers the buffer exactly:
        // it IS length-prefixed and must not be split as Annex-B.
        val nal = byteArrayOf(0x40, 0x01) + ByteArray(318) { (it % 100 + 5).toByte() }
        val sample = HevcTestStreams.lengthPrefixed(4, nal)
        assertEquals(0x00.toByte(), sample[0]); assertEquals(0x01.toByte(), sample[2])
        assertTrue(HevcBitstreamProbe.looksLikeAnnexB(sample))
        assertTrue(HevcBitstreamProbe.lengthChainValid(sample, 4))
        val nals = HevcBitstreamProbe.splitSample(sample, 4)
        assertEquals(1, nals.size)
        assertArrayEquals(nal, nals[0])
        // a real Annex-B buffer is not a valid 4-byte chain and is split by start codes
        val annexB = HevcTestStreams.annexB(HevcTestStreams.sps(T_PQ), HevcTestStreams.idr())
        assertFalse(HevcBitstreamProbe.lengthChainValid(annexB, 4))
        assertEquals(2, HevcBitstreamProbe.splitSample(annexB, 4).size)
        assertEquals(2, HevcBitstreamProbe.splitSample(annexB, HevcBitstreamProbe.ANNEX_B).size)
    }

    // ---- hvcC / initializationData --------------------------------------------------------------

    @Test
    fun hvcCGivesLengthSizeAndSps() {
        val sps = HevcTestStreams.sps(T_PQ)
        for (size in 1..4) {
            val hvcc = HevcTestStreams.hvcC(size, sps)
            assertEquals(size, HevcBitstreamProbe.lengthSizeFromHvcC(listOf(hvcc)))
            val nals = HevcBitstreamProbe.nalsFromConfig(listOf(hvcc))
            assertEquals(1, nals.size)
            assertEquals(16, code(nals[0]))
        }
        assertEquals(4, HevcBitstreamProbe.lengthSizeFromHvcC(emptyList()))
        assertEquals(4, HevcBitstreamProbe.lengthSizeFromHvcC(listOf(HevcTestStreams.annexB(sps))))
        assertEquals(2, HevcBitstreamProbe.lengthSizeFromHvcC(emptyList(), default = 2))
        // Media3 also exposes Annex-B initialization data
        assertEquals(1, HevcBitstreamProbe.nalsFromConfig(listOf(HevcTestStreams.annexB(sps))).size)
        // truncated hvcC must not throw
        val hvcc = HevcTestStreams.hvcC(4, sps)
        for (len in 0..hvcc.size) HevcBitstreamProbe.nalsFromConfig(listOf(hvcc.copyOf(len)))
    }

    // ---- HevcStreamScanner ----------------------------------------------------------------------

    private val auUs = 41_708L
    private val annexB = HevcBitstreamProbe.ANNEX_B

    private fun au(vararg nals: ByteArray) = HevcTestStreams.annexB(*nals)

    /** An IRAP-started access unit with a PQ SPS in front (no VUI sei). */
    private fun pqIdrAu() = au(HevcTestStreams.sps(T_PQ), HevcTestStreams.idr())

    private fun result(transfer: Transfer, sei: Hdr10PlusSei, outcome: ScanOutcome, n: Int) = HevcScanResult(transfer, sei, outcome, n)

    @Test
    fun scannerCompletesPqWithoutHdr10PlusAfter48ConsecutiveAusFromAnIrap() {
        val s = HevcStreamScanner()
        assertNull(s.feed(pqIdrAu(), annexB, 0))
        for (i in 1 until 47) assertNull("AU $i", s.feed(au(HevcTestStreams.otherSei(), HevcTestStreams.slice()), annexB, i * auUs))
        val r = s.feed(au(HevcTestStreams.slice()), annexB, 47 * auUs)
        assertEquals(result(Transfer.PQ, Hdr10PlusSei.SCANNED_NONE, ScanOutcome.COMPLETE, 48), r)
        assertEquals(ContentHdrEvidence.PQ_HDR10PLUS_ABSENT, evidenceOf(EvidenceSignals(bitstreamTransfer = r!!.transfer, hdr10Plus = r.hdr10Plus, scan = r.outcome, scanAuCount = r.auCount)))
        assertEquals(r, s.result())
    }

    @Test
    fun scannerDoesNotCountAusBeforeTheFirstIrapOrUseTimestampSpans() {
        val s = HevcStreamScanner()
        s.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(T_PQ))))
        // 100 non-IRAP AUs over a long time: nothing counted, no timestamp-based completion
        for (i in 0 until 100) assertNull(s.feed(au(HevcTestStreams.slice()), annexB, 1_000_000L + i * 1_000_000L / 2))
        assertNull(s.feed(au(HevcTestStreams.idr()), annexB, 10_000_000L))
        for (i in 1 until 47) assertNull(s.feed(au(HevcTestStreams.slice()), annexB, 10_000_000L + i * auUs))
        assertEquals(48, s.feed(au(HevcTestStreams.slice()), annexB, 10_000_000L + 47 * auUs)?.auCount)
    }

    @Test
    fun scannerSeesHdr10PlusSeiImmediately() {
        val s = HevcStreamScanner()
        val r = s.feed(au(HevcTestStreams.sps(T_PQ), HevcTestStreams.hdr10PlusSei(), HevcTestStreams.slice()), annexB, 0)
        assertEquals(Hdr10PlusSei.SEEN, r?.hdr10Plus)
        assertEquals(ScanOutcome.COMPLETE, r?.outcome)
        assertEquals(Transfer.PQ, r?.transfer)
    }

    @Test
    fun scannerHandlesLengthPrefixedSamples() {
        val s = HevcStreamScanner()
        val sample = HevcTestStreams.lengthPrefixed(4, HevcTestStreams.sps(T_PQ), HevcTestStreams.hdr10PlusSei(), HevcTestStreams.idr())
        assertEquals(Hdr10PlusSei.SEEN, s.feed(sample, 4, 0)?.hdr10Plus)
        val s2 = HevcStreamScanner()
        val sample2 = HevcTestStreams.lengthPrefixed(2, HevcTestStreams.sps(T_PQ), HevcTestStreams.idr())
        for (i in 0 until 47) assertNull(s2.feed(sample2, 2, i * auUs))
        assertEquals(result(Transfer.PQ, Hdr10PlusSei.SCANNED_NONE, ScanOutcome.COMPLETE, 48), s2.feed(sample2, 2, 47 * auUs))
    }

    @Test
    fun scannerSettlesExplicitSdrAndHlgWithoutWaiting() {
        val sdr = HevcStreamScanner().feed(au(HevcTestStreams.sps(T_BT709), HevcTestStreams.slice()), annexB, 0)
        assertEquals(Transfer.SDR_EXPLICIT, sdr?.transfer)
        assertEquals(ScanOutcome.COMPLETE, sdr?.outcome)
        val hlg = HevcStreamScanner().feed(au(HevcTestStreams.sps(T_HLG)), annexB, 0)
        assertEquals(Transfer.HLG, hlg?.transfer)
    }

    @Test
    fun scannerReadsTheSpsFromHvcCConfigFirst() {
        val s = HevcStreamScanner()
        s.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(T_HLG))))
        assertEquals(Transfer.HLG, s.result()?.transfer)
        val pq = HevcStreamScanner()
        pq.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(T_PQ))))
        assertNull("PQ from config still needs the SEI scan", pq.result())
        // SPS known from config, then no SEI in 48 AUs from an IRAP -> PQ, scanned none
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = pq.feed(au(HevcTestStreams.idr()), annexB, i * auUs)
        assertEquals(result(Transfer.PQ, Hdr10PlusSei.SCANNED_NONE, ScanOutcome.COMPLETE, 48), r)
    }

    @Test
    fun scannerUnspecifiedOrMissingSpsCompletesWithoutAColourClaim() {
        val noSps = HevcStreamScanner()
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = noSps.feed(au(HevcTestStreams.idr()), annexB, i * auUs)
        assertEquals(result(Transfer.ABSENT, Hdr10PlusSei.SCANNED_NONE, ScanOutcome.COMPLETE, 48), r)
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(EvidenceSignals(bitstreamTransfer = r!!.transfer, hdr10Plus = r.hdr10Plus, scan = r.outcome, scanAuCount = r.auCount)))

        val unspec = HevcStreamScanner()
        unspec.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(2))))
        for (i in 0 until 48) r = unspec.feed(au(HevcTestStreams.idr()), annexB, i * auUs)
        assertEquals(Transfer.UNSPECIFIED, r?.transfer)
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(EvidenceSignals(bitstreamTransfer = r!!.transfer, hdr10Plus = r.hdr10Plus, scan = r.outcome, scanAuCount = r.auCount)))
    }

    @Test
    fun scannerNeverThrowsOnGarbageAndSnapshotCarriesNoVerdict() {
        val rnd = java.util.Random(11)
        val garbage = HevcStreamScanner()
        for (i in 0 until 60) {
            val b = ByteArray(rnd.nextInt(300))
            rnd.nextBytes(b)
            garbage.feed(b, if (i % 2 == 0) annexB else 4, -1)
        }
        garbage.feedConfig(listOf(byteArrayOf(1, 2, 3)))
        val snap = garbage.snapshot(ScanOutcome.TIMEOUT)
        assertEquals(ScanOutcome.TIMEOUT, snap.outcome)
        assertNotNull(snap)
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(EvidenceSignals(bitstreamTransfer = snap.transfer, hdr10Plus = snap.hdr10Plus, scan = snap.outcome, scanAuCount = snap.auCount)))
    }

    @Test
    fun scannerIgnoresUnsetTimestampsButStillCountsAccessUnits() {
        val s = HevcStreamScanner()
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = s.feed(au(HevcTestStreams.idr()), annexB, -1)
        assertNotNull(r)
    }

    @Test
    fun resetRestartsTheRunButKeepsStickyStateAndTimestampJumpsAreDiscontinuities() {
        val s = HevcStreamScanner()
        s.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(T_PQ))))
        for (i in 0 until 47) assertNull(s.feed(au(HevcTestStreams.idr()), annexB, i * auUs))
        s.reset() // seek: the 47 AUs no longer count
        assertNull(s.feed(au(HevcTestStreams.idr()), annexB, 0))
        // +30 min timestamp jump = a seek the player did not announce: run restarts
        assertNull(s.feed(au(HevcTestStreams.slice()), annexB, 30L * 60_000_000L))
        for (i in 1 until 46) assertNull(s.feed(au(HevcTestStreams.slice()), annexB, 30L * 60_000_000L + i * auUs))
        assertNull("after the jump the run restarted and non-IRAP AUs are not counted", s.result())
        // a flagged discontinuity also restarts it, and a non-IRAP AU after it is not counted
        s.feed(au(HevcTestStreams.slice()), annexB, 30L * 60_000_000L + 100 * auUs, discontinuity = true)
        assertNull(s.result())
        // sticky SEEN survives reset
        val seen = HevcStreamScanner()
        assertNotNull(seen.feed(au(HevcTestStreams.hdr10PlusSei(), HevcTestStreams.idr()), annexB, 0))
        seen.reset()
        assertEquals(Hdr10PlusSei.SEEN, seen.feed(au(HevcTestStreams.idr()), annexB, 0)?.hdr10Plus)
    }
}
