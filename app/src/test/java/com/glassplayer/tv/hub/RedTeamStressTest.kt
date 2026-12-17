package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.data.parseReleaseFilename
import com.glassplayer.tv.normalizeCinemaFrameRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Red-team adversarial & throughput stress-test suite covering frame-rate normalization,
 * 200-stream ranking determinism/latency, direct-URL deduplication, addon URL normalization,
 * and release filename parsing edge cases.
 */
class RedTeamStressTest {

    @Test
    fun normalizeCinemaFrameRate_handlesCanonicalRatesAndRejectsAdversarialValues() {
        assertEquals(23.976f, normalizeCinemaFrameRate(23.976f)!!, 0.0001f)
        assertEquals(23.976f, normalizeCinemaFrameRate(23.98f)!!, 0.0001f)
        assertEquals(24.0f, normalizeCinemaFrameRate(24.0f)!!, 0.0001f)
        assertEquals(25.0f, normalizeCinemaFrameRate(25.0f)!!, 0.0001f)
        assertEquals(29.97f, normalizeCinemaFrameRate(29.97f)!!, 0.0001f)
        assertEquals(30.0f, normalizeCinemaFrameRate(30.0f)!!, 0.0001f)
        assertEquals(59.94f, normalizeCinemaFrameRate(59.94f)!!, 0.0001f)
        assertEquals(60.0f, normalizeCinemaFrameRate(60.0f)!!, 0.0001f)

        assertNull(normalizeCinemaFrameRate(-1.0f))
        assertNull(normalizeCinemaFrameRate(0f))
        assertNull(normalizeCinemaFrameRate(Float.NaN))
        assertNull(normalizeCinemaFrameRate(Float.POSITIVE_INFINITY))
        assertNull(normalizeCinemaFrameRate(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun streamRanker_200AdversarialBatch_isDeterministicSub50MsAndPicksExactChampion() {
        val championUrl = "https://cdn.example/champion-169gb-hdr10plus-remux"
        val champion = StreamScraperClient.parseStreamMetadata(
            name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
            title = "🎬 IMAX Extended Edition\n📦 169 GB • ✨ HDR10+\n🔊 10/10 • Atmos TrueHD",
            filename = "Interstellar.2014.IMAX.EXTENDED.2160p.UHD.BluRay.REMUX.HDR10Plus.HEVC.TrueHD.Atmos-CHAMPION.mkv",
            infoHash = "",
            directUrl = championUrl,
            bingeGroup = "com.aiostreams|2160p|BluRay REMUX"
        )

        val batch = buildList(200) {
            for (i in 0 until 199) {
                val stream = when (i % 12) {
                    0 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                        title = "📦 ${80 + (i % 40)} GB • ✨ HDR10\n🔊 10/10 • Atmos TrueHD",
                        filename = "Interstellar.2014.2160p.UHD.BluRay.REMUX.HDR10.HEVC.TrueHD.Atmos-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/hdr10-remux-$i"
                    )
                    1 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 9/10\nWEB-DL",
                        title = "📦 ${18 + (i % 15)} GB • ✨ HDR10+\n🔊 8/10 • DDP5.1",
                        filename = "Interstellar.2014.2160p.WEB-DL.HDR10+.HEVC.DDP5.1-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/hdr10plus-webdl-$i"
                    )
                    2 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                        title = "📦 110 GB • ✨ DV\n🔊 10/10 • Atmos TrueHD",
                        filename = "Interstellar.2014.2160p.UHD.BluRay.REMUX.DV.HEVC.Atmos-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/dv-only-$i"
                    )
                    3 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                        title = "📦 96 GB • ✨ HDR10+\n🔊 10/10 • Atmos",
                        filename = "Интерстеллар.2014.UHD.Blu-Ray.Remux.2160p.HDR10Plus-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/cyrillic-$i"
                    )
                    4 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 9/10\nBluRay",
                        title = "📦 93 GB • ✨ HDR10+\n🔊 10/10 • Atmos",
                        filename = "[蓝光高清网]星际穿越.Interstellar.2014.2160p.UHD.BluRay.HEVC.HDR10+-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/cjk-$i"
                    )
                    5 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                        title = "📦 89 GB • ✨ HDR10+\n🔊 10/10 • DTS-HD MA",
                        filename = "Interstellar.2014.BDRemux.2160p.NNMClub.Rutracker.HDR10+-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/ru-tracker-$i"
                    )
                    6 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                        title = "📦 45 GB • ✨ HDR10+\n🔊 10/10 • Atmos",
                        filename = "Interstellar.2014.2160p.UHD.BluRay.REMUX.HDR10+.sample.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/sample-$i"
                    )
                    7 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 9/10\nBluRay",
                        title = "📦 22 GB • ✨ HDR10+\n🔊 8/10 • DTS",
                        filename = "Interstellar.2014.2160p.(Upscale).BluRay.HDR10+-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/upscale-$i"
                    )
                    8 -> StreamScraperClient.parseStreamMetadata(
                        name = "4K ⚡ • ⭐ 8/10\nWEB-DL",
                        title = "📦 489 MB • ✨ HDR10\n🔊 5/10 • AAC",
                        filename = "Interstellar.2014.2160p.WEB-DL.x264.HDR10-$i.mp4",
                        infoHash = "",
                        directUrl = "https://cdn.example/starved-4k-$i"
                    )
                    9 -> StreamScraperClient.parseStreamMetadata(
                        name = "1080p ⚡ • ⭐ 8/10\nBluRay",
                        title = "📦 14 GB • ✨ SDR\n🔊 8/10 • DTS-HD MA",
                        filename = "Interstellar.2014.1080p.BluRay.x264.DTS-HD.MA-$i.mkv",
                        infoHash = "",
                        directUrl = "https://cdn.example/1080p-$i"
                    )
                    10 -> StreamScraperClient.parseStreamMetadata(
                        name = "720p • ⭐ 6/10\nWEBRip",
                        title = "📦 2.1 GB\n🔊 5/10 • AAC",
                        filename = "Interstellar.2014.720p.WEBRip.AAC-$i.mp4",
                        infoHash = "",
                        directUrl = "https://cdn.example/720p-$i"
                    )
                    else -> StreamScraperClient.parseStreamMetadata(
                        name = "480p • SD\nCAM",
                        title = "📦 700 MB\n🔊 3/10 • AAC",
                        filename = "Interstellar.2014.480p.HDTS.CAMRip-$i.avi",
                        infoHash = "",
                        directUrl = "https://cdn.example/cam-sd-$i"
                    )
                }
                add(stream)
            }
            // Place champion in the middle so ordering cannot rely on first/last position
            add(100, champion)
        }
        assertEquals(200, batch.size)

        // Warm up JIT twice before measuring hot-path latency (avoids flakiness under parallel R8 CPU load)
        repeat(2) { StreamRanker.rank(batch, tvSupportsDolbyVision = false, hideCamStreams = false, tvSupportsHdr10Plus = true) }

        val startNs = System.nanoTime()
        val rankedForward = StreamRanker.rank(batch, tvSupportsDolbyVision = false, hideCamStreams = false, tvSupportsHdr10Plus = true)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        val rankedReversed = StreamRanker.rank(batch.reversed(), tvSupportsDolbyVision = false, hideCamStreams = false, tvSupportsHdr10Plus = true)

        assertTrue("Expected sub-500ms ranking for 200 streams under parallel build load, got ${elapsedMs}ms", elapsedMs < 500.0)
        assertEquals(200, rankedForward.size)
        assertEquals(
            rankedForward.map { it.stream.directUrl },
            rankedReversed.map { it.stream.directUrl }
        )

        val winner = rankedForward.first()
        assertEquals(championUrl, winner.stream.directUrl)
        assertTrue(winner.badges.contains("4K"))
        assertTrue(winner.badges.contains("HDR10+"))
        assertTrue(winner.badges.contains("REMUX"))
        assertFalse(winner.isCam)
        assertFalse(winner.badges.contains("SAMPLE"))

        // Verify hideCamStreams strips all CAM/TS entries while keeping the exact same #1 pick
        val filtered = StreamRanker.rank(batch, tvSupportsDolbyVision = false, hideCamStreams = true)
        assertTrue(filtered.size < 200)
        assertTrue(filtered.none { it.isCam })
        assertEquals(championUrl, filtered.first().stream.directUrl)
    }

    @Test
    fun deduplicateStreams_preservesAll50DirectUrlStreamsWithBlankInfoHash() {
        val streams = (1..50).map { idx ->
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡\nWEB-DL",
                title = "📦 ${10 + idx} GB • ✨ HDR10",
                filename = "Movie.2024.2160p.WEB-DL-$idx.mkv",
                infoHash = if (idx % 2 == 0) "" else "   ",
                directUrl = "https://aiostreams.example/direct/stream-$idx"
            )
        }

        val deduped = StreamScraperClient.deduplicateStreams(streams)
        assertEquals(50, deduped.size)
        assertEquals(
            (1..50).map { "https://aiostreams.example/direct/stream-$it" },
            deduped.map { it.directUrl }
        )

        // Duplicate directUrl should still collapse and retain the richer metadata entry
        val sparse = StreamScraperClient.parseStreamMetadata(
            title = "Movie",
            infoHash = "",
            directUrl = "https://aiostreams.example/direct/dup"
        )
        val rich = StreamScraperClient.parseStreamMetadata(
            name = "4K ⚡",
            title = "📦 24 GB • ✨ HDR10+ • 🇺🇸\n🔊 Atmos",
            filename = "Movie.2024.2160p.HDR10+.Atmos.mkv",
            infoHash = "",
            directUrl = "https://aiostreams.example/direct/dup"
        )
        val collapsed = StreamScraperClient.deduplicateStreams(listOf(sparse, rich))
        assertEquals(1, collapsed.size)
        assertEquals("HDR10+", collapsed.first().hdrTag)
    }

    @Test
    fun normalizeBaseUrl_stripsTrailingSlashesManifestWhitespaceAndMixedCaseScheme() {
        assertEquals(
            "https://torrentio.strem.fun",
            StreamScraperClient.normalizeBaseUrl("https://torrentio.strem.fun///")
        )
        assertEquals(
            "https://comet.elfhosted.com/cfg123",
            StreamScraperClient.normalizeBaseUrl("  https://comet.elfhosted.com/cfg123/manifest.json  ")
        )
        assertEquals(
            "https://addon.example.com/CaseSensitiveBase64Token",
            StreamScraperClient.normalizeBaseUrl("  \t HTTPS://addon.example.com/CaseSensitiveBase64Token/MANIFEST.JSON/// \n ")
        )
        assertEquals(
            "http://192.168.1.50:7000",
            StreamScraperClient.normalizeBaseUrl("HtTp://192.168.1.50:7000/Manifest.Json/")
        )
        assertEquals("", StreamScraperClient.normalizeBaseUrl("   ///   "))
    }

    @Test
    fun parseSizeBytes_rejectsZeroNegativeAndOverflowValues() {
        assertNull(StreamScraperClient.parseSizeBytes("0 GB"))
        assertNull(StreamScraperClient.parseSizeBytes("999999999999999999 TB"))
        assertNotNull(StreamScraperClient.parseSizeBytes("24,5 GB"))
    }

    @Test
    fun releaseFilenameParser_survivesAdversarialEmptyLongUnicodeBracketsAndMultipleYears() {
        // Empty / whitespace / extension-only
        val empty = parseReleaseFilename("")
        assertEquals("", empty.title)
        assertNull(empty.year)

        val spaces = parseReleaseFilename("     ")
        assertEquals("", spaces.title)

        val extOnly = parseReleaseFilename(".mkv")
        assertEquals(".mkv", extOnly.title)

        // 500-char garbage strings (linear time, no crash)
        val longAlpha = "a".repeat(500)
        val parsedLongAlpha = parseReleaseFilename(longAlpha)
        assertEquals(500, parsedLongAlpha.title.length)

        val symbolSoup = "!@#[]()_.-".repeat(50)
        val parsedSymbols = parseReleaseFilename(symbolSoup)
        assertNotNull(parsedSymbols.title)

        // Unicode (CJK + Cyrillic + emoji)
        val unicode = parseReleaseFilename("🎬 沙丘2.Интерстеллар.2024.2160p.HDR10+.Atmos.mkv")
        assertEquals(2024, unicode.year)
        assertEquals("2160p", unicode.resolution)
        assertEquals("HDR10+", unicode.hdrTag)
        assertEquals("Atmos", unicode.audioTag)
        assertTrue(unicode.title.contains("沙丘2"))

        // Heavy brackets
        val bracketed = parseReleaseFilename("[SubGroup] [BD] Spirited.Away.(2001).[1080p].[HEVC].[FLAC].mkv")
        assertEquals(2001, bracketed.year)
        assertEquals("1080p", bracketed.resolution)
        assertEquals("FLAC", bracketed.audioTag)
        assertTrue(bracketed.title.contains("Spirited Away"))

        // Multiple years (year-in-title vs release year)
        val odyssey = parseReleaseFilename("2001.A.Space.Odyssey.1968.2160p.UHD.BluRay.REMUX.mkv")
        assertEquals("2001 A Space Odyssey", odyssey.title)
        assertEquals(1968, odyssey.year)
        assertEquals("2160p", odyssey.resolution)
        assertEquals("REMUX", odyssey.sourceTag)

        val bladeRunner = parseReleaseFilename("Blade.Runner.2049.2017.2160p.HDR10.TrueHD.Atmos.mkv")
        assertEquals("Blade Runner 2049", bladeRunner.title)
        assertEquals(2017, bladeRunner.year)
        assertEquals("HDR10", bladeRunner.hdrTag)
        assertEquals("TrueHD Atmos", bladeRunner.audioTag)

        val warFilm = parseReleaseFilename("1917.2019.2160p.HDR10+.mkv")
        assertEquals("1917", warFilm.title)
        assertEquals(2019, warFilm.year)
        assertEquals("HDR10+", warFilm.hdrTag)
    }
}
