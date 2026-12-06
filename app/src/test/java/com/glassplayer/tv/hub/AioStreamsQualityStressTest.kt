package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.StreamScraperClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real-world quality & visual stress test built from live AIOStreams responses
 * on a Samsung 4K HDR10+ TV (no Dolby Vision).
 */
class AioStreamsQualityStressTest {

    @Test
    fun interstellar_picksEnglishHdr10RemuxOverCyrillicAndNoHdr() {
        val streams = listOf(
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "📦 103 GB",
                filename = "Interstellar (2014) Remux-2160p Proper mkv",
                infoHash = "",
                directUrl = "https://example.com/0",
                bingeGroup = "com.aiostreams|2160p|BluRay REMUX"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "📦 96 GB • ✨ HDR10\n🔊 9/10 • DD DTS-HD MA DTS",
                filename = "Интерстеллар.2014.UHD.Blu-Ray.Remux.2160p.mkv",
                infoHash = "",
                directUrl = "https://example.com/1",
                bingeGroup = "com.aiostreams|2160p|BluRay REMUX"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "📦 89 GB • ✨ HDR10\n🔊 9/10 • DTS-HD MA",
                filename = "Interstellar.2014.MULTi.iNTERNAL.UHD.BluRay.2160p.DTS-HD.MA.mkv",
                infoHash = "",
                directUrl = "https://example.com/4",
                bingeGroup = "com.aiostreams|2160p|BluRay REMUX"
            )
        )

