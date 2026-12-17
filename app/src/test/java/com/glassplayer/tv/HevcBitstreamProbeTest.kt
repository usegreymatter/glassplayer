package com.glassplayer.tv

import com.glassplayer.tv.HevcTestStreams.T_BT709
import com.glassplayer.tv.HevcTestStreams.T_HLG
import com.glassplayer.tv.HevcTestStreams.T_PQ
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcBitstreamProbeTest {

    private fun code(sps: ByteArray) = HevcBitstreamProbe.spsTransferCode(sps)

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
        assertTrue(HevcBitstreamProbe.unescape(escaped).size < escaped.size)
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
            val c = code(sps.copyOf(len)) // must not throw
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
            HevcBitstreamProbe.nalsFromConfig(listOf(b))
            HevcBitstreamProbe.spsTransferFromConfig(listOf(b))
        }
        assertNull(code(ByteArray(0)))
        assertNull(code(byteArrayOf(0x42)))
        assertNull(code(byteArrayOf(0x02, 0x01, 1, 2, 3))) // a slice NAL, not an SPS
    }

    @Test
    fun spsTransferComesFromHvcCOrAnnexBConfig() {
        val sps = HevcTestStreams.sps(T_PQ)
        for (size in 1..4) {
            val nals = HevcBitstreamProbe.nalsFromConfig(listOf(HevcTestStreams.hvcC(size, sps)))
            assertEquals(1, nals.size)
            assertEquals(HevcBitstreamProbe.NAL_SPS, HevcBitstreamProbe.nalType(nals[0]))
            assertEquals(16, HevcBitstreamProbe.spsTransferFromConfig(listOf(HevcTestStreams.hvcC(size, sps))))
        }
        // Media3 may also expose Annex-B initialization data (3- and 4-byte start codes, trailing zeros trimmed)
        assertEquals(18, HevcBitstreamProbe.spsTransferFromConfig(listOf(HevcTestStreams.annexB(HevcTestStreams.sps(T_HLG)) + byteArrayOf(0, 0))))
        // no SPS / unparseable config = null (ABSENT), never a guess
        assertNull(HevcBitstreamProbe.spsTransferFromConfig(emptyList()))
        assertNull(HevcBitstreamProbe.spsTransferFromConfig(listOf(HevcTestStreams.hvcC(4, null))))
        // truncated hvcC must not throw
        val hvcc = HevcTestStreams.hvcC(4, sps)
        for (len in 0..hvcc.size) HevcBitstreamProbe.spsTransferFromConfig(listOf(hvcc.copyOf(len)))
    }
}
