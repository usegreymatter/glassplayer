package com.glassplayer.tv.hub.versions

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Picture and Sound scores (0..10) for one copy, adjusted to what THIS TV can actually show.
 * Pure and deterministic. The raw copy quality never beats what the display can render:
 *  - resolution above the display max is scored as the display max, then docked a point (wasted bytes);
 *  - HDR/DV the display cannot show earns nothing (HDR on an SDR TV is docked a little: washed-out risk);
 *  - DV with no HDR10 base on a non-DV display renders purple/green: picture capped at [BROKEN_COLOUR_CAP].
 */
object VersionScores {
    const val DEFAULT_RUNTIME_MIN = 120
    const val BROKEN_COLOUR_CAP = 3
    const val CAPPED_RESOLUTION_PENALTY = 1.0
    const val HDR_ON_SDR_PENALTY = 0.5
    private const val PICTURE_WEIGHT = 6.5
    private const val SOUND_WEIGHT = 3.5

    data class Scores(val picture: Int, val sound: Int, val combined: Int)

    /** What the TV would really show for a copy with these stream facts. */
    fun fitOf(resolution: ResolutionTier, hdr: HdrType, hdr10Fallback: Boolean, caps: VersionDisplayCaps): DisplayFit {
        val capped = resolution.height > caps.maxHeight
        var broken = false
        val effective = when (hdr) {
            HdrType.SDR -> HdrType.SDR
            HdrType.DV -> when {
                caps.supportsDolbyVision -> HdrType.DV
                hdr10Fallback && caps.supportsHdr10 -> HdrType.HDR10
                !hdr10Fallback -> { broken = true; HdrType.SDR }
                else -> HdrType.SDR
            }
            HdrType.HDR10_PLUS -> when {
                caps.supportsHdr10Plus -> HdrType.HDR10_PLUS
                caps.supportsHdr10 -> HdrType.HDR10
                else -> HdrType.SDR
            }
            HdrType.HDR10 -> if (caps.supportsHdr10) HdrType.HDR10 else HdrType.SDR
        }
        return DisplayFit(capped, hdr != HdrType.SDR && effective != hdr, effective, broken)
    }

    private fun resolutionPoints(res: ResolutionTier): Double = when (res) {
        ResolutionTier.UHD_4K -> 4.0
        ResolutionTier.FHD -> 3.0
        ResolutionTier.HD -> 1.8
        ResolutionTier.SD -> 0.8
        ResolutionTier.UNKNOWN -> 2.0
    }

    private fun hdrPoints(effective: HdrType): Double = when (effective) {
        HdrType.DV, HdrType.HDR10_PLUS -> 2.0
        HdrType.HDR10 -> 1.5
        HdrType.SDR -> 0.0
    }

    private fun sourcePoints(source: SourceType): Double = when (source) {
        SourceType.REMUX -> 2.0
        SourceType.OTHER -> 1.4
        SourceType.WEB -> 1.2
    }

    /** GB per hour that earns the full bitrate points at the resolution the TV will actually show. */
    private fun bitrateTargetGbPerHour(res: ResolutionTier): Double = when (res) {
        ResolutionTier.UHD_4K -> 20.0
        ResolutionTier.FHD -> 6.0
        ResolutionTier.HD -> 3.0
        ResolutionTier.SD -> 1.5
        ResolutionTier.UNKNOWN -> 6.0
    }

    private fun bitratePoints(item: VersionItem, effRes: ResolutionTier, runtimeMin: Int?): Double {
        val gb = item.sizeGb ?: return 1.0
        val hours = (runtimeMin?.takeIf { it > 0 } ?: DEFAULT_RUNTIME_MIN) / 60.0
        val ratio = (gb / hours) / bitrateTargetGbPerHour(effRes)
        return (2.0 * min(1.0, ratio)).coerceAtLeast(0.3)
    }

    private fun rawPicture(item: VersionItem, caps: VersionDisplayCaps, fit: DisplayFit, runtimeMin: Int?): Double {
        val effRes = if (fit.resolutionCapped) caps.maxResolution else item.resolution
        var total = resolutionPoints(effRes) + hdrPoints(fit.effectiveHdr) +
            sourcePoints(item.source) + bitratePoints(item, effRes, runtimeMin)
        if (fit.resolutionCapped) total -= CAPPED_RESOLUTION_PENALTY
        if (item.hdr != HdrType.SDR && fit.effectiveHdr == HdrType.SDR && !fit.brokenColour) total -= HDR_ON_SDR_PENALTY
        if (fit.brokenColour) total = min(total, BROKEN_COLOUR_CAP.toDouble())
        if (item.isCam) total = min(total, 1.0)
        return total.coerceIn(0.0, 10.0)
    }

    private fun rawSound(item: VersionItem, preferArabic: Boolean): Double {
        var s = when (item.audio) {
            AudioClass.STEREO -> 3.0
            AudioClass.SURROUND -> if (item.sevenOne) 6.0 else 5.0
            AudioClass.CINEMA -> 8.0
        }
        if (item.lossless) s += 1.5
        if (preferArabic && item.hasArabicAudio) s += 1.0
        return s.coerceIn(0.0, 10.0)
    }

    /** Biased just below .5 so e.g. 9.5 stays 9: only a clean DV/HDR10+ shown on a capable TV reaches 10. */
    private fun toInt(raw: Double): Int = floor(raw + 0.25).toInt().coerceIn(0, 10)

    fun score(item: VersionItem, caps: VersionDisplayCaps, runtimeMin: Int? = null, preferArabic: Boolean = false): Scores {
        val fit = fitOf(item.resolution, item.hdr, item.hdr10Fallback, caps)
        val picture = rawPicture(item, caps, fit, runtimeMin)
        val sound = rawSound(item, preferArabic)
        val combined = (picture * PICTURE_WEIGHT + sound * SOUND_WEIGHT).roundToInt().coerceIn(0, 100)
        return Scores(toInt(picture), toInt(sound), combined)
    }

    /** Returns [item] with [VersionItem.fit] and all scores filled in for [caps]. */
    fun applyTo(item: VersionItem, caps: VersionDisplayCaps, runtimeMin: Int? = null, preferArabic: Boolean = false): VersionItem {
        val s = score(item, caps, runtimeMin, preferArabic)
        return item.copy(
            fit = fitOf(item.resolution, item.hdr, item.hdr10Fallback, caps),
            pictureScore = s.picture,
            soundScore = s.sound,
            combinedScore = s.combined
        )
    }
}
