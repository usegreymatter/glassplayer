package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real Annex-B dumps from the emulator (8-bit SDR 1080p60 clip whose SPS VUI has primaries BT.709 but
 * transfer_characteristics = 2 "unspecified"; and a clip with explicit transfer = 1). Root cause of the old
 * "scan timeout -> SDR_CONFIRMED": absence/unspecified was mapped to SDR, and the scan needed 48 AUs inside a wall clock.
 */
class HevcRealBytesRegressionTest {

    private fun resource(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/hevc/$name")) { "missing test resource $name" }.use { it.readBytes() }

    /** AU boundary: a VCL NAL with first_slice_segment_in_pic_flag = 1, or any non-VCL NAL after a VCL; params + SEI go with the following AU. */
    private fun accessUnits(stream: ByteArray): List<List<ByteArray>> {
        val aus = ArrayList<MutableList<ByteArray>>()
        var cur = ArrayList<ByteArray>()
        var curHasVcl = false
        for (nal in HevcBitstreamProbe.splitAnnexB(stream)) {
            val type = HevcBitstreamProbe.nalType(nal)
            val vcl = type in 0..31
            val firstSlice = vcl && nal.size > 2 && (nal[2].toInt() and 0x80) != 0
            if (curHasVcl && (!vcl || firstSlice)) {
                aus.add(cur)
                cur = ArrayList()
                curHasVcl = false
            }
            cur.add(nal)
            if (vcl) curHasVcl = true
        }
        if (cur.isNotEmpty()) aus.add(cur)
        return aus
    }

    private fun spsOf(aus: List<List<ByteArray>>): ByteArray =
        aus.flatten().first { HevcBitstreamProbe.nalType(it) == HevcBitstreamProbe.NAL_SPS }

    private fun signals(r: HevcScanResult) = EvidenceSignals(
        bitstreamTransfer = r.transfer, hdr10Plus = r.hdr10Plus, scan = r.outcome, scanAuCount = r.auCount
    )

    @Test
    fun sdrClipWithUnspecifiedTransferScansToCompleteAtAu48AndStaysUnknown() {
        val aus = accessUnits(resource("sdrhevc-unspecified-60au.annexb.hevc"))
        assertEquals(60, aus.size)
        assertEquals(Transfer.UNSPECIFIED, transferOfSpsCode(HevcBitstreamProbe.spsTransferCode(spsOf(aus))))

        val scanner = HevcStreamScanner()
        var completedAt = -1
        var result: HevcScanResult? = null
        aus.forEachIndexed { i, nals ->
            if (completedAt < 0) {
                val r = scanner.feed(HevcTestStreams.annexB(*nals.toTypedArray()), HevcBitstreamProbe.ANNEX_B, 1_000_000_050_000L + i * 16_683L)
                if (r != null) { completedAt = i + 1; result = r }
            }
        }
        assertEquals("COMPLETE exactly at AU 48", 48, completedAt)
        val r = result!!
        assertEquals(ScanOutcome.COMPLETE, r.outcome)
        assertEquals(Hdr10PlusSei.SCANNED_NONE, r.hdr10Plus)
        assertEquals(48, r.auCount)
        assertEquals(Transfer.UNSPECIFIED, r.transfer)
        // unspecified is not SDR: the verdict is UNKNOWN, so the guard stays closed
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(signals(r)))
        // ... even with the decoder's default KEY_COLOR_TRANSFER=3 on top
        assertEquals(ContentHdrEvidence.UNKNOWN, evidenceOf(signals(r).copy(decoderTransfer = transferOfDecoderOutput(3))))
    }

    @Test
    fun clipWithExplicitTransferSettlesFromTheConfigSpsAlone() {
        val aus = accessUnits(resource("vui-bt709-5au.annexb.hevc"))
        assertEquals(5, aus.size)
        val sps = spsOf(aus)
        assertEquals(1, HevcBitstreamProbe.spsTransferCode(sps))
        assertEquals(Transfer.SDR_EXPLICIT, transferOfSpsCode(HevcBitstreamProbe.spsTransferCode(sps)))

        val scanner = HevcStreamScanner()
        scanner.feedConfig(listOf(HevcTestStreams.annexB(sps)))
        val settled = scanner.result()
        assertNotNull("explicit SDR settles with no AU fed", settled)
        assertEquals(ScanOutcome.COMPLETE, settled!!.outcome)
        assertEquals(Transfer.SDR_EXPLICIT, settled.transfer)
        assertEquals(ContentHdrEvidence.SDR_CONFIRMED, evidenceOf(signals(settled)))
    }

    @Test
    fun clipWithExplicitTransferAlsoSettlesOnTheFirstInBandAu() {
        val aus = accessUnits(resource("vui-bt709-5au.annexb.hevc"))
        val scanner = HevcStreamScanner()
        val r = scanner.feed(HevcTestStreams.annexB(*aus[0].toTypedArray()), HevcBitstreamProbe.ANNEX_B, 1_000_000_050_000L)
        assertEquals(Transfer.SDR_EXPLICIT, r?.transfer)
        assertEquals(ContentHdrEvidence.SDR_CONFIRMED, evidenceOf(signals(r!!)))
    }

    @Test
    fun theDumpsAreAnnexBWithAnIrapFirstAndNoHdr10PlusSei() {
        for (name in listOf("sdrhevc-unspecified-60au.annexb.hevc", "vui-bt709-5au.annexb.hevc")) {
            val aus = accessUnits(resource(name))
            assertTrue(name, aus.first().any { HevcBitstreamProbe.nalType(it) in 16..21 })
            assertTrue(name, aus.flatten().none { HevcBitstreamProbe.isHdr10PlusSei(it) })
        }
        assertNull(HevcStreamScanner().result())
    }
}
