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
        for (c in listOf(1, 6, 14, 15)) assertEquals("code $c", HevcTransfer.SDR, HevcBitstreamProbe.transferFromCode(c))
        assertEquals(HevcTransfer.PQ, HevcBitstreamProbe.transferFromCode(16))
        assertEquals(HevcTransfer.HLG, HevcBitstreamProbe.transferFromCode(18))
        for (c in listOf(0, 2, 4, 5, 8, 17, 19, 255)) assertEquals("code $c", HevcTransfer.UNKNOWN, HevcBitstreamProbe.transferFromCode(c))
        assertEquals(HevcTransfer.UNKNOWN, HevcBitstreamProbe.transferFromCode(null))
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

    private fun au(vararg nals: ByteArray) = HevcTestStreams.annexB(*nals)

    @Test
    fun scannerDecidesPqWithoutHdr10PlusAfter48AccessUnits() {
        val s = HevcStreamScanner()
        assertNull(s.feed(au(HevcTestStreams.sps(T_PQ), HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, 0))
        for (i in 1 until 47) assertNull("AU $i", s.feed(au(HevcTestStreams.otherSei(), HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, i * auUs))
        val r = s.feed(au(HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, 47 * auUs)
        assertEquals(HevcScanResult(HevcTransfer.PQ, false), r)
        assertEquals(ContentHdrEvidence.PQ_HDR10PLUS_ABSENT, evidenceFromScan(r))
        assertEquals(r, s.result())
    }

    @Test
    fun scannerDecidesAfterTwoSecondsOfStreamTime() {
        val s = HevcStreamScanner()
        assertNull(s.feed(au(HevcTestStreams.sps(T_PQ), HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, 1_000_000))
        assertNull(s.feed(au(HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, 2_999_999))
        val r = s.feed(au(HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, 3_000_000)
        assertEquals(HevcScanResult(HevcTransfer.PQ, false), r)
    }

    @Test
    fun scannerSeesHdr10PlusSeiImmediately() {
        val s = HevcStreamScanner()
        val r = s.feed(au(HevcTestStreams.sps(T_PQ), HevcTestStreams.hdr10PlusSei(), HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, 0)
        assertEquals(HevcScanResult(HevcTransfer.PQ, true), r)
        assertEquals(ContentHdrEvidence.PQ_HDR10PLUS_PRESENT, evidenceFromScan(r))
    }

    @Test
    fun scannerHandlesLengthPrefixedSamples() {
        val s = HevcStreamScanner()
        val sample = HevcTestStreams.lengthPrefixed(4, HevcTestStreams.sps(T_PQ), HevcTestStreams.hdr10PlusSei(), HevcTestStreams.slice())
        assertEquals(HevcScanResult(HevcTransfer.PQ, true), s.feed(sample, 4, 0))
        val s2 = HevcStreamScanner()
        val sample2 = HevcTestStreams.lengthPrefixed(2, HevcTestStreams.sps(T_PQ), HevcTestStreams.slice())
        for (i in 0 until 47) assertNull(s2.feed(sample2, 2, i * auUs))
        assertEquals(HevcScanResult(HevcTransfer.PQ, false), s2.feed(sample2, 2, 47 * auUs))
    }

    @Test
    fun scannerSettlesSdrAndHlgWithoutWaiting() {
        val sdr = HevcStreamScanner().feed(au(HevcTestStreams.sps(T_BT709), HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, 0)
        assertEquals(HevcScanResult(HevcTransfer.SDR, false), sdr)
        assertEquals(ContentHdrEvidence.SDR_CONFIRMED, evidenceFromScan(sdr))
        val hlg = HevcStreamScanner().feed(au(HevcTestStreams.sps(T_HLG)), HevcBitstreamProbe.ANNEX_B, 0)
        assertEquals(ContentHdrEvidence.HLG, evidenceFromScan(hlg))
    }

    @Test
    fun scannerReadsTheSpsFromHvcCConfig() {
        val s = HevcStreamScanner()
        s.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(T_HLG))))
        assertEquals(HevcScanResult(HevcTransfer.HLG, false), s.result())
        val pq = HevcStreamScanner()
        pq.feedConfig(listOf(HevcTestStreams.hvcC(4, HevcTestStreams.sps(T_PQ))))
        assertNull("PQ from config still needs the SEI scan", pq.result())
        // SPS known from config, then no SEI in 48 AUs -> PQ, HDR10+ absent
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = pq.feed(au(HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, i * auUs)
        assertEquals(HevcScanResult(HevcTransfer.PQ, false), r)
    }

    @Test
    fun scannerWithoutAnySpsOrWithGarbageEndsUnknownAndNeverThrows() {
        val noSps = HevcStreamScanner()
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = noSps.feed(au(HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, i * auUs)
        assertEquals(HevcScanResult(HevcTransfer.UNKNOWN, false), r)
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceFromScan(r))

        val rnd = java.util.Random(11)
        val garbage = HevcStreamScanner()
        for (i in 0 until 60) {
            val b = ByteArray(rnd.nextInt(300))
            rnd.nextBytes(b)
            garbage.feed(b, if (i % 2 == 0) HevcBitstreamProbe.ANNEX_B else 4, -1)
        }
        assertNotNull(garbage.result())
        garbage.feedConfig(listOf(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun scannerIgnoresUnsetTimestampsButStillCountsAccessUnits() {
        val s = HevcStreamScanner()
        var r: HevcScanResult? = null
        for (i in 0 until 48) r = s.feed(au(HevcTestStreams.slice()), HevcBitstreamProbe.ANNEX_B, Long.MIN_VALUE + 1)
        assertNotNull(r)
    }
}
