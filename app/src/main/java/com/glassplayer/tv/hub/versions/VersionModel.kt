package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.DisplayCaps

/** Resolution tier of one copy (ordered low -> high by [height]). */
enum class ResolutionTier(val height: Int) { UNKNOWN(0), SD(480), HD(720), FHD(1080), UHD_4K(2160) }

enum class SourceType { REMUX, WEB, OTHER }

enum class HdrType { SDR, HDR10, HDR10_PLUS, DV }

enum class AudioClass { STEREO, SURROUND, CINEMA }

/**
 * Whether a copy can start right now. [UNKNOWN] means the addon gave no cached/uncached signal at all;
 * it must never be shown as "Needs Download" and never offers an Order button.
 */
enum class Availability { READY, NEEDS_DOWNLOAD, UNKNOWN }

/** How a copy sits against the connected display; drives the "capped" badge and the score caps. */
data class DisplayFit(
    val resolutionCapped: Boolean,
    val hdrUnsupported: Boolean,
    /** What the TV would really show: DV on a non-DV HDR10 TV with an HDR10 base shows [HdrType.HDR10]. */
    val effectiveHdr: HdrType,
    /** DV without an HDR10 base on a non-DV display: renders purple/green. */
    val brokenColour: Boolean = false
)

/**
 * One selectable copy of a title. Built only by [VersionMapper]; scores are display-aware (see [VersionScores]).
 * [id] equals the in-player `SwitchableSource.id` for the same stream so both screens agree on identity.
 */
data class VersionItem(
    val id: String,
    val resolution: ResolutionTier,
    val source: SourceType,
    val hdr: HdrType,
    val audio: AudioClass,
    val sizeBytes: Long?,
    val availability: Availability,
    val rawFilename: String,
    val hdr10Fallback: Boolean = false,
    val lossless: Boolean = false,
    val sevenOne: Boolean = false,
    val hasArabicAudio: Boolean = false,
    val hasArabicSubs: Boolean = false,
    /** Seeders / known sources; summed when near-duplicates collapse. */
    val sources: Int = 0,
    val pictureScore: Int = 0,
    val soundScore: Int = 0,
    /** 0..100 TV-adjusted score; the default sort key. */
    val combinedScore: Int = 0,
    /** Existing StreamRanker score, only a tie-breaker. */
    val rankScore: Int = 0,
    val fit: DisplayFit = DisplayFit(false, false, hdr),
    /** Number of near-duplicates folded into this representative. */
    val similarCount: Int = 0,
    val isCam: Boolean = false
) {
    val sizeGb: Double? get() = sizeBytes?.takeIf { it > 0L }?.let { it / BYTES_PER_GB }

    companion object {
        const val BYTES_PER_GB = 1024.0 * 1024.0 * 1024.0
        const val GB: Long = 1024L * 1024L * 1024L
    }
}

/** What the connected TV can show, built from the one existing [DisplayCaps] (+ HDR10+ which it lacks). */
data class VersionDisplayCaps(
    val maxHeight: Int,
    val supportsDolbyVision: Boolean,
    val supportsHdr10: Boolean,
    val supportsHdr10Plus: Boolean,
    /** Device label for the UI, e.g. "Samsung"; empty when unknown. */
    val deviceLabel: String = ""
) {
    val maxResolution: ResolutionTier
        get() = when {
            maxHeight >= 2160 -> ResolutionTier.UHD_4K
            maxHeight >= 1080 -> ResolutionTier.FHD
            maxHeight >= 720 -> ResolutionTier.HD
            else -> ResolutionTier.SD
        }

    fun supports(hdr: HdrType): Boolean = when (hdr) {
        HdrType.SDR -> true
        HdrType.HDR10 -> supportsHdr10
        HdrType.HDR10_PLUS -> supportsHdr10Plus
        HdrType.DV -> supportsDolbyVision
    }

    companion object {
        val UNLIMITED = VersionDisplayCaps(Int.MAX_VALUE, true, true, true)

        /** Reuses [DisplayCaps] (display max mode + HDR types) so no capability is derived twice. */
        fun from(base: DisplayCaps, supportsHdr10Plus: Boolean = false, deviceLabel: String = "") =
            VersionDisplayCaps(
                maxHeight = base.maxHeight,
                supportsDolbyVision = base.supportsDv,
                supportsHdr10 = base.supportsHdr10,
                supportsHdr10Plus = supportsHdr10Plus && base.supportsHdr10,
                deviceLabel = deviceLabel
            )

        /** Snapshot of the published display caps (see TvProfile.read). HDR10+ comes from TvProfile.supportsHdr10Plus. */
        fun current(supportsHdr10Plus: Boolean = false, deviceLabel: String = "") =
            from(DisplayCaps.current, supportsHdr10Plus, deviceLabel)
    }
}

/** Device facts for the "Best for <brand>" badge; the UI builds it from android.os.Build. */
data class DeviceInfo(val manufacturer: String, val model: String = "")
