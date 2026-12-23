package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.versions.Availability
import com.glassplayer.tv.hub.versions.AvailabilityResolver
import java.util.Locale

data class ParsedReleaseFilename(
    val title: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val resolution: String? = null,
    val hdrTag: String? = null,
    val audioTag: String? = null,
    val sourceTag: String? = null
)

private val VIDEO_EXT_REGEX = Regex(
    """\.(mkv|mp4|avi|mov|m4v|ts|m2ts|webm|wmv|iso|flv)$""",
    RegexOption.IGNORE_CASE
)
private val SE_REGEX = Regex("""(?i)(?:^|[\s(\[-])S(\d{1,2})\s*E(\d{1,3})(?=$|[\s)\]-]|E\d)""")
private val X_EP_REGEX = Regex("""(?i)(?:^|[\s(\[-])(\d{1,2})x(\d{2,3})(?=$|[\s)\]-])""")
private val SEASON_WORD_REGEX = Regex("""(?i)(?:^|[\s(\[-])Season\s+(\d{1,2})(?=$|[\s)\]-])""")
private val YEAR_REGEX = Regex("""(?:^|[\s(\[-])((?:19|20)\d{2})(?=$|[\s)\]-])""")

private val RES_2160_REGEX = Regex("""(?i)\b(2160p|4K|UHD)\b""")
private val RES_1080_REGEX = Regex("""(?i)\b1080[pi]\b""")
private val RES_720_REGEX = Regex("""(?i)\b720p\b""")
private val RES_480_REGEX = Regex("""(?i)\b(480p|576p|SD)\b""")

private val HDR10_REGEX = Regex("""(?i)\bHDR10?\b""")
private val DV_REGEX = Regex("""(?i)\b(DV|DoVi|Dolby[\s-]?Vision)\b""")

private val ATMOS_REGEX = Regex("""(?i)\bAtmos\b""")
private val TRUEHD_REGEX = Regex("""(?i)\bTrueHD\b""")
private val DTS_HD_MA_REGEX = Regex("""(?i)\bDTS[\s-]?HD[\s-]?MA\b""")
private val DTS_HD_REGEX = Regex("""(?i)\bDTS[\s-]?HD\b""")
private val DDP_REGEX = Regex("""(?i)\b(DDP(?:\s*5[.\s]?1)?|DD\+(?:\s*5[.\s]?1)?|E[\s-]?AC[\s-]?3)\b""")
private val DD51_REGEX = Regex("""(?i)\b(DD\s*5[.\s]?1|AC[\s-]?3)\b""")
private val DTS_REGEX = Regex("""(?i)\bDTS\b""")
private val AAC_REGEX = Regex("""(?i)\bAAC\b""")
private val FLAC_REGEX = Regex("""(?i)\bFLAC\b""")

private val REMUX_SRC_REGEX = Regex("""(?i)\bREMUX\b""")
private val BLURAY_SRC_REGEX = Regex("""(?i)\b(Blu[\s-]?Ray|BDRip|BRRip)\b""")
private val WEBDL_SRC_REGEX = Regex("""(?i)\bWEB[\s-]?DL\b""")
private val WEBRIP_SRC_REGEX = Regex("""(?i)\bWEBRip\b""")
private val HDTV_SRC_REGEX = Regex("""(?i)\bHDTV\b""")
private val DVDRIP_SRC_REGEX = Regex("""(?i)\bDVDRip\b""")

private val TECH_BOUNDARY_REGEX = Regex(
    """(?i)(?:^|[\s(\[-])(2160p|1080[pi]|720p|480p|576p|4K|UHD|REMUX|Blu[\s-]?Ray|BDRip|BRRip|WEB[\s-]?DL|WEBRip|HDTV|DVDRip|HDR10\+|HDR10Plus|HDR10|HDR|DoVi|DV|Dolby|x265|x264|H[\s-]?265|H[\s-]?264|HEVC|AVC|AV1|10bit|TrueHD|Atmos|DTS|DDP|EAC3|AC3|AAC|FLAC|PROPER|REPACK|EXTENDED|UNRATED|IMAX|COMPLETE)\b"""
)
private val MULTI_WHITESPACE_REGEX = Regex("""\s+""")

