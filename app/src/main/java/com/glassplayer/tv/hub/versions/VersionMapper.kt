package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.ui.rankedSourceId
import com.glassplayer.tv.isHdr10PlusText

/**
 * Maps the existing stream models (hub [RankedStream] and in-player [SwitchableSource]) onto [VersionItem].
 * Reuses StreamRanker (audio tier, REMUX/WEB regexes, cam flag) and [AvailabilityResolver]; the only parsing
 * added here is what StreamRanker does not expose (HDR family, lossless, 7.1, Arabic audio/subs).
 */
object VersionMapper {
    private val RES_4K = Regex("(?i)\\b(2160p|4k|uhd)\\b")
    private val RES_1080 = Regex("(?i)\\b(1080p|1440p)\\b")
    private val RES_720 = Regex("(?i)\\b720p\\b")
    private val RES_SD = Regex("(?i)\\b(480p|576p|sd)\\b")
    private val DV_REGEX = Regex("(?i)(?<![a-z])(dv|dovi|dolby[.\\s_-]?vision)(?![a-z])")
    private val HDR10_REGEX = Regex("(?i)(?<![a-z])hdr(?:10)?(?![a-z0-9+])")
    private val LOSSLESS_REGEX = Regex(
        "(?i)(?<![a-z])(truehd|dts[.\\s_-]?hd[.\\s_-]?ma|dts[:.\\s_-]?x|flac|lpcm)(?![a-z])"
    )
    private val SEVEN_ONE_REGEX = Regex("(?<![0-9])7\\.1(?![0-9])")
    private val ARABIC_TOKEN_REGEX = Regex("(?i)\\b(ara|arabic)\\b")
    private val ARABIC_SUBS_REGEX = Regex(
        "(?i)(?:\\b(?:ara|arabic)[.\\s_-]*subs?\\b|\\bsubs?[.\\s_-]*(?:ara|arabic)\\b)"
    )
    private val SIZE_REGEX = Regex("(?i)([0-9]+(?:[.,][0-9]+)?)\\s*(TB|GB|MB)")

    fun resolutionOf(resolution: String?, text: String): ResolutionTier {
        when (resolution?.trim()?.lowercase()) {
            "2160p", "4k" -> return ResolutionTier.UHD_4K
            "1440p", "1080p" -> return ResolutionTier.FHD
            "720p" -> return ResolutionTier.HD
            "576p", "480p", "sd" -> return ResolutionTier.SD
        }
        return when {
            RES_4K.containsMatchIn(text) -> ResolutionTier.UHD_4K
            RES_1080.containsMatchIn(text) -> ResolutionTier.FHD
            RES_720.containsMatchIn(text) -> ResolutionTier.HD
            RES_SD.containsMatchIn(text) -> ResolutionTier.SD
            else -> ResolutionTier.UNKNOWN
        }
    }

    /** (family, hasHdr10Base). A hybrid DV release carries an HDR10 base layer a non-DV HDR TV can show. */
    fun hdrOf(hdrTag: String?, text: String): Pair<HdrType, Boolean> {
        // "DV.HDR10+" is a hybrid too: HDR10+ carries an HDR10 base, so it must not read as DV-without-fallback (purple/green).
        val titleHasHdr10 = HDR10_REGEX.containsMatchIn(text) || isHdr10PlusText(text)
        when (hdrTag?.trim()?.uppercase()) {
            "HDR10+" -> return HdrType.HDR10_PLUS to true
            "HDR+DV", "HDR10+DV", "DV+HDR" -> return HdrType.DV to true
            "HDR10", "HDR" -> return HdrType.HDR10 to true
            "DV" -> return HdrType.DV to titleHasHdr10
        }
        return when {
            DV_REGEX.containsMatchIn(text) -> HdrType.DV to titleHasHdr10
            isHdr10PlusText(text) -> HdrType.HDR10_PLUS to true
            titleHasHdr10 -> HdrType.HDR10 to true
            else -> HdrType.SDR to false
        }
    }

    fun audioClassOf(stream: ScraperStream): AudioClass = when (StreamRanker.audioTierScore(stream)) {
        4 -> AudioClass.CINEMA
        3, 2 -> AudioClass.SURROUND
        else -> AudioClass.STEREO
    }

    private fun isArabicLang(raw: String): Boolean {
        val l = raw.trim().lowercase()
        return l == "ar" || l == "ara" || l.startsWith("arab")
    }

