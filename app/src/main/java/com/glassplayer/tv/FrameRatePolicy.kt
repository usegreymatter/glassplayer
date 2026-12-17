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

data class FrameRateContent(
    val fps: Float,
    val evidence: ContentHdrEvidence,
    val durationMs: Long,
    val hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN
)

/**
 * Hub-owned knowledge that Media3 `Format` cannot carry. [HDR10_PLUS]: release/stream explicitly HDR10+.
 * It is an extra SEAMLESS_ONLY signal only: it can block ALWAYS, never enable it.
 */
enum class ContentHdrTag { UNKNOWN, HDR10_PLUS }

/** Derives the [ContentHdrTag] from the scraper/parser hdr tag and any free-text (title, filename, url). */
fun contentHdrTagOf(hdrTag: String?, vararg texts: String?): ContentHdrTag =
    if (isHdr10PlusText(hdrTag) || texts.any { isHdr10PlusText(it) }) ContentHdrTag.HDR10_PLUS else ContentHdrTag.UNKNOWN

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
 * INVARIANT: ALWAYS needs positive evidence that the content is not HDR10+ on an HDR10+-capable display
 * (HDR10+ renegotiation flashes black on Samsung); unknown = SEAMLESS_ONLY.
 * - OFF pref -> OFF; SEAMLESS_ONLY pref -> SEAMLESS_ONLY.
 * - MOVIES: hub tag HDR10_PLUS -> SEAMLESS_ONLY. Then by [ContentHdrEvidence]:
 *   SDR_CONFIRMED / HLG -> eligible; PQ -> eligible only when the display does NOT report HDR10+;
 *   native DV / UNKNOWN -> SEAMLESS_ONLY. Eligible content gets ALWAYS with duration >= 20 min and an
 *   exact/integer-multiple display mode, otherwise SEAMLESS_ONLY.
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
    val eligible = when (content.evidence) {
        ContentHdrEvidence.SDR_CONFIRMED, ContentHdrEvidence.HLG -> true
        ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE -> !tvProfile.supportsHdr10Plus
        ContentHdrEvidence.DV, ContentHdrEvidence.UNKNOWN -> false
    }
    return if (eligible &&
        content.durationMs >= FrameRatePolicyRules.MIN_ALWAYS_DURATION_MS &&
        FrameRatePolicyRules.hasMatchingRate(content.fps, tvProfile.refreshRatesHz)
    ) FrameRatePolicy.ALWAYS else FrameRatePolicy.SEAMLESS_ONLY
}
