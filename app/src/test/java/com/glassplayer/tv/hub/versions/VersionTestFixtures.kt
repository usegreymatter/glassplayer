package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.DisplayCaps
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker

internal object VersionTestFixtures {
    const val GB = 1024L * 1024L * 1024L
    private const val READY_MARK = "[RD+] "
    private const val UNCACHED_MARK = "\u23F3 "

    val caps1080 = VersionDisplayCaps(1080, supportsDolbyVision = false, supportsHdr10 = true, supportsHdr10Plus = false, deviceLabel = "Generic")
    val capsSdr1080 = VersionDisplayCaps(1080, supportsDolbyVision = false, supportsHdr10 = false, supportsHdr10Plus = false)
    val caps4kDv = VersionDisplayCaps(2160, supportsDolbyVision = true, supportsHdr10 = true, supportsHdr10Plus = false, deviceLabel = "LG")
    val caps4kHdr10Plus = VersionDisplayCaps(2160, supportsDolbyVision = false, supportsHdr10 = true, supportsHdr10Plus = true, deviceLabel = "Samsung")
    private val rankerCaps1080 = DisplayCaps(1920, 1080, supportsHdr10 = true, supportsDv = false, supportsHlg = false)

    fun stream(
        id: String,
        title: String,
        res: String,
        hdr: String?,
        audio: String?,
        gb: Double,
        seeders: Int = 10,
        languages: List<String> = emptyList()
    ) = ScraperStream(
        infoHash = "h$id",
        title = title,
        filename = "$title.mkv",
        sizeBytes = (gb * GB).toLong(),
        resolution = res,
        hdrTag = hdr,
        audioTag = audio,
        languages = languages,
        seeders = seeders
    )

    private fun marker(i: Int) = when {
        i % 7 == 0 -> READY_MARK
        i % 11 == 0 -> UNCACHED_MARK
        else -> ""
    }

    /** 500 streams: Dune-like headliners (top 7 are 4K remux 68-86 GB) over big 60-90 GB clusters and a long tail. */
    fun streams500(): List<ScraperStream> {
        val out = ArrayList<ScraperStream>(500)
        var n = 0
        fun add(title: String, res: String, hdr: String?, audio: String?, gb: Double, seeders: Int, i: Int) {
            n++
            out += stream("$n", marker(i) + title + "-GRP$n", res, hdr, audio, gb, seeders)
        }
        for (i in 0 until 7) {
            val dv = i % 2 == 0
            add(
                "Dune.2021.2160p.UHD.BluRay.REMUX.${if (dv) "DV.HDR10" else "HDR10"}.HEVC.TrueHD.Atmos.7.1",
                "2160p", if (dv) "HDR+DV" else "HDR10", "TrueHD Atmos", 68.0 + i * 3.0, 900 - i, i + 1
            )
        }
        for (i in 0 until 60) {
            val dvOnly = i % 5 == 0
            add(
                "Dune.2021.2160p.UHD.BluRay.REMUX.${if (dvOnly) "DV" else "HDR10"}.HEVC.TrueHD.7.1",
                "2160p", if (dvOnly) "DV" else "HDR10", "TrueHD 7.1", 60.0 + (i * 0.5) % 30.0, 300 - i, i + 3
            )
        }
        val hdrCycle = listOf("HDR10+", "HDR+DV", "HDR10", null)
        for (i in 0 until 80) {
            add("Dune.2021.2160p.WEB-DL.DDP5.1.Atmos.HEVC", "2160p", hdrCycle[i % 4], "DDP5.1 Atmos", 12.0 + (i % 14), 100 - i, i + 5)
        }
        for (i in 0 until 40) {
            add("Dune.2021.1080p.BluRay.REMUX.AVC.DTS-HD.MA.5.1", "1080p", null, "DTS-HD MA 5.1", 20.0 + (i % 16), 80 - i, i + 2)
        }
        for (i in 0 until 150) {
            // clusters of 6 sizes within ~3.6% of each other => near-duplicates
            add("Dune.2021.1080p.WEB-DL.DDP5.1.H264", "1080p", null, "DDP5.1", 4.0 + (i % 6) * 0.03 + (i / 50) * 2.0, 60 - i % 40, i + 4)
        }
        for (i in 0 until 40) {
            add("Dune.2021.720p.BluRay.x264.AAC2.0", "720p", null, "AAC 2.0", 1.0 + (i % 5) * 0.4, 20, i + 6)
        }
        for (i in 0 until 113) {
            add("Dune.2021.1080p.BluRay.x265.DD5.1", "1080p", null, "DD5.1", 5.0 + (i % 9) * 0.5, 40 - i % 30, i + 8)
        }
        // Explicitly uncached copies in their own size band (50-51 GB 1080p remux, nothing READY near them), so the
        // near-duplicate fold cannot absorb them into a READY representative and "Not ready yet" really exists.
        for (i in 0 until 10) {
            n++
            out += stream("$n", UNCACHED_MARK + "Dune.2021.1080p.BluRay.REMUX.AVC.DTS-HD.MA.5.1-GRP$n", "1080p", null, "DTS-HD MA 5.1", 50.0 + i * 0.1, 15)
        }
        check(out.size == 500) { "fixture must be exactly 500, was ${out.size}" }
        return out
    }

    fun ranked500(): List<RankedStream> = StreamRanker.rank(streams500(), caps = rankerCaps1080)

    fun items500(caps: VersionDisplayCaps = caps1080): List<VersionItem> =
        VersionMapper.fromRankedList(ranked500(), caps)

    /** Direct item builder for logic tests (scores are set by hand, not derived). */
    fun vi(
        id: String,
        gb: Double? = 10.0,
        res: ResolutionTier = ResolutionTier.FHD,
        source: SourceType = SourceType.WEB,
        hdr: HdrType = HdrType.SDR,
        audio: AudioClass = AudioClass.SURROUND,
        availability: Availability = Availability.READY,
        score: Int = 50,
        sources: Int = 0,
        arabic: Boolean = false
    ) = VersionItem(
        id = id,
        resolution = res,
        source = source,
        hdr = hdr,
        audio = audio,
        sizeBytes = gb?.let { (it * GB).toLong() },
        availability = availability,
        rawFilename = "$id.mkv",
        hasArabicAudio = arabic,
        sources = sources,
        combinedScore = score
    )

    /** One stream through the real mapper for score/label tests. */
    fun mapped(
        title: String,
        res: String,
        hdr: String?,
        audio: String?,
        gb: Double,
        caps: VersionDisplayCaps,
        languages: List<String> = emptyList(),
        preferArabic: Boolean = false
    ): VersionItem = VersionMapper.fromRanked(
        RankedStream(stream("t${title.hashCode()}", title, res, hdr, audio, gb, languages = languages), score = 0),
        caps,
        preferArabic = preferArabic
    )
}