        val ranked = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = true)
        assertEquals("https://example.com/4", ranked.first().stream.directUrl)
        assertTrue(ranked.first().badges.contains("4K"))
        assertTrue(ranked.first().badges.contains("HDR10"))
        assertTrue(ranked.first().badges.contains("REMUX"))
    }

    @Test
    fun dunePartTwo_picksCleanHdrBDRemuxOverRussianTrackerCjkAndFullDisc() {
        val streams = listOf(
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "📦 86 GB",
                filename = "Dune.Part.Two.2024.BDRemux.2160p.NNMClub.mkv",
                infoHash = "",
                directUrl = "https://example.com/nnm"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "📦 74 GB • ✨ HDR",
                filename = "Dune.Part.Two.2024.BDRemux.2160p.HDR.mkv",
                infoHash = "",
                directUrl = "https://example.com/hdr-remux"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 9/10\nBluRay",
                title = "📦 93 GB\n🔊 10/10 • Atmos",
                filename = "[蓝光高清网]沙丘2.Dune.Part.Two.2024.UHD.BluRay.2160p.HEVC.Atmos.TrueHD.mkv",
                infoHash = "",
                directUrl = "https://example.com/cjk"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 9/10\nBluRay",
                title = "📦 85 GB",
                filename = "Dune.Part.Two.2024.COMPLETE.UHD.BLURAY-DOUHD",
                infoHash = "",
                directUrl = "https://example.com/disc"
            )
        )

        val ranked = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = true)
        assertEquals("https://example.com/hdr-remux", ranked.first().stream.directUrl)
    }

    @Test
    fun lotrReturnOfTheKing_picksExtendedHdr10AtmosRemuxOverNoHdrAndRussianMvo() {
        val streams = listOf(
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "🎬 Extended Edition\n📦 169 GB\n🔊 10/10 • Atmos DTS-HD MA TrueHD",
                filename = "The.Lord.of.the.Rings.The.Return.of.the.King.2003.EXTENDED.PROPER.2160p.BluRay.REMUX.mkv",
                infoHash = "",
                directUrl = "https://example.com/no-hdr"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "🎬 Extended Edition\n📦 165 GB • ✨ HDR10\n🔊 10/10 • Atmos DD TrueHD DTS-HD MA",
                filename = "The.Lord.of.the.Rings.The.Return.Of.The.King.2003.EXTENDED.2160p.UHD.BluRay.REMUX.HEVC.mkv",
                infoHash = "",
                directUrl = "https://example.com/extended-hdr10-atmos"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 10/10\nBluRay REMUX",
                title = "📦 142 GB • ✨ HDR10\n🔊 10/10 • Atmos DD DTS-HD MA TrueHD",
                filename = "The.Lord.of.the.Rings.The.Return.of.the.King.2003.D.MVO.BDREMUX.2160p.mkv",
                infoHash = "",
                directUrl = "https://example.com/ru-mvo"
            )
        )

        val ranked = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = true)
        assertEquals("https://example.com/extended-hdr10-atmos", ranked.first().stream.directUrl)
    }

    @Test
    fun severance_picksReal11GbHdr10AtmosHevcOverH264SeasonPackAndStarved489Mb4K() {
        val streams = listOf(
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 8.5/10\nWEB-DL",
                title = "📦 81 GB • ✨ HDR",
                filename = "Severance.S01.PLSUB.2160p.HDR.WEB.h264-SCENE",
                infoHash = "",
                directUrl = "https://example.com/h264-pack"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 8.5/10\nWEB-DL",
                title = "📦 11 GB • ✨ HDR10\n🔊 10/10 • DD+ Atmos",
                filename = "Severance.S01E01.HDR.2160p.WEB.H265-PECULATE.mkv",
                infoHash = "",
                directUrl = "https://example.com/hdr10-atmos-hevc"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 8.5/10\nWEB-DL",
                title = "📦 489 MB • ✨ SDR\n🔊 5/10 • AAC",
                filename = "Severance.S01E01.2160p.SDR.WEB.DL.x264.DailyFliX.mp4",
                infoHash = "",
                directUrl = "https://example.com/starved-4k"
            )
        )

        val ranked = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = true)
        assertEquals("https://example.com/hdr10-atmos-hevc", ranked.first().stream.directUrl)
        assertEquals("https://example.com/starved-4k", ranked.last().stream.directUrl)
    }

    @Test
    fun breakingBad_neverPicksSampleOrFakeUpscaleOverCleanNative4KWebDl() {
        val streams = listOf(
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 9/10\nBluRay",
                title = "📦 3 GB • ✨ Upscaled\n🔊 6.5/10 • DTS",
                filename = "Breaking.Bad.Season.1.Episode.01.Pilot.2160P.(Upscale).BluRay.mkv",
                infoHash = "",
                directUrl = "https://example.com/upscale"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 8.5/10\nWEB-DL",
                title = "📦 41 GB",
                filename = "breaking.bad.s01e01.2160p.web.h265-noma.sample.mkv",
                infoHash = "",
                directUrl = "https://example.com/sample"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ • ⭐ 8.5/10\nWEB-DL",
                title = "📦 6 GB • ✨ SDR\n🔊 8/10 • DD+",
                filename = "Breaking.Bad.S01E01.NORDiC.2160p.SDR.WEB.H265-EGEN.mkv",
                infoHash = "",
                directUrl = "https://example.com/native-4k"
            )
        )

        val ranked = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = true)
        assertEquals("https://example.com/native-4k", ranked.first().stream.directUrl)
        assertEquals("https://example.com/sample", ranked.last().stream.directUrl)
        assertFalse(ranked.first().badges.contains("SAMPLE"))
    }

    @Test
    fun media3BufferCap_scalesSafelyAcrossLowRamAndHighRamTvs() {
        val streamer512Mb = com.glassplayer.tv.Media3Engine.computeTargetBufferBytes(512L * 1024 * 1024)
        val stick256Mb = com.glassplayer.tv.Media3Engine.computeTargetBufferBytes(256L * 1024 * 1024)
        val low128Mb = com.glassplayer.tv.Media3Engine.computeTargetBufferBytes(128L * 1024 * 1024)

        assertEquals(160 * 1024 * 1024, streamer512Mb)
        assertTrue(stick256Mb in (70 * 1024 * 1024)..(95 * 1024 * 1024))
        assertEquals(48 * 1024 * 1024, low128Mb)
    }
}