/**
 * Pure-Kotlin release filename parser for Real-Debrid Cloud & season-pack filenames.
 *
 * Examples:
 * - `2001.A.Space.Odyssey.1968.2160p.UHD.BluRay.mkv` -> title `"2001 A Space Odyssey"`, year `1968`, resolution `"2160p"`, source `"BluRay"`
 * - `1917.2019.2160p.HDR10+.mkv` -> title `"1917"`, year `2019`, resolution `"2160p"`, hdrTag `"HDR10+"`
 * - `Severance.S02E05.2160p.WEB-DL.DDP5.1.Atmos.mkv` -> title `"Severance"`, season `2`, episode `5`, resolution `"2160p"`, source `"WEB-DL"`, audio `"DDP5.1 Atmos"`
 */
fun parseReleaseFilename(raw: String): ParsedReleaseFilename {
    val base = raw.trim()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(VIDEO_EXT_REGEX, "")
    if (base.isBlank()) return ParsedReleaseFilename(title = raw.trim())

    // Preserve decimal in DDP5.1 / DD5.1 / 7.1 / 5.1 before replacing dots with spaces
    val protectedDots = base.replace(Regex("""(?i)(DDP|DD|AC3|EAC3|H|x)(\d)\.(\d)"""), "$1$2_$3")
        .replace(Regex("""\b([57])\.1\b"""), "$1_1")
    val spaced = protectedDots
        .replace('.', ' ')
        .replace(Regex("""_(?!\d\b)"""), " ")
        .replace(Regex("""(?<=\d)_(?=\d)"""), ".")
        .replace('_', ' ')
        .replace(MULTI_WHITESPACE_REGEX, " ")
        .trim()

    var season: Int? = null
    var episode: Int? = null
    var cutIndex = spaced.length

    val seMatch = SE_REGEX.find(spaced)
    val xMatch = if (seMatch == null) X_EP_REGEX.find(spaced) else null
    val seasonWordMatch = if (seMatch == null && xMatch == null) SEASON_WORD_REGEX.find(spaced) else null

    when {
        seMatch != null -> {
            season = seMatch.groupValues[1].toIntOrNull()
            episode = seMatch.groupValues[2].toIntOrNull()
            cutIndex = minOf(cutIndex, seMatch.range.first)
        }
        xMatch != null -> {
            season = xMatch.groupValues[1].toIntOrNull()
            episode = xMatch.groupValues[2].toIntOrNull()
            cutIndex = minOf(cutIndex, xMatch.range.first)
        }
        seasonWordMatch != null -> {
            season = seasonWordMatch.groupValues[1].toIntOrNull()
            cutIndex = minOf(cutIndex, seasonWordMatch.range.first)
        }
    }

    // Pick the LAST 4-digit release year (1900..2035) that is NOT at index 0
    // so titles starting with a year (e.g. "2001 A Space Odyssey 1968", "1917 2019") keep the title intact.
    val yearMatches = YEAR_REGEX.findAll(spaced)
        .filter { match ->
            val group = match.groups[1] ?: return@filter false
            val yr = group.value.toIntOrNull() ?: return@filter false
            group.range.first > 0 && yr in 1900..2035
        }
        .toList()
    val chosenYearMatch = yearMatches.lastOrNull()
    val year = chosenYearMatch?.groupValues?.get(1)?.toIntOrNull()
    if (chosenYearMatch != null) {
        cutIndex = minOf(cutIndex, chosenYearMatch.range.first)
    }

    val techMatch = TECH_BOUNDARY_REGEX.find(spaced)
    if (techMatch != null) {
        cutIndex = minOf(cutIndex, techMatch.range.first)
    }

    val resolution = when {
        RES_2160_REGEX.containsMatchIn(spaced) -> "2160p"
        RES_1080_REGEX.containsMatchIn(spaced) -> "1080p"
        RES_720_REGEX.containsMatchIn(spaced) -> "720p"
        RES_480_REGEX.containsMatchIn(spaced) -> "480p"
        else -> null
    }

    val hasHdr10Plus = com.glassplayer.tv.isHdr10PlusText(spaced)
    val hasHdr10 = HDR10_REGEX.containsMatchIn(spaced)
    val hasDv = DV_REGEX.containsMatchIn(spaced)
    val hdrTag = when {
        hasHdr10Plus -> "HDR10+"
        hasDv && hasHdr10 -> "HDR+DV"
        hasDv -> "DV"
        hasHdr10 -> "HDR10"
        else -> null
    }

    val hasAtmos = ATMOS_REGEX.containsMatchIn(spaced)
    val audioTag = when {
        TRUEHD_REGEX.containsMatchIn(spaced) -> if (hasAtmos) "TrueHD Atmos" else "TrueHD"
        DTS_HD_MA_REGEX.containsMatchIn(spaced) -> "DTS-HD MA"
        DTS_HD_REGEX.containsMatchIn(spaced) -> "DTS-HD"
        DDP_REGEX.containsMatchIn(spaced) -> if (hasAtmos) "DDP5.1 Atmos" else "DDP5.1"
        hasAtmos -> "Atmos"
        DD51_REGEX.containsMatchIn(spaced) -> "DD5.1"
        DTS_REGEX.containsMatchIn(spaced) -> "DTS"
        FLAC_REGEX.containsMatchIn(spaced) -> "FLAC"
        AAC_REGEX.containsMatchIn(spaced) -> "AAC"
        else -> null
    }

    val sourceTag = when {
        REMUX_SRC_REGEX.containsMatchIn(spaced) -> "REMUX"
        BLURAY_SRC_REGEX.containsMatchIn(spaced) -> "BluRay"
        WEBDL_SRC_REGEX.containsMatchIn(spaced) -> "WEB-DL"
        WEBRIP_SRC_REGEX.containsMatchIn(spaced) -> "WEBRip"
        HDTV_SRC_REGEX.containsMatchIn(spaced) -> "HDTV"
        DVDRIP_SRC_REGEX.containsMatchIn(spaced) -> "DVDRip"
        else -> null
    }

    val rawTitle = spaced.substring(0, cutIndex.coerceIn(0, spaced.length))
        .trim()
        .trimEnd('-', '(', '[', ':', ' ')
        .trim()

    val cleanTitle = rawTitle.ifBlank { spaced }

    return ParsedReleaseFilename(
        title = cleanTitle,
        year = year,
        season = season,
        episode = episode,
        resolution = resolution,
        hdrTag = hdrTag,
        audioTag = audioTag,
        sourceTag = sourceTag
    )
}