    /** Core mapping shared by the hub and in-player entry points. */
    private fun build(
        id: String,
        stream: ScraperStream,
        availability: Availability,
        rankScore: Int,
        isCam: Boolean,
        caps: VersionDisplayCaps,
        runtimeMin: Int?,
        preferArabic: Boolean
    ): VersionItem {
        val text = "${stream.title} ${stream.filename.orEmpty()} ${stream.bingeGroup.orEmpty()}"
        val audioText = listOfNotNull(stream.audioTag, stream.title, stream.filename).joinToString(" ")
        val (hdr, hdr10Base) = hdrOf(stream.hdrTag, text)
        val source = when {
            StreamRanker.REMUX_REGEX.containsMatchIn(text) -> SourceType.REMUX
            StreamRanker.WEBDL_REGEX.containsMatchIn(text) -> SourceType.WEB
            else -> SourceType.OTHER
        }
        val arabicSubs = ARABIC_SUBS_REGEX.containsMatchIn(text)
        val arabicAudio = stream.languages.any { isArabicLang(it) } ||
            (ARABIC_TOKEN_REGEX.containsMatchIn(text) && !arabicSubs)
        val raw = VersionItem(
            id = id,
            resolution = resolutionOf(stream.resolution, text),
            source = source,
            hdr = hdr,
            audio = audioClassOf(stream),
            sizeBytes = stream.sizeBytes?.takeIf { it > 0L },
            availability = availability,
            rawFilename = (stream.filename?.takeIf { it.isNotBlank() } ?: stream.title).replace('\n', ' ').trim(),
            hdr10Fallback = hdr10Base,
            lossless = LOSSLESS_REGEX.containsMatchIn(audioText),
            sevenOne = SEVEN_ONE_REGEX.containsMatchIn(audioText),
            hasArabicAudio = arabicAudio,
            hasArabicSubs = arabicSubs,
            sources = stream.seeders ?: 0,
            rankScore = rankScore,
            isCam = isCam
        )
        return VersionScores.applyTo(raw, caps, runtimeMin, preferArabic)
    }

    fun fromRanked(
        ranked: RankedStream,
        caps: VersionDisplayCaps,
        runtimeMin: Int? = null,
        preferArabic: Boolean = false
    ): VersionItem = build(
        id = rankedSourceId(ranked),
        stream = ranked.stream,
        availability = AvailabilityResolver.resolve(ranked.stream),
        rankScore = ranked.score,
        isCam = ranked.isCam,
        caps = caps,
        runtimeMin = runtimeMin,
        preferArabic = preferArabic
    )

    fun fromRankedList(
        list: List<RankedStream>,
        caps: VersionDisplayCaps,
        runtimeMin: Int? = null,
        preferArabic: Boolean = false
    ): List<VersionItem> = list.map { fromRanked(it, caps, runtimeMin, preferArabic) }

    /** Size in bytes from a display badge such as "68.2 GB"; approximate (badge rounding), null when absent. */
    fun parseSizeBadge(badge: String): Long? {
        val m = SIZE_REGEX.find(badge) ?: return null
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val unit = when (m.groupValues[2].uppercase()) {
            "TB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
            "GB" -> VersionItem.BYTES_PER_GB
            else -> 1024.0 * 1024.0
        }
        return (n * unit).toLong().takeIf { it > 0L }
    }

    /** In-player source -> item. [SwitchableSource.id] is kept as the item id so a pick maps back to the source. */
    fun fromSwitchable(
        src: SwitchableSource,
        caps: VersionDisplayCaps,
        runtimeMin: Int? = null,
        preferArabic: Boolean = false
    ): VersionItem {
        val real = src.stream
        if (real != null) {
            // Same inputs and same code path as the Detail page, so a copy reads identically in both places.
            val availability = if (src.isLocal) Availability.READY else AvailabilityResolver.resolve(real)
            return build(src.id, real, availability, src.rankScore, src.isCam, caps, src.runtimeMin ?: runtimeMin, preferArabic)
        }
        val parts = src.qualityBadge.trim().split(Regex("\\s+"), limit = 2)
        val synthetic = ScraperStream(
            infoHash = "",
            title = src.label,
            sizeBytes = parseSizeBadge(src.sizeBadge),
            resolution = parts.firstOrNull()?.lowercase(),
            hdrTag = parts.getOrNull(1),
            audioTag = src.audioBadge.takeIf { it.isNotBlank() }
        )
        val availability = if (src.qualityBadge.equals("LAN", ignoreCase = true)) {
            Availability.READY
        } else {
            AvailabilityResolver.resolve(synthetic)
        }
        return build(src.id, synthetic, availability, 0, false, caps, runtimeMin, preferArabic)
    }
}
