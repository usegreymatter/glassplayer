package com.glassplayer.tv

import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.RdTorrentFile
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.SubtitleDownloadClient
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HubCoreTest {

    // --- StreamRanker Tests ---

    @Test
    fun ranksHdr10PlusAboveHdr10AboveDvOnlyForSamsungTvs() {
        val hdr10Plus = ScraperStream(
            infoHash = "aaa1",
            title = "Interstellar.2014.2160p.UHD.BluRay.HDR10+.Atmos.mkv",
            resolution = "2160p",
            hdrTag = "HDR10+",
            audioTag = "Atmos",
            languages = listOf("en")
        )
        val hdrDvHybrid = ScraperStream(
            infoHash = "aaa2",
            title = "Interstellar.2014.2160p.UHD.BluRay.DV.HDR10.Atmos.mkv",
            resolution = "2160p",
            hdrTag = "HDR+DV",
            audioTag = "Atmos",
            languages = listOf("en")
        )
        val sdr1080 = ScraperStream(
            infoHash = "aaa3",
            title = "Interstellar.2014.1080p.BluRay.DDP5.1.mkv",
            resolution = "1080p",
            hdrTag = null,
            audioTag = "DDP5.1",
            languages = listOf("en")
        )
        val dvOnly = ScraperStream(
            infoHash = "aaa4",
            title = "Interstellar.2014.2160p.WEB-DL.DV.Atmos.mkv",
            resolution = "2160p",
            hdrTag = "DV",
            audioTag = "Atmos",
            languages = listOf("en")
        )

        val ranked = StreamRanker.rank(listOf(dvOnly, sdr1080, hdrDvHybrid, hdr10Plus), tvSupportsHdr10Plus = true)
        assertEquals(listOf("aaa1", "aaa2", "aaa3", "aaa4"), ranked.map { it.stream.infoHash })

        // Verify exact core weight deltas:
        // HDR10+ (+40) vs HDR+DV (+30) => +10 difference
        assertEquals(10, ranked[0].score - ranked[1].score)
        // DV Only (-100) must score well below 1080p SDR (+25)
        assertTrue(ranked[2].score > ranked[3].score)
        assertTrue(ranked[3].badges.contains("DV Only"))
    }

    @Test
    fun penalizesRussianFirstAndCyrillicReleases() {
        val english4k = ScraperStream(
            infoHash = "en4k",
            title = "Dune.Part.Two.2024.2160p.HDR10.mkv",
            resolution = "2160p",
            hdrTag = "HDR10",
            languages = listOf("en")
        )
        val russianFirstDual = ScraperStream(
            infoHash = "ru4k",
            title = "Дюна.Часть.вторая.2024.2160p.HDR10.RUS.ENG.mkv",
            resolution = "2160p",
            hdrTag = "HDR10",
            languages = listOf("ru", "en")
        )
        val russianOnly = ScraperStream(
            infoHash = "ruonly",
            title = "Dune.Part.Two.2024.2160p.HDR10.RUS.mkv",
            resolution = "2160p",
            hdrTag = "HDR10",
            languages = listOf("ru")
        )

        val ranked = StreamRanker.rank(listOf(russianOnly, russianFirstDual, english4k))
        assertEquals("en4k", ranked[0].stream.infoHash)
        assertEquals("ru4k", ranked[1].stream.infoHash)
        assertEquals("ruonly", ranked[2].stream.infoHash)
        // Russian-first with EN still loses 60 pts compared to clean EN
        assertEquals(60, ranked[0].score - ranked[1].score)
        // Russian-only loses both -60 and misses +30 EN bonus => 90 pts below EN
        assertEquals(90, ranked[0].score - ranked[2].score)
    }

    @Test
    fun penalizesCamAndTelesyncReleases() {
        val cam = ScraperStream(
            infoHash = "cam1",
            title = "Movie.2025.1080p.HDCAM.mkv",
            resolution = "1080p",
            languages = listOf("en")
        )
        val clean720 = ScraperStream(
            infoHash = "clean720",
            title = "Movie.2025.720p.WEB-DL.mkv",
            resolution = "720p",
            languages = listOf("en")
        )
        val ranked = StreamRanker.rank(listOf(cam, clean720))
        assertEquals("clean720", ranked.first().stream.infoHash)
    }

    // --- StreamScraperClient Metadata Parsing Tests ---

    @Test
    fun parsesHdr10PlusHybridDvOnlyAudioSizeSeedersAndLanguages() {
        val s1 = StreamScraperClient.parseStreamMetadata(
            name = "Torrentio\n4k HDR10+",
            title = "Dune.2021.2160p.UHD.BluRay.HDR10+.TrueHD.7.1.Atmos.mkv\n👤 245 💾 32.5 GB ⚙️ RARBG\n🇬🇧",
            filename = "Dune.2021.2160p.UHD.BluRay.HDR10+.TrueHD.7.1.Atmos.mkv",
            infoHash = "ABCDEF1234",
            fileIdx = 0,
            sizeBytesHint = null,
            source = "Torrentio"
        )
        assertEquals("abcdef1234", s1.infoHash)
        assertEquals("2160p", s1.resolution)
        assertEquals("HDR10+", s1.hdrTag)
        assertEquals("Atmos", s1.audioTag)
        assertEquals(245, s1.seeders)
        assertEquals((32.5 * 1024 * 1024 * 1024).toLong(), s1.sizeBytes)
        assertEquals(listOf("en"), s1.languages)

        val hybrid = StreamScraperClient.parseStreamMetadata(
            title = "Oppenheimer.2023.2160p.BluRay.DV.HDR10.DTS-HD.MA.5.1.mkv\n👤 90 💾 18.2 GB",
            infoHash = "1111",
            source = "Comet"
        )
        assertEquals("HDR+DV", hybrid.hdrTag)
        assertEquals("DTS-HD MA", hybrid.audioTag)

        val dvOnly = StreamScraperClient.parseStreamMetadata(
            title = "Severance.S01E01.2160p.ATVP.WEB-DL.DoVi.DDP5.1.mkv\n👤 50 💾 4.5 GB",
            infoHash = "2222",
            source = "Torrentio"
        )
        assertEquals("DV", dvOnly.hdrTag)
        assertEquals("DDP5.1", dvOnly.audioTag)

        val russian = StreamScraperClient.parseStreamMetadata(
            title = "Интерстеллар.2014.2160p.HDR.mkv\n👤 30 💾 22 GB\n🇷🇺 / 🇬🇧",
            infoHash = "3333",
            source = "Torrentio"
        )
        assertEquals("HDR10", russian.hdrTag)
        assertEquals("ru", russian.languages.first())
        assertTrue(StreamRanker.isRussianFirst(russian))
    }

    @Test
    fun deduplicatesStreamsKeepingRichestMetadata() {
        val sparse = ScraperStream(infoHash = "abc", fileIdx = 1, title = "Movie.mkv", source = "Comet")
        val rich = ScraperStream(
            infoHash = "ABC",
            fileIdx = 1,
            title = "Movie.2160p.HDR10+.mkv",
            filename = "Movie.2160p.HDR10+.mkv",
            sizeBytes = 10_000_000_000L,
            resolution = "2160p",
            hdrTag = "HDR10+",
            audioTag = "Atmos",
            languages = listOf("en"),
            source = "Torrentio"
        )
        val deduped = StreamScraperClient.deduplicateStreams(listOf(sparse, rich))
        assertEquals(1, deduped.size)
        assertEquals("Torrentio", deduped.first().source)
        assertEquals("HDR10+", deduped.first().hdrTag)
    }

    // --- Real-Debrid File-ID Matching Tests ---

    @Test
    fun rdFileIdMatchingPrefersExactFilenameThenSizeThenOneBasedFileIdxThenLargest() {
        val files = listOf(
            RdTorrentFile(id = 1, path = "/Show/Season 1/Show.S01E01.1080p.mkv", bytes = 2_000_000_000L),
            RdTorrentFile(id = 2, path = "/Show/Season 1/Show.S01E02.1080p.mkv", bytes = 2_500_000_000L),
            RdTorrentFile(id = 3, path = "/Show/Season 1/Show.S01E03.1080p.mkv", bytes = 3_100_000_000L),
            RdTorrentFile(id = 4, path = "/Show/Season 1/ReadMe.txt", bytes = 1_024L)
        )

        // 1. Exact filename match (case-insensitive basename) beats mismatched fileIdx
        assertEquals(
            2,
            RealDebridClient.matchTargetFileId(
                files = files,
                targetFilename = "show.s01e02.1080p.mkv",
                targetSizeBytes = null,
                stremioFileIdx = 0
            )
        )

        // 2. Size match within 1% tolerance when filename differs and fileIdx is absent
        assertEquals(
            3,
            RealDebridClient.matchTargetFileId(
                files = files,
                targetFilename = "different_name.mkv",
                targetSizeBytes = 3_095_000_000L,
                stremioFileIdx = null
            )
        )

        // 3. 1-based fallback to stremioFileIdx + 1 when neither filename nor size matches
        assertEquals(
            1,
            RealDebridClient.matchTargetFileId(
                files = files,
                targetFilename = "nonexistent.mkv",
                targetSizeBytes = 999_000_000L,
                stremioFileIdx = 0 // 0 + 1 => id 1
            )
        )

        // 4. Largest video file fallback when no hints are provided
        assertEquals(
            3,
            RealDebridClient.matchTargetFileId(
                files = files,
                targetFilename = null,
                targetSizeBytes = null,
                stremioFileIdx = null
            )
        )
    }

    // --- WatchProgressStore Persistence & Logic Tests ---

    @Test
    fun watchProgressPersistsReloadsAndFiltersContinueWatching() {
        val tempDir = Files.createTempDirectory("hub_progress_test").toFile()
        val file = File(tempDir, "hub_watch_progress.json")
        try {
            val store = WatchProgressStore(file)

            // Movie with special characters in title, 45% watched -> included
            store.upsertProgress(
                WatchProgressEntry(
                    tmdbId = 157336,
                    imdbId = "tt0816692",
                    mediaType = "movie",
                    title = "Interstellar: \"Endurance\"\nCut",
                    posterPath = "/poster.jpg",
                    positionMs = 45 * 60_000L,
                    durationMs = 100 * 60_000L,
                    updatedAtMs = 2000L
                )
            )
            // Barely started movie (10s preview) -> excluded from Continue Watching
            store.upsertProgress(
                WatchProgressEntry(
                    tmdbId = 100,
                    mediaType = "movie",
                    title = "Barely Started",
                    positionMs = 10_000L,
                    durationMs = 100 * 60_000L,
                    updatedAtMs = 3000L
                )
            )
            // Completed movie (95%) -> excluded from Continue Watching
            store.upsertProgress(
                WatchProgressEntry(
                    tmdbId = 200,
                    mediaType = "movie",
                    title = "Already Finished",
                    positionMs = 95 * 60_000L,
                    durationMs = 100 * 60_000L,
                    updatedAtMs = 4000L
                )
            )
            // TV show with two episodes -> only latest episode should appear in Continue Watching
            store.upsertProgress(
                WatchProgressEntry(
                    tmdbId = 95396,
                    imdbId = "tt11280740",
                    mediaType = "tv",
                    title = "Severance",
                    season = 1,
                    episode = 1,
                    episodeTitle = "Good News About Hell",
                    positionMs = 20 * 60_000L,
                    durationMs = 55 * 60_000L,
                    updatedAtMs = 1500L
                )
            )
            store.upsertProgress(
                WatchProgressEntry(
                    tmdbId = 95396,
                    imdbId = "tt11280740",
                    mediaType = "tv",
                    title = "Severance",
                    season = 1,
                    episode = 2,
                    episodeTitle = "Half Loop",
                    positionMs = 25 * 60_000L,
                    durationMs = 55 * 60_000L,
                    updatedAtMs = 5000L
                )
            )

            // Reload from disk with a fresh instance
            val reloaded = WatchProgressStore(file)
            val cw = reloaded.getContinueWatching()
            assertEquals(2, cw.size)
            assertEquals("Severance", cw[0].title)
            assertEquals(2, cw[0].episode)
            assertEquals("Interstellar: \"Endurance\"\nCut", cw[1].title)
            assertEquals("tt0816692", cw[1].imdbId)

            // Mark Severance S01E02 completed -> falls back to S01E01 or disappears
            reloaded.markCompleted(95396, "tv", season = 1, episode = 2)
            assertTrue(reloaded.getEntry(95396, "tv", 1, 2)!!.isCompleted)

            // Remove Interstellar
            reloaded.removeEntry(157336, "movie")
            assertNull(reloaded.getEntry(157336, "movie"))

            // Clear all
            reloaded.clearAll()
            assertTrue(reloaded.getAllEntries().isEmpty())
            assertFalse(file.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // --- Subtitle Zip Extraction & Utility Tests ---

    @Test
    fun extractsFirstSrtFromZipArchive() {
        val tempDir = Files.createTempDirectory("hub_sub_test").toFile()
        try {
            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("notes.txt"))
                zos.write("readme".toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("nested/Interstellar.en.srt"))
                zos.write("1\n00:00:01,000 --> 00:00:03,000\nDo not go gentle.\n".toByteArray())
                zos.closeEntry()
            }
            val dest = File(tempDir, "out.srt")
            val extracted = SubtitleDownloadClient.extractFirstSubtitleFromZip(baos.toByteArray(), dest)
            assertNotNull(extracted)
            assertTrue(extracted!!.readText().contains("Do not go gentle."))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun providerAndGenreAndFormHelpersWorkCleanly() {
        assertEquals(StreamingProvider.APPLE_TV, StreamingProvider.fromName("Apple TV+"))
        assertEquals(StreamingProvider.MAX, StreamingProvider.fromName("HBO Max"))
        assertEquals(StreamingProvider.PRIME_VIDEO, StreamingProvider.fromName("Amazon Prime"))
        assertEquals(StreamingProvider.NETFLIX, StreamingProvider.fromTmdbId(8))

        assertEquals(878, TmdbClient.genreIdForName("Sci-Fi", "movie"))
        assertEquals(10765, TmdbClient.genreIdForName("Sci-Fi", "tv"))
        assertEquals(53, TmdbClient.genreIdForName("Thriller", "movie"))

        val parsed = LanConfigServer.parseFormUrlEncoded(
            "openai_key=sk-test+123&watch_region=us&scraper_urls=https%3A%2F%2Ftorrentio.strem.fun"
        )
        assertEquals("sk-test 123", parsed["openai_key"])
        assertEquals("us", parsed["watch_region"])
        assertEquals("https://torrentio.strem.fun", parsed["scraper_urls"])
    }
}