/**
 * Formats a human-readable, zero-jargon 2-line headline for stream cards:
 * - `first`  (primary):   e.g. `"4K HDR10+ · Instant · Best for Samsung"`
 * - `second` (secondary): e.g. `"24.5 GB · Atmos · Torrentio"`
 */
fun formatStreamHeadline(
    ranked: RankedStream,
    tvSupportsDv: Boolean,
    caps: DeviceCaps = DeviceCaps.current
): Pair<String, String> {
    val stream = ranked.stream
    val resLabel = when (stream.resolution?.lowercase()) {
        "2160p", "4k" -> "4K"
        "1080p" -> "1080p"
        "720p" -> "720p"
        "480p", "sd" -> "SD"
        else -> null
    }

    val hdrRaw = stream.hdrTag?.uppercase()
    val hdrLabel = when (hdrRaw) {
        "HDR10+" -> "HDR10+"
        "HDR+DV", "HDR10+DV", "DV+HDR" -> if (tvSupportsDv) "DV + HDR" else "HDR10"
        "HDR10" -> "HDR10"
        "DV" -> if (tvSupportsDv) "Dolby Vision" else "DV Only"
        else -> null
    }

    val sizeLabel = stream.sizeBytes?.takeIf { it > 0L }?.let { bytes ->
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) String.format(Locale.US, "%.1f GB", gb)
        else String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    }
    val audioLabel = stream.audioTag?.takeIf { it.isNotBlank() }?.let { raw ->
        when {
            raw.contains("Atmos", ignoreCase = true) -> "Dolby Atmos"
            raw.contains("TrueHD", ignoreCase = true) || raw.contains("DTS-HD", ignoreCase = true) -> "Lossless Surround"
            raw.contains("DDP", ignoreCase = true) || raw.contains("EAC3", ignoreCase = true) ||
                raw.contains("DTS", ignoreCase = true) || raw.contains("5.1") || raw.contains("7.1") -> "Surround Sound"
            else -> raw
        }
    }
    val sourceLabel = stream.source.takeIf { it.isNotBlank() }

    val secondary = listOfNotNull(sizeLabel, audioLabel, sourceLabel)
        .joinToString(" · ")
        .ifBlank { stream.filename ?: stream.title.lineSequence().firstOrNull().orEmpty() }

    if (ranked.isCam) {
        val camPrimary = listOfNotNull("⚠ CAM / Low Quality", resLabel).joinToString(" · ")
        return camPrimary to secondary
    }

    val qualityPrefix = listOfNotNull(resLabel, hdrLabel).joinToString(" ").ifBlank { "HD" }
    // Same resolver as every availability badge: a high score alone never means "Instant" (UNKNOWN claims nothing).
    val speedLabel = when (AvailabilityResolver.resolve(stream)) {
        Availability.NEEDS_DOWNLOAD -> "Caching"
        Availability.READY -> "Instant"
        Availability.UNKNOWN -> null
    }

    // A copy bigger than the panel is never "best"; maxHeight 0 = unknown.
    val tooTall = resLabel == "4K" && caps.maxHeight in 1 until 2160
    val compatibilityNote = when {
        !tooTall && !tvSupportsDv && hdrRaw == "HDR10+" && caps.supportsHdr10Plus -> "Best for this TV"
        !tvSupportsDv && hdrRaw == "DV" -> "May show tint on this TV"
        !tooTall && tvSupportsDv && (hdrRaw == "DV" || hdrRaw == "HDR+DV" || hdrRaw == "HDR10+DV" || hdrRaw == "DV+HDR") -> "Best for this TV"
        ranked.score >= 100 -> "Top Pick"
        else -> null
    }

    val primary = listOfNotNull(qualityPrefix, speedLabel, compatibilityNote).joinToString(" · ")

    return primary to secondary
}

