package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRankerDisplayCapsTest {
    private fun s(hash: String, res: String, hdr: String?, title: String) =
        ScraperStream(infoHash = hash, title = title, resolution = res, hdrTag = hdr, sizeBytes = 20_000_000_000L)

    private val dv4k = s("a", "2160p", "HDR+DV", "Movie 2160p WEB-DL dvhe.08.06 HEVC DDP5.1 ENG")
    private val sdr1080 = s("b", "1080p", null, "Movie 1080p WEB-DL x264 DDP5.1 ENG")
    private val hdr4k = s("c", "2160p", "HDR10", "Movie 2160p BluRay REMUX HDR10 HEVC TrueHD ENG")
    private val p5 = s("d", "1080p", "HDR+DV", "Movie 1080p dvhe.05.06 HEVC ENG")
    private val all = listOf(dv4k, sdr1080, hdr4k, p5)

    private val skyworth1080Sdr = DisplayCaps.from(emptySet(), 1920, 1080)
    private val fourKDvHdr10 = DisplayCaps.from(
        setOf(DisplayCapabilities.HDR_TYPE_DOLBY_VISION, DisplayCapabilities.HDR_TYPE_HDR10), 3840, 2160
    )

    @Test fun mapsDisplayValues() {
        assertEquals(DisplayCaps(1920, 1080, false, false, false), skyworth1080Sdr)
        assertTrue(fourKDvHdr10.supportsDv && fourKDvHdr10.supportsHdr10 && !fourKDvHdr10.supportsHlg)
        assertEquals(Int.MAX_VALUE, DisplayCaps.from(emptySet(), 0, 0).maxHeight)
    }

    @Test fun skyworth1080pSdr_neverPicksUhdDolbyVisionOver1080pAlternative() {
        val ranked = StreamRanker.rank(all, caps = skyworth1080Sdr)
        assertEquals("b", ranked.first().stream.infoHash)
        assertTrue(ranked.indexOfFirst { it.stream.infoHash == "a" } > ranked.indexOfFirst { it.stream.infoHash == "b" })
        assertTrue(ranked.indexOfFirst { it.stream.infoHash == "d" } > 0) // profile 5 is down-ranked
    }

    @Test fun legacyRankingPicksTheUhdStream_provingTheCapsAreWhatChangeIt() {
        assertTrue(StreamRanker.rank(all, caps = DisplayCaps.UNLIMITED).first().stream.resolution == "2160p")
    }

    @Test fun fourKDvHdr10Display_orderAndScoresIdenticalToLegacy() {
        val legacy = StreamRanker.rank(all, tvSupportsDolbyVision = true, caps = DisplayCaps.UNLIMITED)
        val capped = StreamRanker.rank(all, tvSupportsDolbyVision = true, caps = fourKDvHdr10)
        assertEquals(legacy.map { it.stream.infoHash }, capped.map { it.stream.infoHash })
        assertEquals(legacy.map { it.score }, capped.map { it.score })
        assertEquals(legacy.map { it.reasons }, capped.map { it.reasons })
    }

    // Root cause (r6): the "HDR not reported" penalty only cancelled the HDR bonus, so HDR TIED an equal
    // SDR copy and size/seeders broke the tie in HDR's favour; plain DV with tvSupportsDolbyVision had none.
    private val sdr4k = DisplayCaps.from(emptySet(), 3840, 2160)
    private val hdr10Only4k = DisplayCaps.from(setOf(DisplayCapabilities.HDR_TYPE_HDR10), 3840, 2160)
    private val dvOnly4k = DisplayCaps.from(setOf(DisplayCapabilities.HDR_TYPE_DOLBY_VISION), 3840, 2160)
    private val plain4k = s("e", "2160p", null, "Movie 2160p WEB-DL HEVC ENG")

    private fun hdr4k(tag: String) = s("f", "2160p", tag, "Movie 2160p WEB-DL HEVC ENG")

    @Test fun nonHdrDisplay_everyHdrOrDvCopyRanksBelowEqualSdrCopy() {
        for (tag in listOf("HDR10", "HDR10+", "HDR+DV", "HDR10+DV", "DV+HDR", "DV")) {
            for (tvDv in listOf(false, true)) for (tvHdr10Plus in listOf(false, true)) {
                val sdr = StreamRanker.scoreStream(plain4k, tvDv, tvSupportsHdr10Plus = tvHdr10Plus, caps = sdr4k).score
                val hdr = StreamRanker.scoreStream(hdr4k(tag), tvDv, tvSupportsHdr10Plus = tvHdr10Plus, caps = sdr4k).score
                assertTrue("$tag tvDv=$tvDv tvHdr10Plus=$tvHdr10Plus: hdr=$hdr sdr=$sdr", hdr < sdr)
            }
        }
        // And in a real ranked list the SDR copy wins even though the HDR file is bigger/more seeded.
        val bigHdr = hdr4k("HDR10").copy(infoHash = "big", sizeBytes = 60_000_000_000L, seeders = 900)
        val ranked = StreamRanker.rank(listOf(bigHdr, plain4k), caps = sdr4k)
        assertEquals("e", ranked.first().stream.infoHash)
    }

    @Test fun hdr10OnlyDisplay_hdr10IsNotPenalizedAndStillBeatsSdr() {
        val hdr = StreamRanker.scoreStream(hdr4k("HDR10"), caps = hdr10Only4k).score
        assertEquals(StreamRanker.scoreStream(hdr4k("HDR10"), caps = DisplayCaps.UNLIMITED).score, hdr)
        assertTrue(hdr > StreamRanker.scoreStream(plain4k, caps = hdr10Only4k).score)
    }

    @Test fun dvDisplay_dvAndHybridKeepTheirBonus() {
        for (tag in listOf("DV", "HDR+DV", "HDR10+DV", "DV+HDR")) {
            assertEquals(tag,
                StreamRanker.scoreStream(hdr4k(tag), tvSupportsDolbyVision = true, caps = DisplayCaps.UNLIMITED).score,
                StreamRanker.scoreStream(hdr4k(tag), tvSupportsDolbyVision = true, caps = dvOnly4k).score)
        }
    }

    // Streams exercising every tag the ranker knows; none is unsupported by the HDR10-only profile except HLG.
    private val parityStreams = listOf(
        s("p1", "2160p", "HDR10+", "Movie 2160p WEB-DL HDR10+ HEVC DDP5.1 ENG"),
        s("p2", "2160p", "HDR10", "Movie 2160p BluRay HDR10 HEVC TrueHD ENG"),
        s("p3", "2160p", "DV", "Movie 2160p WEB-DL DV HEVC DDP5.1 ENG"),
        s("p4", "2160p", "HDR+DV", "Movie 2160p WEB-DL dvhe.08.06 HEVC DDP5.1 ENG"),
        s("p5", "2160p", "HDR10+DV", "Movie 2160p REMUX HDR10 DV HEVC ENG"),
        s("p6", "2160p", null, "Movie 2160p WEB-DL HLG HEVC DDP5.1 ENG"),
        s("p7", "1080p", null, "Movie 1080p WEB-DL x264 DDP5.1 ENG")
    )
    private val fourKAllHdr = DisplayCaps.from(
        setOf(
            DisplayCapabilities.HDR_TYPE_DOLBY_VISION, DisplayCapabilities.HDR_TYPE_HDR10,
            DisplayCapabilities.HDR_TYPE_HDR10_PLUS, DisplayCapabilities.HDR_TYPE_HLG
        ), 3840, 2160
    )

    private fun assertParity(caps: DisplayCaps, streams: List<ScraperStream>, tvDv: Boolean, tvHdr10Plus: Boolean) {
        val legacy = StreamRanker.rank(streams, tvDv, tvSupportsHdr10Plus = tvHdr10Plus, caps = DisplayCaps.UNLIMITED)
        val capped = StreamRanker.rank(streams, tvDv, tvSupportsHdr10Plus = tvHdr10Plus, caps = caps)
        assertEquals(legacy.map { it.stream.infoHash }, capped.map { it.stream.infoHash })
        assertEquals(legacy.map { it.score }, capped.map { it.score })
        assertEquals(legacy.map { it.reasons }, capped.map { it.reasons })
    }

    @Test fun fourKHdrDvHlgDisplay_identicalToLegacyForDvHdr10PlusAndHlgStreams() {
        for (tvDv in listOf(false, true)) for (tvHdr10Plus in listOf(false, true)) {
            assertParity(fourKAllHdr, parityStreams, tvDv, tvHdr10Plus)
            assertParity(fourKDvHdr10, parityStreams.filter { it.infoHash != "p6" }, tvDv, tvHdr10Plus)
        }
    }

    @Test fun hdr10Only4kDisplay_identicalToLegacyExceptUnreportedHlg() {
        val noHlg = parityStreams.filter { it.infoHash != "p6" }
        // Plain DV (p3) is already -100 without a DV TV; with tvSupportsDolbyVision=false nothing double-counts.
        for (tvHdr10Plus in listOf(false, true)) assertParity(hdr10Only4k, noHlg, tvDv = false, tvHdr10Plus = tvHdr10Plus)
        // HLG is the one thing an HDR10-only display genuinely lacks.
        val hlg = parityStreams.first { it.infoHash == "p6" }
        assertEquals(
            StreamRanker.scoreStream(hlg, caps = DisplayCaps.UNLIMITED).score + StreamDisplayFit.PENALTY_HLG_UNSUPPORTED,
            StreamRanker.scoreStream(hlg, caps = hdr10Only4k).score
        )
    }
}
