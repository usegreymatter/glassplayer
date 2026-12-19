package com.glassplayer.tv

import android.content.Context
import androidx.media3.common.MimeTypes
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.hub.data.TvProfile

/** The format that actually reaches the screen. [label] is the only spelling any quality copy may use. */
internal enum class ResolvedFormat(val label: String) {
    DOLBY_VISION("Dolby Vision"),
    HDR10_PLUS("HDR10+"),
    HDR10("HDR10"),
    HLG("HLG"),
    SDR("SDR");

    /** HUD / pause-line chip: SDR shows no chip. */
    val badge: String get() = if (this == SDR) "" else label

    /** "Finding the best %s copy" wording. */
    val loadingQuality: String get() = if (this == SDR) "4K" else "4K $label"
}

/**
 * The ONE source for the HDR badge, the loading copy and Settings "Automatic (…)".
 * With a file playing it follows the playback evidence; before that it is the best this device can play.
 */
internal object ResolvedFormatLabel {
    /**
     * [hdrTypes] is [TvProfile.knownHdrTypes]: null = display unknown, so the evidence is not capped;
     * empty = a display known to be SDR.
     */
    fun ofPlayback(
        evidence: ContentHdrEvidence,
        hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN,
        hdrTypes: Set<Int>? = null
    ): ResolvedFormat {
        if (hdrTypes != null && hdrTypes.isEmpty()) return ResolvedFormat.SDR
        val plus = if (hdrTypes == null || DisplayCapabilities.HDR_TYPE_HDR10_PLUS in hdrTypes) {
            ResolvedFormat.HDR10_PLUS
        } else {
            ResolvedFormat.HDR10
        }
        return when (evidence) {
            ContentHdrEvidence.DV -> ResolvedFormat.DOLBY_VISION
            ContentHdrEvidence.PQ_HDR10PLUS_PRESENT -> plus
            ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE ->
                if (hdrTag == ContentHdrTag.HDR10_PLUS) plus else ResolvedFormat.HDR10
            ContentHdrEvidence.HLG -> ResolvedFormat.HLG
            ContentHdrEvidence.SDR_CONFIRMED, ContentHdrEvidence.UNKNOWN -> ResolvedFormat.SDR
        }
    }

    /** Dolby Vision needs both the display and a decoder; a forced mode never adds what the device lacks. */
    fun planned(mode: HdrMode, hdrTypes: Set<Int>, dvDecoder: Boolean): ResolvedFormat {
        val dvDisplay = DisplayCapabilities.HDR_TYPE_DOLBY_VISION in hdrTypes
        return when {
            mode == HdrMode.SDR -> ResolvedFormat.SDR
            dvDisplay && dvDecoder && mode != HdrMode.HDR10_PLUS -> ResolvedFormat.DOLBY_VISION
            DisplayCapabilities.HDR_TYPE_HDR10_PLUS in hdrTypes -> ResolvedFormat.HDR10_PLUS
            DisplayCapabilities.HDR_TYPE_HDR10 in hdrTypes || dvDisplay -> ResolvedFormat.HDR10
            DisplayCapabilities.HDR_TYPE_HLG in hdrTypes -> ResolvedFormat.HLG
            else -> ResolvedFormat.SDR
        }
    }

    /** Any Dolby Vision profile at the lowest level counts. */
    fun hasDvDecoder(decoders: DecoderCapability): Boolean =
        intArrayOf(5, 8, 7, 4, 9).any { decoders.supports(MimeTypes.VIDEO_DOLBY_VISION, it, 1) }

    fun planned(context: Context, mode: HdrMode): ResolvedFormat =
        planned(mode, TvProfile.current(context).hdrTypes, hasDvDecoder(MediaCodecDecoderCapability))
}