private val NON_ALNUM_REGEX = Regex("""[^a-z0-9\s]""")
private val LEADING_ARTICLE_REGEX = Regex("""^(the|a|an)\s+""")
private val FAILED_TORRENT_STATUSES = setOf("error", "dead", "virus", "magnet_error")

/** The one answer to "has this cloud order failed for good?". */
internal fun isFailedTorrentStatus(status: String): Boolean = status.lowercase(Locale.US) in FAILED_TORRENT_STATUSES

/**
 * Normalizes a movie/show title for resilient matching against Real-Debrid torrent filenames.
 */
fun normalizeTitleForCloudMatch(raw: String): String {
    val lowered = raw.lowercase(Locale.US)
        .replace('&', ' ')
        .replace(NON_ALNUM_REGEX, " ")
        .replace(MULTI_WHITESPACE_REGEX, " ")
        .trim()
    return lowered.replace(LEADING_ARTICLE_REGEX, "").trim()
}

/**
 * Matches a list of TMDB [MediaItemMeta] titles against the user's Real-Debrid cloud torrents.
 * Returns the set of `"${item.mediaType}:${item.tmdbId}"` keys present in RD Cloud.
 */
fun matchMediaItemsInCloud(
    items: List<MediaItemMeta>,
    torrents: List<RdTorrent>
): Set<String> {
    if (items.isEmpty() || torrents.isEmpty()) return emptySet()

    val parsedTorrents = torrents
        .filter { it.status.lowercase(Locale.US) !in FAILED_TORRENT_STATUSES && it.filename.isNotBlank() }
        .map { torrent ->
            val parsed = parseReleaseFilename(torrent.filename)
            val normTitle = normalizeTitleForCloudMatch(parsed.title)
            val normRaw = normalizeTitleForCloudMatch(torrent.filename)
            Triple(normTitle, parsed.year, normRaw)
        }
        .filter { it.first.isNotEmpty() }

    if (parsedTorrents.isEmpty()) return emptySet()

    val matched = LinkedHashSet<String>()
    for (item in items) {
        val normItem = normalizeTitleForCloudMatch(item.title)
        if (normItem.isEmpty()) continue
        val normSubtitle = item.title.substringAfter(':', "")
            .takeIf { it.isNotBlank() }
            ?.let { normalizeTitleForCloudMatch(it) }
            ?.takeIf { it.length >= 6 }

        val hit = parsedTorrents.any { (normTorrent, torrentYear, normRaw) ->
            val yearCompatible = item.year == null || torrentYear == null ||
                kotlin.math.abs(item.year!! - torrentYear) <= 1
            val yearConfirmed = item.year != null && torrentYear != null &&
                kotlin.math.abs(item.year!! - torrentYear) <= 1

            when {
                // 1. Exact normalized title match with compatible year
                normTorrent == normItem && yearCompatible -> true
                // 2. Subtitle or substring match backed by confirmed release year (e.g. "Fellowship of the Ring 2001")
                yearConfirmed && (
                    (normItem.length >= 6 && normTorrent.contains(normItem)) ||
                        (normTorrent.length >= 6 && normItem.contains(normTorrent)) ||
                        (normSubtitle != null && (normTorrent.contains(normSubtitle) || normRaw.contains(normSubtitle)))
                    ) -> true
                // 3. Full title contained inside a longer torrent filename when torrent lacks a parsed year
                torrentYear == null && normItem.length >= 10 &&
                    (normTorrent.contains(normItem) || normRaw.contains(normItem)) -> true
                else -> false
            }
        }
        if (hit) {
            matched += "${item.mediaType}:${item.tmdbId}"
        }
    }
    return matched
}

