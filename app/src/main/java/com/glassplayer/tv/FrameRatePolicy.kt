package com.glassplayer.tv

import com.glassplayer.tv.hub.data.TvProfile
import kotlin.math.abs

/** What the app may do about the display refresh rate for one piece of content. */
enum class FrameRatePolicy {
    /** App forces a (possibly non-seamless) display mode switch via Surface.setFrameRate(ALWAYS). */
    ALWAYS,

    /** Only hint the display; the platform switches only when the change is seamless. */
    SEAMLESS_ONLY,

    /** Do not touch the display refresh rate. */
    OFF
}

/** User-facing "Match Frame Rate" setting, persisted in [PlayerPrefs]. */
enum class MatchFrameRateMode(val key: String, val label: String) {
    MOVIES("movies", "Movies (default)"),
    SEAMLESS_ONLY("seamless", "Seamless only"),
    OFF("off", "Off");

    companion object {
        val DEFAULT = MOVIES
        fun fromKey(key: String?): MatchFrameRateMode? = entries.firstOrNull { it.key == key }
    }
}

/** HDR flavour of the pixels the display will actually receive. */
enum class ContentHdrType { SDR, HDR10, HLG, HDR10_PLUS, DV }

/**
 * @param dvPlayedAsHdr10Base only meaningful for [ContentHdrType.DV]: true when the DV file is decoded
 * through its HDR10-compatible HEVC base layer (the display sees plain HDR10), false for native DV / unknown.
 */
data class FrameRateContent(
    val fps: Float,
    val hdrType: ContentHdrType,
    val durationMs: Long,
    val dvPlayedAsHdr10Base: Boolean = false,
    val hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN
)

/**
 * Hub-owned HDR knowledge that Media3 `Format` cannot carry (HDR10+ dynamic metadata looks like plain HDR10).
 * [HDR10_PLUS]: release/stream explicitly HDR10+. [PLAIN_HDR]: release explicitly HDR10/DV without HDR10+.
 */
enum class ContentHdrTag { UNKNOWN, HDR10_PLUS, PLAIN_HDR }

private val HDR10_PLUS_TEXT_REGEX = Regex("(?i)(?:^|[^A-Za-z0-9])(HDR10\\+|HDR10Plus|HDR10P)(?:$|[^A-Za-z0-9])")

/** Derives the [ContentHdrTag] from the scraper/parser hdr tag and any free-text (title, filename, url). */
fun contentHdrTagOf(hdrTag: String?, vararg texts: String?): ContentHdrTag {
    val tag = hdrTag?.trim()?.uppercase()
    if (tag in setOf("HDR10+", "HDR10PLUS", "HDR10P") ||
        texts.any { it != null && HDR10_PLUS_TEXT_REGEX.containsMatchIn(it) }
    ) return ContentHdrTag.HDR10_PLUS
    if (tag in setOf("HDR10", "DV", "HDR+DV")) return ContentHdrTag.PLAIN_HDR
    return ContentHdrTag.UNKNOWN
}

object FrameRatePolicyRules {
    const val MIN_ALWAYS_DURATION_MS = 20L * 60_000L
    const val RATE_TOLERANCE_HZ = 0.01f
    private const val MAX_MULTIPLE = 5

    /** True when some display rate equals [fps] x k (k = 1..5) within +-0.01 Hz. */
    fun hasMatchingRate(fps: Float, refreshRatesHz: List<Float>): Boolean {
        if (!fps.isFinite() || fps <= 0f) return false
        return refreshRatesHz.any { hz ->
            (1..MAX_MULTIPLE).any { k -> abs(hz - fps * k) <= RATE_TOLERANCE_HZ }
        }
    }
}

/**
 * The single frame-rate policy decision.
 *
 * - OFF pref -> OFF; SEAMLESS_ONLY pref -> SEAMLESS_ONLY.
 * - MOVIES: ALWAYS only for SDR/HDR10/HLG (a DV file counts as HDR10 only when played via its base layer),
 *   with duration >= 20 min and an exact/integer-multiple display mode. HDR10+ is always SEAMLESS_ONLY
 *   (Samsung HDCP renegotiation flashes black): content tagged [ContentHdrTag.HDR10_PLUS] by the hub, and
 *   (conservatively) any untagged PQ/HDR10 content on a TV that supports HDR10+, since Media3 `Format` cannot
 *   distinguish HDR10+ from HDR10. Only [ContentHdrTag.PLAIN_HDR] lifts that suspicion.
 *   Everything else is SEAMLESS_ONLY.
 */
fun frameRatePolicy(
    content: FrameRateContent,
    tvProfile: TvProfile,
    prefs: MatchFrameRateMode
): FrameRatePolicy {
    when (prefs) {
        MatchFrameRateMode.OFF -> return FrameRatePolicy.OFF
        MatchFrameRateMode.SEAMLESS_ONLY -> return FrameRatePolicy.SEAMLESS_ONLY
        MatchFrameRateMode.MOVIES -> Unit
    }
    if (content.hdrTag == ContentHdrTag.HDR10_PLUS) return FrameRatePolicy.SEAMLESS_ONLY
    val effectiveHdr = when (content.hdrType) {
        ContentHdrType.DV -> if (content.dvPlayedAsHdr10Base) ContentHdrType.HDR10 else return FrameRatePolicy.SEAMLESS_ONLY
        else -> content.hdrType
    }
    // Media3 Format cannot show HDR10+; on an HDR10+ capable TV an untagged PQ stream may be HDR10+ -> be conservative.
    if ((effectiveHdr == ContentHdrType.HDR10 || effectiveHdr == ContentHdrType.HDR10_PLUS) &&
        content.hdrTag != ContentHdrTag.PLAIN_HDR && tvProfile.supportsHdr10Plus
    ) return FrameRatePolicy.SEAMLESS_ONLY
    val eligibleHdr = effectiveHdr == ContentHdrType.SDR ||
        effectiveHdr == ContentHdrType.HDR10 ||
        effectiveHdr == ContentHdrType.HLG
    return if (eligibleHdr &&
        content.durationMs >= FrameRatePolicyRules.MIN_ALWAYS_DURATION_MS &&
        FrameRatePolicyRules.hasMatchingRate(content.fps, tvProfile.refreshRatesHz)
    ) FrameRatePolicy.ALWAYS else FrameRatePolicy.SEAMLESS_ONLY
}

/** Maps the engine HDR badge text ("DV", "HDR10", "HLG", anything else = SDR) to [ContentHdrType]. */
fun contentHdrTypeFromBadge(badge: String?): ContentHdrType = when (badge?.trim()?.uppercase()) {
    "DV" -> ContentHdrType.DV
    "HDR10" -> ContentHdrType.HDR10
    "HDR10+", "HDR10PLUS" -> ContentHdrType.HDR10_PLUS
    "HLG" -> ContentHdrType.HLG
    else -> ContentHdrType.SDR
}
