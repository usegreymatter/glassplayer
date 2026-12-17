package com.glassplayer.tv

/** Which decoder family the Media3 codec selector hands out for a video/dolby-vision track. */
internal enum class DvDecoderChoice {
    /** The Dolby Vision decoder. */
    DV,

    /** The HEVC decoder (plays the HDR10/HLG base layer). */
    HEVC,

    /** No decoder: P5 without native DV must never reach an HEVC decoder (ICtCp); the engine hands off to MPV. */
    NONE
}

/**
 * Pure decoder choice for the mime-only MediaCodecSelector, kept consistent with [DolbyVisionPolicy.decide].
 * The selector only sees the mime, so the engine records the track's DV profile as [profileHint] as soon
 * as tracks are known; until then the choice is conservative (DV only if every routed profile is decodable).
 */
internal object DolbyVisionSelectorPolicy {
    /** Profiles [DolbyVisionPolicy.decide] may route native on this app's supported hardware. */
    private val ROUTED_PROFILES = listOf(5, 7, 8)

    fun choose(
        profileHint: Int?,
        displayDv: Boolean,
        decoderSupports: (Int) -> Boolean,
        anyDecoderDv: Boolean
    ): DvDecoderChoice {
        if (profileHint != null) {
            return when (DolbyVisionPolicy.decide(profileHint, displayDv, decoderSupports(profileHint))) {
                DvDecision.PLAY_DV_NATIVE -> DvDecoderChoice.DV
                DvDecision.PLAY_HEVC_BASE -> DvDecoderChoice.HEVC
                DvDecision.HANDOFF_MPV -> DvDecoderChoice.NONE
            }
        }
        if (!displayDv || !anyDecoderDv) return DvDecoderChoice.HEVC
        return if (ROUTED_PROFILES.all(decoderSupports)) DvDecoderChoice.DV else DvDecoderChoice.HEVC
    }

    /** True when a decoder [chosen] before the profile was known contradicts the final [decision]. */
    fun contradicts(chosen: DvDecoderChoice?, decision: DvDecision): Boolean = when (decision) {
        DvDecision.PLAY_DV_NATIVE -> chosen != null && chosen != DvDecoderChoice.DV
        DvDecision.PLAY_HEVC_BASE -> chosen != null && chosen != DvDecoderChoice.HEVC
        DvDecision.HANDOFF_MPV -> false
    }
}
