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

    /** The only NTSC-vs-integer pairs whose tolerance is relaxed (symmetric): 23.976<->24, 29.97<->30, 59.94<->60. */
    private val RELAXED_PAIRS = listOf(23.976f to 24f, 29.97f to 30f, 59.94f to 60f)

    private fun hasExactRate(fps: Float, refreshRatesHz: List<Float>): Boolean =
        refreshRatesHz.any { hz -> (1..MAX_MULTIPLE).any { k -> abs(hz - fps * k) <= RATE_TOLERANCE_HZ } }

    private fun relaxedPartner(fps: Float): Float? {
        for ((a, b) in RELAXED_PAIRS) {
            if (abs(fps - a) <= RATE_TOLERANCE_HZ) return b
            if (abs(fps - b) <= RATE_TOLERANCE_HZ) return a
        }
        return null
    }

    /**
     * The content rate to ask the display for: [fps] itself when a display rate equals [fps] x k (k = 1..5)
     * within +-0.01 Hz (exact always preferred); otherwise the NTSC/integer partner of [fps]
     * (23.976<->24, 29.97<->30, 59.94<->60) when the display has that; otherwise null (no usable mode).
     */
    fun requestRateFor(fps: Float, refreshRatesHz: List<Float>): Float? {
        if (!fps.isFinite() || fps <= 0f) return null
        if (hasExactRate(fps, refreshRatesHz)) return fps
        val partner = relaxedPartner(fps) ?: return null
        return if (hasExactRate(partner, refreshRatesHz)) partner else null
    }

    /**
     * True when the display can run [fps]. With [relaxed] (default) the NTSC/integer partner counts
     * (see [requestRateFor]); [relaxed] = false is the strict +-0.01 Hz x k check used once the rate to run is already resolved.
     */
    fun hasMatchingRate(fps: Float, refreshRatesHz: List<Float>, relaxed: Boolean = true): Boolean {
        if (!fps.isFinite() || fps <= 0f) return false
        return if (relaxed) requestRateFor(fps, refreshRatesHz) != null else hasExactRate(fps, refreshRatesHz)
    }
}

/** Owner's per-title "Match frame rate" choice (persisted per title). Unknown key = [AUTO]. */
enum class TitleFrameRateOverride(val key: String, val label: String) {
    AUTO("auto", "Auto"),
    ON("on", "On · $TITLE_FRAME_RATE_ON_NOTE"),
    OFF("off", "Off");

    fun next(): TitleFrameRateOverride = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromKey(key: String?): TitleFrameRateOverride = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

const val TITLE_FRAME_RATE_ON_NOTE = "May blank the screen for a second on some TVs"

/**
 * One policy verdict plus what it was based on (drives the HUD line). [hdrBlocked]: the HDR10+ guard, not the display, decided.
 * [manual]: the owner's per-title On/Off decided.
 */
data class FrameRateDecision(
    val policy: FrameRatePolicy,
    val evidence: ContentHdrEvidence,
    val tagged: Boolean,
    val hdrBlocked: Boolean,
    val manual: Boolean = false,
    /** AUTO switched a PQ title on an HDR10+ display only because the display is proven to switch PQ cleanly. */
    val provenUnlock: Boolean = false,
    /** False when the owner set HDR switching to OFF for this display: learning is rejected, so the "set Match On once" hint is a dead end. */
    val learningEnabled: Boolean = true
)

/**
 * The single frame-rate policy decision.
 *
 * INVARIANT: ALWAYS needs positive evidence: content not HDR10+, OR this display proven to switch PQ cleanly by an owner-kept manual switch.
 * - Title [override] OFF -> OFF; ON -> ALWAYS when the display has a matching rate (no evidence/tag/duration/pref
 *   checks: the owner decided), else SEAMLESS_ONLY; AUTO -> the rules below.
 * - OFF pref -> OFF; SEAMLESS_ONLY pref -> SEAMLESS_ONLY.
 * - MOVIES: hub tag HDR10_PLUS -> SEAMLESS_ONLY (a tag only blocks, never lifts). Then by [ContentHdrEvidence]:
 *   SDR_CONFIRMED / HLG -> eligible; PQ_HDR10PLUS_PRESENT and PQ -> eligible only when the display does NOT
 *   report HDR10+; PQ (never PQ_HDR10PLUS_PRESENT, never a tagged title) is also eligible on an HDR10+ display
 *   that is [hdrSwitchProven]; native DV / UNKNOWN -> SEAMLESS_ONLY. Eligible content gets ALWAYS with
 *   duration >= 20 min and a usable display mode (exact/integer-multiple, or the NTSC/integer partner), otherwise SEAMLESS_ONLY.
 */
fun frameRateDecision(
    content: FrameRateContent,
    tvProfile: TvProfile,
    prefs: MatchFrameRateMode,
    override: TitleFrameRateOverride = TitleFrameRateOverride.AUTO,
    hdrSwitchProven: Boolean = false
): FrameRateDecision {
    val tagged = content.hdrTag == ContentHdrTag.HDR10_PLUS
    when (override) {
        TitleFrameRateOverride.OFF -> return FrameRateDecision(FrameRatePolicy.OFF, content.evidence, tagged, false, manual = true)
        TitleFrameRateOverride.ON -> {
            val on = FrameRatePolicyRules.hasMatchingRate(content.fps, tvProfile.refreshRatesHz)
            return FrameRateDecision(
                if (on) FrameRatePolicy.ALWAYS else FrameRatePolicy.SEAMLESS_ONLY,
                content.evidence, tagged, false, manual = true
            )
        }
        TitleFrameRateOverride.AUTO -> Unit
    }
    when (prefs) {
        MatchFrameRateMode.OFF -> return FrameRateDecision(FrameRatePolicy.OFF, content.evidence, tagged, false)
        MatchFrameRateMode.SEAMLESS_ONLY -> return FrameRateDecision(FrameRatePolicy.SEAMLESS_ONLY, content.evidence, tagged, false)
        MatchFrameRateMode.MOVIES -> Unit
    }
    val unlocked = hdrSwitchProven && tvProfile.supportsHdr10Plus &&
        content.evidence == ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
    val eligible = !tagged && when (content.evidence) {
        ContentHdrEvidence.SDR_CONFIRMED, ContentHdrEvidence.HLG -> true
        ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, ContentHdrEvidence.PQ_HDR10PLUS_PRESENT ->
            !tvProfile.supportsHdr10Plus || unlocked
        ContentHdrEvidence.DV, ContentHdrEvidence.UNKNOWN -> false
    }
    val always = eligible && FrameRateSnap.isAlwaysFamily(content.fps) &&
        content.durationMs >= FrameRatePolicyRules.MIN_ALWAYS_DURATION_MS &&
        FrameRatePolicyRules.hasMatchingRate(content.fps, tvProfile.refreshRatesHz)
    return FrameRateDecision(
        if (always) FrameRatePolicy.ALWAYS else FrameRatePolicy.SEAMLESS_ONLY,
        content.evidence, tagged, !eligible,
        provenUnlock = always && unlocked
    )
}

fun frameRatePolicy(
    content: FrameRateContent,
    tvProfile: TvProfile,
    prefs: MatchFrameRateMode
): FrameRatePolicy = frameRateDecision(content, tvProfile, prefs).policy
