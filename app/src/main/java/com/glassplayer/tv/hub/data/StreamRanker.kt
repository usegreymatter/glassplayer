package com.glassplayer.tv.hub.data

/**
 * Ranks Stremio-protocol streams specifically for Samsung 4K HDR10+ TVs.
 *
 * Core weights:
 * - HDR10+              : +40
 * - HDR10 / HDR+DV      : +30
 * - DV Only (no HDR10)  : -100 (Samsung TVs lack Dolby Vision; DV-only streams show purple/green tint)
 * - Russian-first/Cyrillic : -60
 * - 4K (2160p)          : +50
 * - English             : +30
 */
object StreamRanker {

    const val BONUS_HDR10_PLUS = 40
    const val BONUS_HDR10_OR_HYBRID = 30
    const val PENALTY_DV_ONLY = -100
    const val PENALTY_RUSSIAN_FIRST = -60
    const val BONUS_4K = 50
    const val BONUS_1080P = 25
    const val BONUS_720P = 5
    const val PENALTY_SD = -20
    const val BONUS_ENGLISH = 30
    const val BONUS_PREFERRED_AUDIO = 30
    const val PENALTY_FOREIGN_DUB_ONLY = -120
    const val PENALTY_CAM_TS = -250
    const val PENALTY_SAMPLE = -300
    const val PENALTY_UPSCALE = -30
    const val PENALTY_STARVED_4K = -35
    const val BONUS_BALANCED_CINEMA = 12
    const val PENALTY_STEREO_ONLY_4K = -10
    const val PENALTY_FOREIGN_TRACKER = -60
    const val PENALTY_FULL_DISC = -25
    private const val MIN_REAL_4K_BYTES = 1_200_000_000L

