package com.glassplayer.tv.hub.data

/**
 * Pure matcher that finds the file(s) of a torrent/pack that belong to a requested
 * season + episode. Used by every debrid client so a TV request never silently falls
 * back to "the largest file" or "the first link" of a pack (which plays the wrong episode).
 *
 * Recognised markers (case-insensitive):
 *  - `S01E02`, `S01.E02`, `S01 E02`, multi-episode `S01E01E02`, `S01E01-E03`, `S01E01-03`
 *  - `1x02`
 *  - `Episode 2` / `Ep02` / `E02` combined with a season folder (`Season 1`, `S01`, `Specials` = season 0)
 *  - `02 - Title.mkv` inside a season folder (only when nothing else in the name identifies the episode)
 *
 * Extras (sample / extras / featurettes / trailers folders, `sample` files) and non-video files are excluded.
 * Digits are matched as whole numbers, so E1 never matches E10 / E11.
 */
internal object EpisodeFileMatcher {

    /** True when the request is for a specific TV episode (season 0 = specials is allowed). */
    fun isEpisodeRequest(season: Int?, episode: Int?): Boolean =
        season != null && episode != null && season >= 0 && episode > 0

    internal data class ParsedEpisode(val season: Int?, val episodes: Set<Int>)

    private val VIDEO_EXTENSIONS = setOf(
        "mkv", "mp4", "avi", "m4v", "mov", "ts", "m2ts", "wmv", "webm", "mpg", "mpeg", "flv"
    )

    private val EXTRA_FOLDERS = setOf(
        "sample", "samples", "extras", "extra", "featurettes", "featurette", "trailers", "trailer",
        "bonus", "bonus features", "behind the scenes", "deleted scenes"
    )

    private val SAMPLE_NAME = Regex("""(?i)(?:^|[^a-z0-9])(?:sample|featurette)(?:[^a-z0-9]|$)""")
    private val SXXEYY = Regex("""(?i)(?<![a-z0-9])s(\d{1,2})[ ._-]?e(\d{1,3})(?!\d)""")
    // The nested lookbehind rejects a decimal/channel-layout prefix such as "5.1x264" or "2.0x265"
    // (a SINGLE digit that is itself not preceded by a digit, then '.' or ','), but accepts a year
    // prefix such as "2024.1x02" where the char before the separator ends a 4-digit year.
    private val NXMM = Regex("""(?i)(?<![a-z0-9])(?<!(?:^|\D)\d[.,])(\d{1,2})x(\d{1,3})(?![a-z0-9])""")
    // Season stated inside a file's own basename: "Season.1", "Series 2", bare "S01" token; never glued to letters.
    private val BASENAME_SEASON = Regex(
        """(?i)(?<![a-z0-9])(?:season|series|saison|staffel|s)[ ._-]?(\d{1,2})(?![a-z0-9])"""
    )
    private val EP_CONTINUATION = Regex("""(?i)^[ ._]?(?:(-)[ ]?e?|e)(\d{1,3})(?!\d)""")
    private val REPEATED_MARKER = Regex("""(?i)^[ ._]?-?[ ._]?(?:s\d{1,2}[ ._]?e\d{1,3}|\d{1,2}x\d{1,3})(?!\d)""")
    private val EPISODE_ONLY = Regex("""(?i)(?<![a-z0-9])(?:episode|ep|e)[ ._-]?(\d{1,3})(?!\d)""")
    private val LEADING_NUMBER = Regex("""^(\d{1,3})(?=[ ._-])""")
    private val SEASON_FOLDER = Regex(
        """(?i)(?<![a-z0-9])(?:season|series|saison|staffel|s)[ ._-]?(\d{1,2})(?!\d)"""
    )
    private const val MAX_RANGE_SPAN = 20

    /**
     * Returns the items that confidently belong to [season]/[episode]. Empty means "no confident
     * match": callers must fail the candidate instead of guessing.
     */
    fun <T> findMatches(items: List<T>, season: Int, episode: Int, path: (T) -> String): List<T> {
        val videos = items.filter { isVideo(path(it)) && !isExtra(path(it)) }
        val matches = videos.filter {
            val parsed = parse(path(it))
            parsed != null && parsed.season == season && episode in parsed.episodes
        }
        if (matches.isNotEmpty()) return matches
        // A torrent holding exactly one video is not an ambiguous pack: accept it when it carries no
        // episode marker at all, or a season-less marker (`Show.E03.mkv`, `Episode 03.mkv`) for this episode.
        // A conflicting explicit season / episode is never accepted.
        val single = videos.singleOrNull() ?: return emptyList()
        val parsed = parse(path(single)) ?: return listOf(single)
        return if (parsed.season == null && episode in parsed.episodes) listOf(single) else emptyList()
    }

    /** True when a lone returned file name is acceptable for [season]/[episode] (same rules as a one-file pool). */
    fun matchesSingleFile(name: String, season: Int, episode: Int): Boolean =
        findMatches(listOf(name), season, episode) { it }.isNotEmpty()

