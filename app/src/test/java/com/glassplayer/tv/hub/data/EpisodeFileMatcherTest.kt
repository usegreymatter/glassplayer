package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeFileMatcherTest {

    private val pack = listOf(
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Show.Name.S01E01.1080p.BluRay.x265-GRP.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Show.Name.S01E02.1080p.BluRay.x265-GRP.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Show.Name.S01E10.1080p.BluRay.x265-GRP.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Show.Name.S01E11.1080p.BluRay.x265-GRP.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Sample/show.name.s01e02.sample.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Extras/Show.Name.S01E02.Behind.The.Scenes.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Show.Name.S00E01.Special.1080p.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Show.Name.S02E02.1080p.mkv",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/info.nfo",
        "/Show.Name.S01.1080p.BluRay.x265-GRP/Subs/Show.Name.S01E02.srt"
    )

    private fun match(paths: List<String>, season: Int, episode: Int): List<String> =
        EpisodeFileMatcher.findMatches(paths, season, episode) { it }

    @Test
    fun episodeOneDoesNotMatchTenOrEleven() {
        val e1 = match(pack, 1, 1)
        assertEquals(1, e1.size)
        assertTrue(e1.single().contains("S01E01."))
    }

    @Test
    fun picksRequestedEpisodeAndExcludesSamplesExtrasSubsAndWrongSeason() {
        val e2 = match(pack, 1, 2)
        assertEquals(listOf(pack[1]), e2)
    }

    @Test
    fun tenAndElevenMatchOnlyThemselves() {
        assertEquals(listOf(pack[2]), match(pack, 1, 10))
        assertEquals(listOf(pack[3]), match(pack, 1, 11))
    }

    @Test
    fun wrongSeasonIsRejected() {
        assertTrue(match(pack, 3, 2).isEmpty())
        // S02E02 exists only in season 2
        assertEquals(listOf(pack[7]), match(pack, 2, 2))
    }

    @Test
    fun specialsSeasonZeroMatches() {
        assertEquals(listOf(pack[6]), match(pack, 0, 1))
        assertTrue(match(pack, 0, 2).isEmpty())
    }

    @Test
    fun missingEpisodeInPackIsNotGuessed() {
        // Largest/first file must never be chosen when E05 is absent.
        assertTrue(match(pack, 1, 5).isEmpty())
    }

    @Test
    fun multiEpisodeFileMatchesBothEpisodes() {
        val files = listOf(
            "/Show.S01/Show.S01E01E02.720p.mkv",
            "/Show.S01/Show.S01E03.720p.mkv"
        )
        assertEquals(listOf(files[0]), match(files, 1, 1))
        assertEquals(listOf(files[0]), match(files, 1, 2))
        assertEquals(listOf(files[1]), match(files, 1, 3))
    }

    @Test
    fun dashedMultiEpisodeRangeMatchesAllCoveredEpisodes() {
        val files = listOf("/Show.S01/Show.S01E01-E03.mkv", "/Show.S01/Show.S01E04.mkv")
        assertEquals(listOf(files[0]), match(files, 1, 2))
        assertEquals(listOf(files[0]), match(files, 1, 3))
        assertEquals(listOf(files[1]), match(files, 1, 4))
    }

    @Test
    fun resolutionAfterEpisodeIsNotTreatedAsEpisodeRange() {
        val parsed = EpisodeFileMatcher.parse("/Show/Show.S01E02-720p.mkv")
        assertEquals(setOf(2), parsed?.episodes)
    }

    @Test
    fun variantNotationsAreRecognised() {
        assertEquals(setOf(2), EpisodeFileMatcher.parse("Show - 1x02 - Title.mkv")?.episodes)
        assertEquals(1, EpisodeFileMatcher.parse("Show - 1x02 - Title.mkv")?.season)
        assertEquals(1, EpisodeFileMatcher.parse("Show S01.E02.mkv")?.season)
        assertEquals(setOf(2), EpisodeFileMatcher.parse("Show S01.E02.mkv")?.episodes)
        assertEquals(setOf(2), EpisodeFileMatcher.parse("Show s01 e02 720p.mkv")?.episodes)
    }

    @Test
    fun episodeWordInsideSeasonFolderUsesFolderSeason() {
        val files = listOf(
            "/Show/Season 1/Episode 1.mkv",
            "/Show/Season 1/Episode 2.mkv",
            "/Show/Season 2/Episode 2.mkv",
            "/Show/Season 1/Episode 12.mkv"
        )
        assertEquals(listOf(files[1]), match(files, 1, 2))
        assertEquals(listOf(files[2]), match(files, 2, 2))
        assertEquals(listOf(files[3]), match(files, 1, 12))
    }

    @Test
    fun episodeWithoutAnySeasonContextIsNotConfident() {
        val files = listOf("/Show/Episode 1.mkv", "/Show/Episode 2.mkv")
        assertTrue(match(files, 1, 2).isEmpty())
    }

    @Test
    fun leadingNumberInsideSeasonFolderMatches() {
        val files = listOf("/Show/Season 3/01 - Pilot.mkv", "/Show/Season 3/02 - Second.mkv")
        assertEquals(listOf(files[1]), match(files, 3, 2))
    }

    @Test
    fun singleUnmarkedVideoIsAcceptedButMarkedWrongEpisodeIsNot() {
        val unmarked = listOf("/Show.Name.1080p.WEB/Show.Name.1080p.WEB.mkv", "/Show.Name.1080p.WEB/readme.txt")
        assertEquals(listOf(unmarked[0]), match(unmarked, 1, 2))
        val wrong = listOf("/Show/Show.S01E05.mkv")
        assertTrue(match(wrong, 1, 2).isEmpty())
    }

    @Test
    fun episodeMarkerInParentFolderIsUsedWhenBasenameHasNone() {
        val files = listOf("Show/S01E01/video.mkv", "Show/S01E02/video.mkv")
        assertEquals(listOf(files[1]), match(files, 1, 2))
        assertEquals(listOf(files[0]), match(files, 1, 1))
        val parsed = EpisodeFileMatcher.parse("Show/S01E02/video.mkv")
        assertEquals(1, parsed?.season)
        assertEquals(setOf(2), parsed?.episodes)
    }

    @Test
    fun plainSeasonFolderWithUnmarkedBasenameStaysUnmatched() {
        assertNull(EpisodeFileMatcher.parse("Show/Season 1/video.mkv"))
    }

    @Test
    fun resolutionTokensAreNotMistakenForNxMEpisodes() {
        assertNull(EpisodeFileMatcher.parse("/Movie/Movie.1920x1080.mkv"))
    }

    @Test
    fun extrasAndNonVideoDetection() {
        assertTrue(EpisodeFileMatcher.isExtra("/Pack/Extras/Show.S01E01.mkv"))
        assertTrue(EpisodeFileMatcher.isExtra("/Pack/Show.S01E01.sample.mkv"))
        assertFalse(EpisodeFileMatcher.isExtra("/Pack/Show.S01E01.mkv"))
        assertFalse(EpisodeFileMatcher.isExtra("/Trailer.Park.Boys.S01/Trailer.Park.Boys.S01E01.mkv"))
        assertFalse(EpisodeFileMatcher.isVideo("/Pack/Show.S01E01.srt"))
    }

    @Test
    fun isEpisodeRequestRules() {
        assertTrue(EpisodeFileMatcher.isEpisodeRequest(1, 2))
        assertTrue(EpisodeFileMatcher.isEpisodeRequest(0, 1))
        assertFalse(EpisodeFileMatcher.isEpisodeRequest(null, null))
        assertFalse(EpisodeFileMatcher.isEpisodeRequest(1, null))
        assertFalse(EpisodeFileMatcher.isEpisodeRequest(1, 0))
    }

    // --- v8.9.3 P2 review fixes ---

    @Test
    fun packFolderRangeDoesNotOverrideFilesOwnMarker() {
        val files = listOf("/Show.S01E01-E10/E03.mkv", "/Show.S01E01-E10/E04.mkv")
        assertEquals(listOf(files[0]), match(files, 1, 3))
        assertEquals(listOf(files[1]), match(files, 1, 4))
        assertTrue(match(files, 1, 1).isEmpty())
        assertEquals(setOf(3), EpisodeFileMatcher.parse(files[0])?.episodes)
    }

    @Test
    fun rangeFolderWithUnmarkedBasenameIsUnmatchedUnlessOnlyVideo() {
        assertNull(EpisodeFileMatcher.parse("/Show.S01E01-E10/video.mkv"))
        val two = listOf("/Show.S01E01-E10/a.mkv", "/Show.S01E01-E10/b.mkv")
        assertTrue(match(two, 1, 2).isEmpty())
        val one = listOf("/Show.S01E01-E10/a.mkv")
        assertEquals(one, match(one, 1, 2))
    }

    @Test
    fun seasonlessSingleFileReleaseIsAcceptedForMatchingEpisodeOnly() {
        val e3 = listOf("Show.E03.mkv")
        assertEquals(e3, match(e3, 2, 3))
        val flat = listOf("Episode 03.mkv")
        assertEquals(flat, match(flat, 2, 3))
        assertTrue(match(listOf("Show.E04.mkv"), 2, 3).isEmpty())
        assertTrue(match(listOf("Show.S01E03.mkv"), 2, 3).isEmpty())
    }

    @Test
    fun unpaddedNxMIsRecognisedButResolutionsAreNot() {
        assertEquals(1, EpisodeFileMatcher.parse("Show 1x1.mkv")?.season)
        assertEquals(setOf(1), EpisodeFileMatcher.parse("Show 1x1.mkv")?.episodes)
        assertEquals(setOf(12), EpisodeFileMatcher.parse("Show.1x12.mkv")?.episodes)
        assertNull(EpisodeFileMatcher.parse("Movie.720x480.mkv"))
        assertNull(EpisodeFileMatcher.parse("Movie.1920x1080.mkv"))
        assertNull(EpisodeFileMatcher.parse("Movie.16x9.mkv"))
    }

    @Test
    fun matchesSingleFileRejectsWrongEpisodeAndAcceptsRightOrUnmarked() {
        assertFalse(EpisodeFileMatcher.matchesSingleFile("Show.S01E01.mkv", 1, 5))
        assertTrue(EpisodeFileMatcher.matchesSingleFile("Show.S01E05.mkv", 1, 5))
        assertTrue(EpisodeFileMatcher.matchesSingleFile("Show.1080p.mkv", 1, 5))
        assertFalse(EpisodeFileMatcher.matchesSingleFile("", 1, 5))
    }

    // --- RealDebridClient.matchTargetFileId integration ---

    private fun rdFiles(paths: List<String>, sizes: List<Long>? = null) =
        paths.mapIndexed { i, p -> RdTorrentFile(id = i + 1, path = p, bytes = sizes?.get(i) ?: 1_000_000_000L, selected = true) }

    @Test
    fun rdTvRequestReturnsNullInsteadOfLargestFileWhenEpisodeAbsent() {
        val files = rdFiles(pack, pack.indices.map { (it + 1) * 100_000_000L })
        assertNull(
            RealDebridClient.matchTargetFileId(
                files = files, targetFilename = null, targetSizeBytes = null,
                stremioFileIdx = null, season = 1, episode = 7
            )
        )
    }

    @Test
    fun rdTvRequestIgnoresWrongFilenameAndFileIdxHints() {
        val files = rdFiles(pack)
        // Hints point at E01 (id 1) but E02 was requested: episode wins.
        val picked = RealDebridClient.matchTargetFileId(
            files = files,
            targetFilename = "Show.Name.S01E01.1080p.BluRay.x265-GRP.mkv",
            targetSizeBytes = null,
            stremioFileIdx = 0,
            season = 1,
            episode = 2
        )
        assertEquals(2, picked)
    }

    @Test
    fun rdTvRequestAppliesFileIdxOnlyInsideMatchedPool() {
        val files = rdFiles(
            listOf(
                "/Pack/Show.S01E02.1080p.mkv",
                "/Pack/Show.S01E02.2160p.mkv",
                "/Pack/Show.S01E03.2160p.mkv"
            )
        )
        val picked = RealDebridClient.matchTargetFileId(
            files = files, targetFilename = null, targetSizeBytes = null,
            stremioFileIdx = 1, season = 1, episode = 2
        )
        assertEquals(2, picked)
    }

    @Test
    fun rdMovieRequestKeepsLargestVideoFallback() {
        val files = listOf(
            RdTorrentFile(1, "/Movie/Movie.2020.1080p.mkv", 4_000_000_000L, true),
            RdTorrentFile(2, "/Movie/Movie.2020.sample.mkv", 50_000_000L, true),
            RdTorrentFile(3, "/Movie/readme.txt", 1_000L, true)
        )
        assertEquals(
            1,
            RealDebridClient.matchTargetFileId(
                files = files, targetFilename = null, targetSizeBytes = null, stremioFileIdx = null
            )
        )
    }
}
