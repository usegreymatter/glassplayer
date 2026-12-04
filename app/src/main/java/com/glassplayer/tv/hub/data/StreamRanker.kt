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
    const val PENALTY_CAM_TS = -250

    private val CYRILLIC_REGEX = Regex("[\\u0400-\\u04FF]")
    private val CAM_REGEX = Regex(
        "\\b(cam|hdcam|camrip|ts|telesync|hdts|tc|telecine|screener|dvdscr|scr|workprint|r5|hqcam)\\b",
        RegexOption.IGNORE_CASE
    )
    private val REMUX_REGEX = Regex("\\bREMUX\\b", RegexOption.IGNORE_CASE)

    fun isLowQualityCam(raw: String): Boolean {
        if (raw.isBlank()) return false
        return CAM_REGEX.containsMatchIn(raw.replace('_', ' '))
    }

    fun rank(
        streams: List<ScraperStream>,
        tvSupportsDolbyVision: Boolean = false,
        hideCamStreams: Boolean = false
    ): List<RankedStream> {
        return streams
            .map { scoreStream(it, tvSupportsDolbyVision = tvSupportsDolbyVision) }
            .let { list -> if (hideCamStreams) list.filterNot { it.isCam } else list }
            .sortedWith(
                compareByDescending<RankedStream> { it.score }
                    .thenByDescending { resolutionOrdinal(it.stream.resolution) }
                    .thenByDescending { it.stream.sizeBytes ?: 0L }
                    .thenByDescending { it.stream.seeders ?: 0 }
            )
    }

    fun scoreStream(
        stream: ScraperStream,
        tvSupportsDolbyVision: Boolean = false
    ): RankedStream {
        var score = 0
        val badges = mutableListOf<String>()
        val reasons = mutableListOf<String>()

        // 1. Resolution
        when (stream.resolution?.lowercase()) {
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

        // 3. Language preference & Russian-first penalty
        val russianFirst = isRussianFirst(stream)
        if (russianFirst) {
            score += PENALTY_RUSSIAN_FIRST
            badges += "RU"
            reasons += "Russian-first/Cyrillic ($PENALTY_RUSSIAN_FIRST)"
        }

        val hasEnglish = isEnglishAvailable(stream, russianFirst)
        if (hasEnglish) {
            score += BONUS_ENGLISH
            badges += "EN"
            reasons += "English (+$BONUS_ENGLISH)"
        }

        // 4. Audio badge + small quality tie-breaker
        val audio = stream.audioTag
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

        val combinedText = "${stream.title} ${stream.filename.orEmpty()}"

        // 5. Remux mild bonus (only when DV-compatible)
        if (REMUX_REGEX.containsMatchIn(combinedText) && (tvSupportsDolbyVision || stream.hdrTag?.uppercase() != "DV")) {
            score += 5
            badges += "REMUX"
            reasons += "REMUX (+5)"
        }

        // 6. CAM / Telesync penalty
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
        val langs = stream.languages.map { it.lowercase() }
        if (langs.isEmpty()) return false
        if (langs.first() == "ru" || langs.first() == "rus") return true
        // Russian listed without English
        if (("ru" in langs || "rus" in langs) && "en" !in langs && "eng" !in langs) return true
        return false
    }

    private fun isEnglishAvailable(stream: ScraperStream, russianFirst: Boolean): Boolean {
        val langs = stream.languages.map { it.lowercase() }
        if ("en" in langs || "eng" in langs) return true
        // If no language tags at all and not Russian/Cyrillic, standard scene releases are English
        if (langs.isEmpty() && !russianFirst) return true
        return false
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