/**
 * Picks the best TMDB search candidate for a Debrid Cloud torrent filename so cloud playback
 * gets the clean official title, artwork, auto-subtitles, and Continue Watching resume tracking.
 */
fun selectBestCloudTmdbMatch(
    parsed: ParsedReleaseFilename,
    candidates: List<MediaItemMeta>
): MediaItemMeta? {
    if (candidates.isEmpty()) return null
    val expectsTv = parsed.season != null || parsed.episode != null
    val normQuery = normalizeTitleForCloudMatch(parsed.title)

    return candidates.withIndex().maxByOrNull { (idx, item) ->
        var score = (20 - idx).coerceAtLeast(0)
        val typeMatches = if (expectsTv) item.isTv else item.isMovie
        if (typeMatches) score += 50 else score -= 25

        if (parsed.year != null && item.year != null) {
            val diff = kotlin.math.abs(parsed.year - item.year!!)
            score += when {
                diff == 0 -> 40
                diff == 1 -> 20
                diff >= 3 -> -35
                else -> 0
            }
        }

        if (normQuery.isNotEmpty()) {
            val normItem = normalizeTitleForCloudMatch(item.title)
            if (normItem == normQuery) {
                score += 35
            } else if (normItem.isNotEmpty() && (normItem.contains(normQuery) || normQuery.contains(normItem))) {
                score += 15
            }
        }
        score
    }?.value
}

/**
 * Finds the highest-quality already-downloaded ("Ready") Debrid Cloud torrent matching [meta]
 * so `Play` can fall back cleanly to the user's own Cloud library whenever addons return no
 * cached streams.
 */
fun findReadyCloudTorrentForMedia(
    meta: MediaItemMeta,
    torrents: List<RdTorrent>,
    season: Int? = null,
    episode: Int? = null
): RdTorrent? = findReadyCloudTorrentCandidates(meta, torrents, season, episode).firstOrNull()

/**
 * All ready Cloud torrents that plausibly match [meta] (and the filename-level season/episode), best
 * (largest) first. A pack passes the filename check without proving it holds the requested episode, so
 * TV callers must still verify with [selectCloudLinkForRequest] before unrestricting anything.
 */
fun findReadyCloudTorrentCandidates(
    meta: MediaItemMeta,
    torrents: List<RdTorrent>,
    season: Int? = null,
    episode: Int? = null
): List<RdTorrent> {
    val readyTorrents = torrents.filter {
        it.status.equals("downloaded", ignoreCase = true) && it.links.isNotEmpty()
    }
    if (readyTorrents.isEmpty()) return emptyList()

    val key = "${meta.mediaType}:${meta.tmdbId}"
    return readyTorrents
        .filter { torrent ->
            if (key !in matchMediaItemsInCloud(listOf(meta), listOf(torrent))) return@filter false
            if (meta.isTv && season != null) {
                val parsed = parseReleaseFilename(torrent.filename)
                val seasonMatches = parsed.season == null || parsed.season == season
                val episodeMatches = episode == null || parsed.episode == null || parsed.episode == episode
                seasonMatches && episodeMatches
            } else {
                true
            }
        }
        .sortedByDescending { it.bytes }
}

/**
 * Picks the hoster link of a ready Cloud torrent for the request.
 *  - Movie / non-episode request: the first link (unchanged behaviour).
 *  - TV episode request: ONLY the link of the file that [EpisodeFileMatcher] verifies for
 *    [season]/[episode]; never `links.first()`. Returns null when the pack cannot be verified
 *    (no file list, no matching file, or links that cannot be mapped to files).
 *
 * File ↔ link mapping: [RdTorrentFile.linkIndex] when present, otherwise the position among the
 * `selected` files (the Real-Debrid convention), which is only trusted when it is one link per selected file.
 */
fun selectCloudLinkForRequest(
    files: List<RdTorrentFile>,
    links: List<String>,
    season: Int?,
    episode: Int?
): String? {
    if (!EpisodeFileMatcher.isEpisodeRequest(season, episode)) return links.firstOrNull()
    if (files.isEmpty() || links.isEmpty() || season == null || episode == null) return null
    val matches = EpisodeFileMatcher.findMatches(files, season, episode) { it.path }
    val file = matches.firstOrNull() ?: return null
    val idx = file.linkIndex ?: run {
        val selected = files.filter { it.selected }
        if (selected.size != links.size) return null
        selected.indexOf(file).takeIf { it >= 0 } ?: return null
    }
    return links.getOrNull(idx)
}
