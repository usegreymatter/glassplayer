package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Table-driven corpus of realistic release / pack layouts. Each row: file paths in a pack, the requested
 * season/episode and the files that must be returned (empty = "no match", the caller must fail the candidate).
 * Failing rows are named in the assertion message.
 */
class EpisodeFileMatcherCorpusTest {

    private class Row(
        val name: String,
        val paths: List<String>,
        val season: Int,
        val episode: Int,
        /** Indexes into [paths] that must match; empty = no match. */
        val expected: List<Int>
    )

    private fun row(name: String, paths: List<String>, season: Int, episode: Int, vararg expected: Int) =
        Row(name, paths, season, episode, expected.toList())

    private val rows: List<Row> = listOf(
        // --- R2-1: folder range/pack marker never overrides per-file numbers ---
        row("R2-1 wide range folder, 01.mkv by own number", listOf("/Show.S01E01-E24/01.mkv", "/Show.S01E01-E24/02.mkv"), 1, 1, 0),
        row("R2-1 wide range folder, 02.mkv by own number", listOf("/Show.S01E01-E24/01.mkv", "/Show.S01E01-E24/02.mkv"), 1, 2, 1),
        row("R2-1 wide range folder, absent episode", listOf("/Show.S01E01-E24/01.mkv", "/Show.S01E01-E24/02.mkv"), 1, 25),
        row("R2-1 wide range folder, wrong season", listOf("/Show.S01E01-E24/01.mkv", "/Show.S01E01-E24/02.mkv"), 2, 1),
        row("R2-1 narrow range folder, leading numbers", listOf("/Show.S01E01-E10/01.mkv", "/Show.S01E01-E10/02.mkv"), 1, 2, 1),
        row("R2-1 range folder, E03.mkv", listOf("/Show.S01E01-E10/E03.mkv", "/Show.S01E01-E10/E04.mkv"), 1, 3, 0),
        row("R2-1 range folder, file keeps own SxxEyy", listOf("/Show.S01E01-E24/Show.S01E05.mkv", "/Show.S01E01-E24/Show.S01E06.mkv"), 1, 5, 0),
        row("R2-1 range folder, range not claimed for E01", listOf("/Show.S01E01-E10/E03.mkv", "/Show.S01E01-E10/E04.mkv"), 1, 1),
        row("R3-1 repeated SxxEyy range folder, 01.mkv", listOf("/Show.S01E01-S01E24/02.mkv", "/Show.S01E01-S01E24/01.mkv"), 1, 1, 1),
        row("R3-1 repeated SxxEyy range folder, 02.mkv", listOf("/Show.S01E01-S01E24/02.mkv", "/Show.S01E01-S01E24/01.mkv"), 1, 2, 0),
        row("R3-1 repeated NxM range folder (no season context -> safe no-match), 01.mkv", listOf("/Show.1x01-1x24/02.mkv", "/Show.1x01-1x24/01.mkv"), 1, 1),
        row("R3-1 repeated NxM range folder (no season context -> safe no-match), 02.mkv", listOf("/Show.1x01-1x24/02.mkv", "/Show.1x01-1x24/01.mkv"), 1, 2),

        // --- R2-2: explicit basename season conflicts are rejected ---
        row("R2-2 Show.S01.E03 as S02E03", listOf("Show.S01.E03.mkv"), 2, 3),
        row("R2-2 Show.S01.E03 as S01E03", listOf("Show.S01.E03.mkv"), 1, 3, 0),
        row("R2-2 Show.Season.1.E03 as S02E03", listOf("Show.Season.1.E03.mkv"), 2, 3),
        row("R2-2 Show.Season.1.E03 as S01E03", listOf("Show.Season.1.E03.mkv"), 1, 3, 0),
        row("R2-2 Season.2.Episode.04 right season", listOf("/P/Show.Season.2.Episode.04.mkv", "/P/Show.Season.2.Episode.05.mkv"), 2, 4, 0),
        row("R2-2 Season.2.Episode.04 wrong season", listOf("/P/Show.Season.2.Episode.04.mkv", "/P/Show.Season.2.Episode.05.mkv"), 1, 4),
        row("R2-2 flattened E01/E02 in 'Show S01' folder", listOf("/Show S01/E01.mkv", "/Show S01/E02.mkv"), 1, 2, 1),
        row("R2-2 flattened E01/E02 in 'Show S01' folder, wrong season", listOf("/Show S01/E01.mkv", "/Show S01/E02.mkv"), 2, 2),
        row("R2-2 S01.E03 inside multi-file pack", listOf("/P/Show.S01.E03.mkv", "/P/Show.S01.E04.mkv"), 1, 3, 0),

        // --- R2-3: NxM kept, resolutions / aspect tokens excluded ---
        row("R2-3 Show.4x03 as S04E03", listOf("Show.4x03.mkv"), 4, 3, 0),
        row("R2-3 Show.4x03 as S01E03", listOf("Show.4x03.mkv"), 1, 3),
        row("R2-3 year prefix Show.2024.1x02", listOf("Show.2024.1x02.mkv"), 1, 2, 0),
        row("R2-3 year prefix Show.2024.1x02 wrong ep", listOf("Show.2024.1x02.mkv"), 1, 3),
        row("R2-3 padded 4x03 beats bare 16x9", listOf("/P/Show.4x03.mkv", "/P/Show.16x9.mkv"), 4, 3, 0),
        row("R2-3 bare 16x9 is aspect, not S16E09", listOf("/P/Show.4x03.mkv", "/P/Show.16x9.mkv"), 16, 9),
        row("R2-3 bare 4x3 is aspect", listOf("/P/Show.4x3.mkv", "/P/Show.other.mkv"), 4, 3),
        row("R2-3 bare 21x9 is aspect", listOf("/P/Show.21x9.a.mkv", "/P/Show.b.mkv"), 21, 9),
        row("R2-3 1920x1080 is a resolution", listOf("/P/Show.1920x1080.a.mkv", "/P/Show.S01E02.mkv"), 1, 2, 1),
        row("R2-3 1920x1080 + 720x480 only", listOf("/P/Show.1920x1080.mkv", "/P/Show.720x480.mkv"), 1, 1),
        row("R2-3 DDP5.1x265 channel+codec token", listOf("/P/Show.2160p.DDP5.1x265.a.mkv", "/P/Show.1080p.x264.b.mkv"), 1, 1),
        row("R2-3 unpadded 1x1", listOf("/P/Show.1x1.mkv", "/P/Show.1x2.mkv"), 1, 2, 1),

        // --- R2-4: Premiumize URL-decoded name ---
        row("R2-4 decoded 'Show S01E01.mkv' requested S01E05", listOf("Show S01E01.mkv"), 1, 5),
        row("R2-4 decoded 'Show S01E01.mkv' requested S01E01", listOf("Show S01E01.mkv"), 1, 1, 0),

        // --- general notations ---
        row("multi-episode S01E01E02 -> E01", listOf("/Show.S01/Show.S01E01E02.mkv", "/Show.S01/Show.S01E03.mkv"), 1, 1, 0),
        row("multi-episode S01E01E02 -> E02", listOf("/Show.S01/Show.S01E01E02.mkv", "/Show.S01/Show.S01E03.mkv"), 1, 2, 0),
        row("multi-episode S01E01E02 -> E03", listOf("/Show.S01/Show.S01E01E02.mkv", "/Show.S01/Show.S01E03.mkv"), 1, 3, 1),
        row("dash range S01E01-E03 -> E03", listOf("/P/Show.S01E01-E03.mkv", "/P/Show.S01E04.mkv"), 1, 3, 0),
        row("dash range S01E01-03 -> E02", listOf("/P/Show.S01E01-03.mkv", "/P/Show.S01E04.mkv"), 1, 2, 0),
        row("1x02 notation", listOf("/P/Show - 1x02 - Title.mkv", "/P/Show - 1x03 - Title.mkv"), 1, 2, 0),
        row("S01.E02 notation", listOf("/P/Show S01.E02.mkv", "/P/Show S01.E03.mkv"), 1, 2, 0),
        row("unpadded S1E2", listOf("/P/Show.S1E2.mkv", "/P/Show.S1E3.mkv"), 1, 2, 0),
        row("lowercase s01e02 with spaces", listOf("/P/show s01 e02 720p.mkv", "/P/show s01 e03 720p.mkv"), 1, 2, 0),
        row("E1 does not match E10", listOf("/P/Show.S01E10.mkv", "/P/Show.S01E01.mkv"), 1, 1, 1),
        row("Season 1/Episode 02.mkv", listOf("/Show/Season 1/Episode 02.mkv", "/Show/Season 1/Episode 03.mkv"), 1, 2, 0),
        row("Season 1 vs Season 2 Episode 02", listOf("/Show/Season 1/Episode 02.mkv", "/Show/Season 2/Episode 02.mkv"), 2, 2, 1),
        row("Episode N without any season context", listOf("/Show/Episode 1.mkv", "/Show/Episode 2.mkv"), 1, 2),
        row("leading number inside season folder", listOf("/Show/Season 3/01 - Pilot.mkv", "/Show/Season 3/02 - Second.mkv"), 3, 2, 1),
        row("absolute numbering is not guessed", listOf("/Show/Show - 105 - Title.mkv", "/Show/Show - 106 - Title.mkv"), 5, 5),
        row("specials S00E01", listOf("/Show/Specials/Show.S00E01.Special.mkv", "/Show/Show.S01E01.mkv"), 0, 1, 0),
        row("specials folder leading number", listOf("/Show/Specials/01 - Xmas.mkv", "/Show/Specials/02 - NYE.mkv"), 0, 2, 1),
        row("special not served for S01E01", listOf("/Show/Specials/Show.S00E01.Special.mkv", "/Show/Show.S02E01.mkv"), 1, 1),
        row("sample excluded", listOf("/Show.S01E02.1080p/Show.S01E02.mkv", "/Show.S01E02.1080p/Sample/sample.mkv"), 1, 2, 0),
        row("only a sample present", listOf("/Pack/Sample/Show.S01E02.mkv"), 1, 2),
        row("extras / behind the scenes excluded", listOf("/Show.S01/Behind The Scenes/Show.S01E02.mkv", "/Show.S01/Show.S01E02.mkv"), 1, 2, 1),
        row("non-video siblings ignored", listOf("/P/Show.S01E02.srt", "/P/Show.S01E02.nfo", "/P/Show.S01E02.mkv"), 1, 2, 2),
        row("2160p x265 tokens do not confuse SxxEyy", listOf("/P/Show.S01E05.2160p.WEB-DL.DDP5.1.x265-GRP.mkv", "/P/Show.S01E06.2160p.WEB-DL.DDP5.1.x265-GRP.mkv"), 1, 5, 0),
        row("resolution after episode is not a range", listOf("/P/Show.S01E02-720p.mkv", "/P/Show.S01E03.mkv"), 1, 3, 1),
        row("1080p after episode is not a range", listOf("/P/Show.S01E02-1080p.mkv", "/P/Show.S01E03.mkv"), 1, 3, 1),
        row("year token Show.2024.E03 in season folder", listOf("/Show.2024.S01/Show.2024.E03.mkv", "/Show.2024.S01/Show.2024.E04.mkv"), 1, 3, 0),
        row("year token Show.2024.S01E03", listOf("/P/Show.2024.S01E03.mkv", "/P/Show.2024.S01E04.mkv"), 1, 4, 1),
        row("season-less single file, same episode", listOf("Show.E03.mkv"), 2, 3, 0),
        row("season-less single file, other episode", listOf("Show.E04.mkv"), 2, 3),
        row("single file with conflicting season", listOf("Show.S01E03.mkv"), 2, 3),
        row("pack of two seasons picks the right one", listOf("/Show/Season 1/Show.S01E01.mkv", "/Show/Season 2/Show.S02E01.mkv"), 2, 1, 1),
        row("episode folder SxxEyy", listOf("Show/S01E01/video.mkv", "Show/S01E02/video.mkv"), 1, 2, 1),
        row("Windows separators", listOf("Show.S01\\Show.S01E01.mkv", "Show.S01\\Show.S01E02.mkv"), 1, 2, 1),
        row("missing episode in pack is never guessed", listOf("/P/Show.S01E01.mkv", "/P/Show.S01E02.mkv"), 1, 7)
    )

    @Test
    fun corpusHasEnoughRows() {
        assertTrue("corpus too small: ${rows.size}", rows.size >= 40)
    }

    @Test
    fun corpus() {
        val failures = rows.mapNotNull { r ->
            val actual = EpisodeFileMatcher.findMatches(r.paths, r.season, r.episode) { it }
            val expected = r.expected.map { r.paths[it] }
            if (actual == expected) null
            else "[${r.name}] S${r.season}E${r.episode}: expected $expected but was $actual"
        }
        assertEquals("Failing corpus rows:\n" + failures.joinToString("\n"), 0, failures.size)
    }
}
