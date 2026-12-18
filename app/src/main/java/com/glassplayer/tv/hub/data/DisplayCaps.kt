package com.glassplayer.tv.hub.data

/**
 * What the connected display can actually show, as far as stream ranking cares.
 * Built in one place ([TvProfile.read]) from the Display's max mode + HDR types and injected into
 * [StreamRanker] so ranking stays a pure, unit-testable function.
 */
data class DisplayCaps(
    val maxWidth: Int,
    val maxHeight: Int,
    val supportsHdr10: Boolean,
    val supportsDv: Boolean,
    val supportsHlg: Boolean
) {
    companion object {
        /** No display limits: ranking is exactly the legacy (display-agnostic) order. */
        val UNLIMITED = DisplayCaps(Int.MAX_VALUE, Int.MAX_VALUE, supportsHdr10 = true, supportsDv = true, supportsHlg = true)

        @Volatile
        var current: DisplayCaps = UNLIMITED
            private set

        fun publish(caps: DisplayCaps) {
            current = caps
        }

        /** Pure mapping from raw Display values; a 0 dimension means "unknown" and stays unlimited. */
        fun from(hdrTypes: Set<Int>, maxModeWidth: Int, maxModeHeight: Int): DisplayCaps = DisplayCaps(
            maxWidth = if (maxModeWidth > 0) maxModeWidth else Int.MAX_VALUE,
            maxHeight = if (maxModeHeight > 0) maxModeHeight else Int.MAX_VALUE,
            supportsHdr10 = DisplayCapabilities.HDR_TYPE_HDR10 in hdrTypes ||
                DisplayCapabilities.HDR_TYPE_HDR10_PLUS in hdrTypes,
            supportsDv = DisplayCapabilities.HDR_TYPE_DOLBY_VISION in hdrTypes,
            supportsHlg = DisplayCapabilities.HDR_TYPE_HLG in hdrTypes
        )
    }
}

/** Score adjustments that make [StreamRanker] respect [DisplayCaps]. All zero for a display that supports everything. */
internal object StreamDisplayFit {
    const val PENALTY_ABOVE_DISPLAY = -150
    /**
     * Must out-weigh the biggest HDR bonus [StreamRanker] can grant (HDR10+ = 40) so an HDR/DV copy
     * always ranks BELOW an otherwise-equal SDR copy on a display with no HDR at all (a -30 here only
     * cancelled the +30 bonus, leaving a tie that file size / seeders then broke in HDR's favour).
     */
    const val PENALTY_HDR_UNSUPPORTED = -(StreamRanker.BONUS_HDR10_PLUS + 10)
    const val PENALTY_HLG_UNSUPPORTED = -15

    private val DV_PROFILE_5_REGEX = Regex("(?i)(?:dv(?:he|h1)[.\\s_-]?05\\b|dolby[.\\s_-]?vision[.\\s_-]?(?:profile|p)[.\\s_-]?5\\b|\\bdv[.\\s_-]?p5\\b)")
    private val HLG_REGEX = Regex("(?i)\\bHLG\\b")

    private fun streamHeight(resolution: String?): Int = when (resolution?.lowercase()) {
        "2160p", "4k" -> 2160
        "1440p" -> 1440
        "1080p" -> 1080
        "720p" -> 720
        "480p", "sd" -> 480
        else -> 0
    }

    /** (delta, human reason) pairs; empty when the stream fits the display. */
    fun adjustments(stream: ScraperStream, caps: DisplayCaps, tvSupportsDolbyVision: Boolean): List<Pair<Int, String>> {
        val out = mutableListOf<Pair<Int, String>>()
        val height = streamHeight(stream.resolution)
        if (height > caps.maxHeight) out += PENALTY_ABOVE_DISPLAY to "Above display max ${caps.maxHeight}p ($PENALTY_ABOVE_DISPLAY)"

        val tag = stream.hdrTag?.uppercase()
        val text = "${stream.title} ${stream.filename.orEmpty()} ${stream.bingeGroup.orEmpty()}"
        val hdrBonused = tag == "HDR10+" || tag == "HDR10" || tag == "HDR+DV" || tag == "HDR10+DV" || tag == "DV+HDR"
        // Plain DV only earns the HDR bonus when the user says the TV does DV; without it it is already -100.
        val dvBonused = tag == "DV" && tvSupportsDolbyVision && !caps.supportsDv && !caps.supportsHdr10
        if (dvBonused ||
            (hdrBonused && !caps.supportsHdr10 && !(caps.supportsDv && tag != "HDR10+" && tag != "HDR10"))
        ) {
            out += PENALTY_HDR_UNSUPPORTED to "HDR not reported by display ($PENALTY_HDR_UNSUPPORTED)"
        }
        // DV profile 5 (or DV with no HDR10 fallback) renders purple/green without a DV display.
        val dvOnlyAlreadyPenalized = tag == "DV" && !tvSupportsDolbyVision
        if (!caps.supportsDv && !dvOnlyAlreadyPenalized && DV_PROFILE_5_REGEX.containsMatchIn(text)) {
            out += StreamRanker.PENALTY_DV_ONLY to "DV-only on non-DV display (${StreamRanker.PENALTY_DV_ONLY})"
        }
        if (!caps.supportsHlg && HLG_REGEX.containsMatchIn(text)) {
            out += PENALTY_HLG_UNSUPPORTED to "HLG not reported by display ($PENALTY_HLG_UNSUPPORTED)"
        }
        return out
    }

    fun delta(stream: ScraperStream, caps: DisplayCaps, tvSupportsDolbyVision: Boolean): Int =
        adjustments(stream, caps, tvSupportsDolbyVision).sumOf { it.first }

    fun reasons(stream: ScraperStream, caps: DisplayCaps, tvSupportsDolbyVision: Boolean): List<String> =
        adjustments(stream, caps, tvSupportsDolbyVision).map { it.second }
}
