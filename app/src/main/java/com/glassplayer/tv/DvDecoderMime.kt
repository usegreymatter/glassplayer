package com.glassplayer.tv

/** Which decoder family a video/dolby-vision Format gets. */
internal enum class DvDecoderChoice {
    /** The Dolby Vision decoder. */
    DV,

    /** The HEVC decoder (plays the HDR10/HLG base layer). */
    HEVC,

    /** No decoder: P5 without native DV must never reach an HEVC decoder (ICtCp); the engine hands off to MPV. */
    NONE
}

/** Profile assumed when a DV track carries no parsable codecs string (the strictest: no base layer). */
private const val DV_UNKNOWN_PROFILE = 5

/**
 * Single per-Format Dolby Vision decision: codecs string -> profile -> [DolbyVisionPolicy.decide].
 * Used by the decoder lookup (per Format, at selection time) AND by unsupportedMediaReason / HUD,
 * so they cannot disagree.
 */
internal fun dvDecisionForCodecs(
    codecs: String?,
    displayDv: Boolean,
    decoderSupportsProfile: (Int) -> Boolean
): DvDecision {
    val profile = DolbyVisionPolicy.parseProfile(codecs) ?: DV_UNKNOWN_PROFILE
    return DolbyVisionPolicy.decide(profile, displayDv, decoderSupportsProfile(profile))
}

/** Pure: decoder family for a video/dolby-vision Format with [codecs]. */
internal fun dvDecoderMimeFor(
    codecs: String?,
    displayDv: Boolean,
    decoderSupportsProfile: (Int) -> Boolean
): DvDecoderChoice = when (dvDecisionForCodecs(codecs, displayDv, decoderSupportsProfile)) {
    DvDecision.PLAY_DV_NATIVE -> DvDecoderChoice.DV
    DvDecision.PLAY_HEVC_BASE -> DvDecoderChoice.HEVC
    DvDecision.HANDOFF_MPV -> DvDecoderChoice.NONE
}