    internal fun isVideo(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS

    internal fun isExtra(path: String): Boolean {
        val segments = splitPath(path)
        if (segments.isEmpty()) return false
        val folders = segments.dropLast(1)
        if (folders.any { it.trim().lowercase() in EXTRA_FOLDERS }) return true
        return SAMPLE_NAME.containsMatchIn(segments.last())
    }

    /** Extracts season/episode(s) from a (possibly nested) file path; null if nothing identifies an episode. */
    internal fun parse(path: String): ParsedEpisode? {
        val segments = splitPath(path)
        if (segments.isEmpty()) return null
        val name = segments.last()
        val folders = segments.dropLast(1)

        SXXEYY.find(name)?.let { m ->
            val first = m.groupValues[2].toInt()
            return ParsedEpisode(
                season = m.groupValues[1].toInt(),
                episodes = continuation(name.substring(m.range.last + 1), first).episodes
            )
        }
        findNxM(name)?.let { (s, e) -> return ParsedEpisode(s, setOf(e)) }

        // The file's own marker always wins over anything in a parent folder (a pack folder such as
        // "Show.S01E01-E10" must never override "E03.mkv").
        // An explicit season in the basename ("Show.Season.1.E03") beats the folder season, so a conflicting
        // season is rejected instead of the file being treated as season-less.
        val folderSeason = seasonFromFolders(folders)
        val nameSeason = BASENAME_SEASON.find(name)?.groupValues?.get(1)?.toInt()
        EPISODE_ONLY.find(name)?.let { m ->
            return ParsedEpisode(nameSeason ?: folderSeason, setOf(m.groupValues[1].toInt()))
        }

        // No marker in the basename: accept a SINGLE-episode SxxEyy / NxM marker in a parent folder
        // (nearest first), e.g. "Show/S01E02/video.mkv". Multi-episode / range folders identify a pack,
        // not this file, so they are skipped (the file stays unmatched unless it is the only video).
        for (folder in folders.asReversed()) {
            SXXEYY.find(folder)?.let { m ->
                val cont = continuation(folder.substring(m.range.last + 1), m.groupValues[2].toInt())
                // A range-looking folder (even one wider than MAX_RANGE_SPAN, "S01E01-E24") is a pack, never one episode.
                if (cont.episodes.size == 1 && !cont.rangeLike) {
                    return ParsedEpisode(m.groupValues[1].toInt(), cont.episodes)
                }
            }
            // Two or more NxM markers ("Show.1x01-1x24") describe a pack, never a single episode.
            if (allNxM(folder).size == 1) {
                findNxM(folder)?.let { (s, e) -> return ParsedEpisode(s, setOf(e)) }
            }
        }

        if (folderSeason != null) {
            LEADING_NUMBER.find(name)?.let { m ->
                return ParsedEpisode(folderSeason, setOf(m.groupValues[1].toInt()))
            }
        }
        return null
    }

    /**
     * First plausible `NxM` marker (unpadded episodes allowed: 1x1).
     *
     * Resolutions (1920x1080, 720x480) never match: the `(?<![a-z0-9])` guard stops a 2-digit tail match.
     * Codec tokens (x264/x265 after a 1-2 digit prefix) and out-of-range numbers (season > 99, episode 0 or > 999)
     * are skipped. Aspect-ratio rule: 16x9, 4x3 and 21x9 are skipped ONLY in their bare, unpadded form
     * (single-digit episode part). A zero-padded episode such as "4x03" or "16x09" is a real episode marker
     * (aspect ratios are never padded), so `Show.4x03.mkv` is S04E03 while `Movie.4x3.mkv` is not an episode.
     */
    private fun findNxM(text: String): Pair<Int, Int>? = allNxM(text).firstOrNull()

    private fun allNxM(text: String): List<Pair<Int, Int>> = NXMM.findAll(text).mapNotNull { m ->
        val s = m.groupValues[1].toInt()
        val e = m.groupValues[2].toInt()
        when {
            s > 99 || e < 1 || e > 999 -> null
            m.groupValues[2].length == 1 &&
                ((s == 16 && e == 9) || (s == 4 && e == 3) || (s == 21 && e == 9)) -> null
            e == 264 || e == 265 -> null // x264 / x265 codec tokens
            else -> s to e
        }
    }.toList()

    private class Continuation(val episodes: Set<Int>, val rangeLike: Boolean)

    /**
     * Expands `E01E02` / `E01-E03` / `E01-03` after the first episode. [Continuation.rangeLike] is true when a
     * forward range was seen, even one too wide to expand (more than [MAX_RANGE_SPAN]): such a marker describes
     * a pack and must not be read as the single first episode.
     */
    private fun continuation(rest: String, first: Int): Continuation {
        val episodes = linkedSetOf(first)
        var rangeLike = false
        var last = first
        var remaining = rest
        while (true) {
            val m = EP_CONTINUATION.find(remaining) ?: break
            val isRange = m.groupValues[1].isNotEmpty()
            val n = m.groupValues[2].toInt()
            if (isRange) {
                if (n <= last) break
                val hasE = m.value.any { it == 'e' || it == 'E' }
                val next = remaining.getOrNull(m.range.last + 1)
                // "-720p" is a resolution, not a range: a bare number glued to a letter is not an episode.
                if (!hasE && next != null && next.isLetter()) break
                rangeLike = true
                if (n - last > MAX_RANGE_SPAN) break
                for (e in (last + 1)..n) episodes.add(e)
            } else {
                episodes.add(n)
            }
            last = n
            remaining = remaining.substring(m.range.last + 1)
        }
        // A repeated full marker ("-S01E24", "S01E24", "-1x24", "-S01.E24") after the first one is a pack.
        if (REPEATED_MARKER.containsMatchIn(remaining)) rangeLike = true
        return Continuation(episodes, rangeLike)
    }

    private fun seasonFromFolders(folders: List<String>): Int? {
        for (folder in folders.asReversed()) {
            val trimmed = folder.trim()
            if (trimmed.equals("specials", ignoreCase = true) || trimmed.equals("special", ignoreCase = true)) return 0
            SEASON_FOLDER.find(trimmed)?.let { return it.groupValues[1].toInt() }
        }
        return null
    }

    private fun splitPath(path: String): List<String> =
        path.replace('\\', '/').split('/').filter { it.isNotBlank() }
}
