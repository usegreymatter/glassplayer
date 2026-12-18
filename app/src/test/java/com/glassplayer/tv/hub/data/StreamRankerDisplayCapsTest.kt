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

    @Test fun hdrUnreportedDisplay_downRanksHdrButKeepsResolution() {
        val hdrCaps = DisplayCaps.from(emptySet(), 3840, 2160)
        val plain = s("e", "2160p", null, "Movie 2160p WEB-DL HEVC ENG")
        val hdr = s("f", "2160p", "HDR10", "Movie 2160p WEB-DL HDR10 HEVC ENG")
        val withCaps = StreamRanker.scoreStream(hdr, caps = hdrCaps).score
        assertEquals(StreamRanker.scoreStream(plain, caps = hdrCaps).score, withCaps)
    }
}