    private val CYRILLIC_REGEX = Regex("[\\u0400-\\u04FF]")
    private val CJK_REGEX = Regex("[\\u4E00-\\u9FFF]")
    private val RUSSIAN_TRACKER_REGEX = Regex(
        "(?i)(?:^|[^A-Za-z0-9])(NNMClub|Rutracker|Kinozal|Rutor|LostFilm|HDRezka|BlueBird|Korsar|MVO|D\\.MVO)(?:$|[^A-Za-z0-9])"
    )
    private val SAMPLE_REGEX = Regex("(?i)(?:^|[.\\s_\\-/])(sample|trailer)(?:$|[.\\s_\\-])")
    private val UPSCALE_REGEX = Regex("(?i)\\b(upscale|upscaled|ai[.\\s_-]?upscale)\\b")
    private val FULL_DISC_REGEX = Regex("(?i)\\b(COMPLETE[.\\s_-]?UHD[.\\s_-]?BLURAY|BDMV|ISO)\\b")
    private val HEVC_REGEX = Regex("(?i)\\b(HEVC|H\\.?265|x265|AV1|10bit|10-bit)\\b")
    private val H264_REGEX = Regex("(?i)\\b(H\\.?264|x264|AVC)\\b")
    private val BLURAY_REGEX = Regex("(?i)\\b(Blu-?Ray|UHD[.\\s_-]?Blu-?Ray|BDRip)\\b")
    private val WEBDL_REGEX = Regex("(?i)\\b(WEB-?DL|WEBRip)\\b")
    private val IMAX_OR_EXTENDED_REGEX = Regex("(?i)\\b(IMAX|EXTENDED)\\b")
    private val MULTI_DUAL_REGEX = Regex(
        "\\b(MULTI|DUAL[.\\s_-]?AUDIO|DUAL)\\b",
        RegexOption.IGNORE_CASE
    )
    private val ENGLISH_TAG_REGEX = Regex(
        "\\b(ENG|ENGLISH)\\b",
        RegexOption.IGNORE_CASE
    )
    private val FOREIGN_DUB_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("\\b(RUS|RUSSIAN|DUB\\.RUS|MVO|AVO|DVO)\\b", RegexOption.IGNORE_CASE) to "ru",
        Regex("\\b(ITA|ITALIAN)\\b", RegexOption.IGNORE_CASE) to "it",
        Regex("\\b(FRE|FRENCH|TRUEFRENCH|VFF|VFQ|VOSTFR)\\b", RegexOption.IGNORE_CASE) to "fr",
        Regex("\\b(GER|GERMAN|DEUTSCH)\\b", RegexOption.IGNORE_CASE) to "de",
        Regex("\\b(SPA|SPANISH|LATINO|CASTELLANO)\\b", RegexOption.IGNORE_CASE) to "es",
        Regex("\\b(HIN|HINDI)\\b", RegexOption.IGNORE_CASE) to "hi",
        Regex("\\b(POL|POLISH)\\b", RegexOption.IGNORE_CASE) to "pl",
        Regex("\\b(TUR|TURKISH)\\b", RegexOption.IGNORE_CASE) to "tr",
        Regex("\\b(POR|PORTUGUESE|DUBLADO)\\b", RegexOption.IGNORE_CASE) to "pt",
        Regex("\\b(ARA|ARABIC)\\b", RegexOption.IGNORE_CASE) to "ar",
        Regex("\\b(JPN|JAPANESE)\\b", RegexOption.IGNORE_CASE) to "ja",
        Regex("\\b(KOR|KOREAN)\\b", RegexOption.IGNORE_CASE) to "ko"
    )
    private val CAM_REGEX = Regex(
        "\\b(cam|hdcam|camrip|ts|telesync|hdts|tc|telecine|screener|dvdscr|scr|workprint|r5|hqcam)\\b",
        RegexOption.IGNORE_CASE
    )
    private val REMUX_REGEX = Regex("(?i)(?:^|[^A-Za-z0-9])(REMUX|BDRemux|BluRay[.\\s_-]?REMUX)(?:$|[^A-Za-z0-9])")

    fun isLowQualityCam(raw: String): Boolean {
        if (raw.isBlank()) return false
        return CAM_REGEX.containsMatchIn(raw.replace('_', ' '))
    }

    fun rank(
        streams: List<ScraperStream>,
        tvSupportsDolbyVision: Boolean = false,
        hideCamStreams: Boolean = false,
        preferredAudioLang: String = "en"
    ): List<RankedStream> {
        return streams
            .map {
                scoreStream(
                    it,
                    tvSupportsDolbyVision = tvSupportsDolbyVision,
                    preferredAudioLang = preferredAudioLang
                )
            }
            .let { list -> if (hideCamStreams) list.filterNot { it.isCam } else list }
            .sortedWith(
                compareByDescending<RankedStream> { it.score }
                    .thenByDescending { resolutionOrdinal(it.stream.resolution) }
                    .thenByDescending { it.stream.sizeBytes ?: 0L }
                    .thenByDescending { it.stream.seeders ?: 0 }
                    .thenBy { it.stream.infoHash }
                    .thenBy { it.stream.directUrl.orEmpty() }
                    .thenBy { it.stream.title }
            )
    }

    fun scoreStream(
        stream: ScraperStream,
        tvSupportsDolbyVision: Boolean = false,
        preferredAudioLang: String = "en"
    ): RankedStream {
        var score = 0
        val badges = mutableListOf<String>()
        val reasons = mutableListOf<String>()

        // 1. Resolution
        val resLower = stream.resolution?.lowercase()
        when (resLower) {
            "2160p", "4k" -> {
                score += BONUS_4K
                badges += "4K"
                reasons += "4K (+$BONUS_4K)"
            }
            "1080p" -> {
                score += BONUS_1080P
                badges += "1080p"
                reasons += "1080p (+$BONUS_1080P)"
            }
            "720p" -> {
                score += BONUS_720P
                badges += "720p"
                reasons += "720p (+$BONUS_720P)"
            }
            "480p", "sd" -> {
                score += PENALTY_SD
                badges += "SD"
                reasons += "SD ($PENALTY_SD)"
            }
        }

        // 2. HDR / Dolby Vision compatibility for Samsung TVs
        when (stream.hdrTag?.uppercase()) {
            "HDR10+" -> {
                score += BONUS_HDR10_PLUS
                badges += "HDR10+"
                reasons += "HDR10+ (+$BONUS_HDR10_PLUS)"
            }
            "HDR+DV", "HDR10+DV", "DV+HDR", "HDR10" -> {
                score += BONUS_HDR10_OR_HYBRID
                badges += if (stream.hdrTag.equals("HDR10", ignoreCase = true)) "HDR10" else "HDR+DV"
                reasons += "${stream.hdrTag} (+$BONUS_HDR10_OR_HYBRID)"
            }
            "DV" -> {
                if (tvSupportsDolbyVision) {
                    score += BONUS_HDR10_OR_HYBRID
                    badges += "DV"
                    reasons += "Dolby Vision (+$BONUS_HDR10_OR_HYBRID)"
                } else {
                    score += PENALTY_DV_ONLY
                    badges += "DV Only"
                    reasons += "DV Only ($PENALTY_DV_ONLY)"
                }
            }
        }

        val combinedText = "${stream.title} ${stream.filename.orEmpty()} ${stream.bingeGroup.orEmpty()}"
        val prefLang = normalizeLangCode(preferredAudioLang)

        // 3. Language preference, MULTI/DUAL boost, Russian-first, CJK tracker & foreign-dub-only penalties
        val hasMultiOrDual = MULTI_DUAL_REGEX.containsMatchIn(combinedText)
        val russianFirst = prefLang != "ru" && isRussianFirst(stream)
        if (russianFirst) {
            score += PENALTY_RUSSIAN_FIRST
            badges += "RU"
            reasons += "Russian-first/Cyrillic ($PENALTY_RUSSIAN_FIRST)"
        }
        val cjkTracker = prefLang != "zh" && !hasMultiOrDual && CJK_REGEX.containsMatchIn(combinedText)
        if (cjkTracker) {
            score += PENALTY_FOREIGN_TRACKER
            badges += "ZH"
            reasons += "CJK tracker release ($PENALTY_FOREIGN_TRACKER)"
        }

        val detectedLangs = detectAllLanguages(stream, combinedText)
        val hasPreferredAudio = when {
            hasMultiOrDual -> true
            prefLang == "en" -> isEnglishAvailable(stream, russianFirst) || ENGLISH_TAG_REGEX.containsMatchIn(combinedText)
            else -> prefLang in detectedLangs
        }

        val isForeignDubOnly = !hasMultiOrDual && !hasPreferredAudio && !russianFirst &&
            detectedLangs.isNotEmpty() && prefLang !in detectedLangs

        if (isForeignDubOnly) {
            score += PENALTY_FOREIGN_DUB_ONLY
            val dubTag = detectedLangs.first().uppercase()
            badges += dubTag
            reasons += "Foreign dub only ($dubTag) ($PENALTY_FOREIGN_DUB_ONLY)"
        } else if (hasPreferredAudio) {
            score += BONUS_PREFERRED_AUDIO
            if (hasMultiOrDual) {
                badges += "MULTI"
                reasons += "MULTI/Dual Audio (+$BONUS_PREFERRED_AUDIO)"
            } else {
                val badge = prefLang.uppercase()
                badges += badge
                reasons += if (prefLang == "en") {
                    "English (+$BONUS_ENGLISH)"
                } else {
                    "Preferred audio $badge (+$BONUS_PREFERRED_AUDIO)"
                }
            }
        }

        // 4. Audio badge + quality tie-breaker + balanced 10/10 video & audio bonus
        val audio = stream.audioTag
        val hasSurroundOrLosslessAudio = !audio.isNullOrBlank() && (
            audio.contains("Atmos", ignoreCase = true) ||
                audio.contains("TrueHD", ignoreCase = true) ||
                audio.contains("DTS-HD", ignoreCase = true) ||
                audio.contains("DDP", ignoreCase = true) ||
                audio.contains("EAC3", ignoreCase = true) ||
                audio.contains("DTS", ignoreCase = true) ||
                audio.contains("5.1") ||
                audio.contains("7.1")
            )
        val isStereoOnlyAudio = !hasSurroundOrLosslessAudio && (
            combinedText.contains("2.0") ||
                combinedText.contains("AAC2.0", ignoreCase = true) ||
                combinedText.contains("Stereo", ignoreCase = true)
            )
        if (!audio.isNullOrBlank()) {
            badges += audio
            when {
                audio.contains("Atmos", ignoreCase = true) ||
                    audio.contains("TrueHD", ignoreCase = true) ||
                    audio.contains("DTS-HD", ignoreCase = true) -> {
                    score += 8
                    reasons += "$audio (+8)"
                }
                audio.contains("DDP", ignoreCase = true) ||
                    audio.contains("EAC3", ignoreCase = true) ||
                    audio.contains("DTS", ignoreCase = true) -> {
                    score += 4
                    reasons += "$audio (+4)"
                }
            }
        }

        // 5. Visual source & codec hierarchy (REMUX > BluRay > WEB-DL; HEVC > H264 at 4K)
        val dvCompatible = tvSupportsDolbyVision || stream.hdrTag?.uppercase() != "DV"
        val isRemux = REMUX_REGEX.containsMatchIn(combinedText)
        when {
            isRemux && dvCompatible -> {
                score += 12
                badges += "REMUX"
                reasons += "REMUX (+12)"
            }
            BLURAY_REGEX.containsMatchIn(combinedText) && dvCompatible -> {
                score += 6
                reasons += "BluRay (+6)"
            }
            WEBDL_REGEX.containsMatchIn(combinedText) && dvCompatible -> {
                score += 4
                reasons += "WEB-DL (+4)"
            }
        }

        val is4k = resLower == "2160p" || resLower == "4k"
        if (is4k) {
            if (HEVC_REGEX.containsMatchIn(combinedText)) {
                score += 4
                reasons += "HEVC/10-bit (+4)"
            } else if (H264_REGEX.containsMatchIn(combinedText)) {
                score -= 4
                reasons += "H.264 4K (-4)"
            }
            if (stream.sizeBytes != null && stream.sizeBytes in 1L until MIN_REAL_4K_BYTES) {
                score += PENALTY_STARVED_4K
                reasons += "Low-bitrate 4K ($PENALTY_STARVED_4K)"
            }
            if (dvCompatible && hasSurroundOrLosslessAudio) {
                score += BONUS_BALANCED_CINEMA
                reasons += "Balanced 4K+Surround (+$BONUS_BALANCED_CINEMA)"
            } else if (isStereoOnlyAudio) {
                score += PENALTY_STEREO_ONLY_4K
                reasons += "4K Stereo-only ($PENALTY_STEREO_ONLY_4K)"
            }
        }

        if (IMAX_OR_EXTENDED_REGEX.containsMatchIn(combinedText) && dvCompatible) {
            score += 3
            reasons += "IMAX/Extended (+3)"
        }

        // 6. Trap penalties: sample clips, fake upscales, full-disc BDMV folders, CAM/TS
        if (SAMPLE_REGEX.containsMatchIn(combinedText)) {
            score += PENALTY_SAMPLE
            badges += "SAMPLE"
            reasons += "Sample/Trailer ($PENALTY_SAMPLE)"
        }
        if (UPSCALE_REGEX.containsMatchIn(combinedText)) {
            score += PENALTY_UPSCALE
            badges += "Upscale"
            reasons += "AI Upscale ($PENALTY_UPSCALE)"
        }
        val fnLower = stream.filename?.lowercase().orEmpty()
        if (FULL_DISC_REGEX.containsMatchIn(combinedText) && !fnLower.endsWith(".mkv") && !fnLower.endsWith(".mp4")) {
            score += PENALTY_FULL_DISC
            reasons += "Full Disc BDMV ($PENALTY_FULL_DISC)"
        }

        val isCam = isLowQualityCam(combinedText)
        if (isCam) {
            score += PENALTY_CAM_TS
            badges += "CAM/TS"
            reasons += "CAM/TS ($PENALTY_CAM_TS)"
        }

        return RankedStream(
            stream = stream,
            score = score,
            badges = badges.distinct(),
            reasons = reasons,
            isCam = isCam
        )
    }

    /**
     * Returns a clean quality badge (e.g. `"4K HDR"`, `"4K"`, `"1080p"`, `"720p"`) if any
     * non-CAM stream satisfies [target], or `null` otherwise.
     */
    fun meetsTargetQuality(
        streams: List<RankedStream>,
        target: RadarTargetQuality
    ): String? {
        val clean = streams
            .filterNot { it.isCam }
            .sortedWith(
                compareByDescending<RankedStream> { resolutionOrdinal(it.stream.resolution) }
                    .thenByDescending { it.score }
            )
        if (clean.isEmpty()) return null

        val minOrdinal = when (target) {
            RadarTargetQuality.FOUR_K -> 4
            RadarTargetQuality.HD_1080P -> 3
            RadarTargetQuality.ANY_CLEAN_HD -> 2
        }

        val best = clean.firstOrNull { resolutionOrdinal(it.stream.resolution) >= minOrdinal }
            ?: return null

        val resOrd = resolutionOrdinal(best.stream.resolution)
        return when (resOrd) {
            4 -> {
                val hdr = best.stream.hdrTag?.uppercase()
                when {
                    hdr == "HDR10+" -> "4K HDR10+"
                    !hdr.isNullOrBlank() -> "4K HDR"
                    else -> "4K"
                }
            }
            3 -> "1080p"
            2 -> "720p"
            else -> null
        }
    }

    fun isRussianFirst(stream: ScraperStream): Boolean {
        val text = "${stream.title} ${stream.filename.orEmpty()}"
        if (CYRILLIC_REGEX.containsMatchIn(text)) return true
        if (RUSSIAN_TRACKER_REGEX.containsMatchIn(text) && !MULTI_DUAL_REGEX.containsMatchIn(text)) return true
        val langs = stream.languages.map { it.lowercase() }
        if (langs.isEmpty()) return false
        if (langs.first() == "ru" || langs.first() == "rus") return true
        // Russian listed without English
        if (("ru" in langs || "rus" in langs) && "en" !in langs && "eng" !in langs) return true
        return false
    }

    private fun isEnglishAvailable(stream: ScraperStream, russianFirst: Boolean): Boolean {
        val langs = stream.languages.map { normalizeLangCode(it) }
        if ("en" in langs) return true
        // If no language tags at all and not Russian/Cyrillic and no explicit foreign dub tag in title,
        // standard scene releases are English
        if (langs.isEmpty() && !russianFirst) {
            val combined = "${stream.title} ${stream.filename.orEmpty()}"
            val hasForeignTag = FOREIGN_DUB_PATTERNS.any { (rx, _) -> rx.containsMatchIn(combined) }
            if (!hasForeignTag) return true
        }
        return false
    }

    private fun detectAllLanguages(stream: ScraperStream, combinedText: String): Set<String> {
        val out = LinkedHashSet<String>()
        stream.languages.forEach { lang ->
            val norm = normalizeLangCode(lang)
            if (norm.isNotEmpty()) out += norm
        }
        if (ENGLISH_TAG_REGEX.containsMatchIn(combinedText)) {
            out += "en"
        }
        if (CYRILLIC_REGEX.containsMatchIn(combinedText)) {
            out += "ru"
        }
        for ((regex, code) in FOREIGN_DUB_PATTERNS) {
            if (regex.containsMatchIn(combinedText)) {
                out += code
            }
        }
        return out
    }

    private fun normalizeLangCode(raw: String): String = when (raw.trim().lowercase()) {
        "eng", "english" -> "en"
        "rus", "russian" -> "ru"
        "ita", "italian" -> "it"
        "fre", "fra", "french" -> "fr"
        "ger", "deu", "german" -> "de"
        "spa", "spanish" -> "es"
        "hin", "hindi" -> "hi"
        "por", "portuguese" -> "pt"
        "pol", "polish" -> "pl"
        "tur", "turkish" -> "tr"
        "ara", "arabic" -> "ar"
        "jpn", "japanese" -> "ja"
        "kor", "korean" -> "ko"
        else -> raw.trim().lowercase().take(2)
    }

    fun formatStreamHeadline(ranked: RankedStream, tvSupportsDv: Boolean): Pair<String, String> =
        com.glassplayer.tv.hub.data.formatStreamHeadline(ranked, tvSupportsDv)

    private fun resolutionOrdinal(res: String?): Int = when (res?.lowercase()) {
        "2160p", "4k" -> 4
        "1080p" -> 3
        "720p" -> 2
        "480p", "sd" -> 1
        else -> 0
    }
}
