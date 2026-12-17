package com.glassplayer.tv

import androidx.media3.common.MimeTypes

/** Outcome of the single Dolby Vision playback decision. */
internal enum class DvDecision {
    /** Display AND a decoder support this exact (profile, level): play DV natively in Media3. */
    PLAY_DV_NATIVE,

    /** DV unsupported but the profile has a base layer a decoder handles: play it as HDR10/HLG. */
    PLAY_BASE_LAYER,

    /** Anything else (no base layer, no decoder, unparseable codecs): hand off to MPV. */
    HANDOFF_MPV
}

/** [base] is the base-layer codec when [decision] is PLAY_BASE_LAYER, else NONE. */
internal data class DvRoute(val decision: DvDecision, val base: DvBase = DvBase.NONE) {
    /** Mime whose decoders a renderer may offer for this DV track, or null (none). */
    val decoderMime: String?
        get() = when (decision) {
            DvDecision.PLAY_DV_NATIVE -> MimeTypes.VIDEO_DOLBY_VISION
            DvDecision.PLAY_BASE_LAYER -> base.mime
            DvDecision.HANDOFF_MPV -> null
        }
}

internal object DolbyVisionPolicy {
    /**
     * THE decision, used by the renderer, unsupportedMediaReason and the HUD alike. Unparseable
     * profile/level never assumes support: it goes to MPV.
     */
    fun route(codecs: String?, displayDv: Boolean, decoders: DecoderCapability): DvRoute {
        val profile = parseProfile(codecs)
        val level = parseLevel(codecs)
        if (profile == null || level == null) return DvRoute(DvDecision.HANDOFF_MPV)
        if (displayDv && decoders.supports(MimeTypes.VIDEO_DOLBY_VISION, profile, level)) {
            return DvRoute(DvDecision.PLAY_DV_NATIVE)
        }
        val base = dvBaseLayer(profile)
        val baseMime = base.mime
        if (baseMime != null && decoders.supports(baseMime, 0, 0)) {
            return DvRoute(DvDecision.PLAY_BASE_LAYER, base)
        }
        return DvRoute(DvDecision.HANDOFF_MPV)
    }

    /** "dvhe.07.06", "dvh1.08.04", "dvav.09.03", "dav1.10.09" -> DV profile number, else null. */
    fun parseProfile(codecs: String?): Int? =
        DV_CODEC.matchEntire(firstCodec(codecs))?.groupValues?.get(1)?.toIntOrNull()

    /** Level from the codecs string (e.g. "dvhe.08.06" -> 6), or null. */
    fun parseLevel(codecs: String?): Int? =
        DV_CODEC.matchEntire(firstCodec(codecs))?.groupValues?.get(2)?.toIntOrNull()

    private fun firstCodec(codecs: String?) = codecs.orEmpty().trim().lowercase().split(',').first().trim()

    private val DV_CODEC = Regex("""(?:dvhe|dvh1|dvav|dva1|dav1)\.(\d{1,2})\.(\d{1,2})""")
}
