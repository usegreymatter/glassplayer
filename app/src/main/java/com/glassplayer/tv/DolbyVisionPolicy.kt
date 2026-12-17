package com.glassplayer.tv

/** Outcome of the single Dolby Vision playback decision. */
internal enum class DvDecision {
    /** Display AND a decoder both support this DV profile: play DV natively in Media3. */
    PLAY_DV_NATIVE,

    /** DV unsupported but the track has a compatible HEVC base layer (P7, P8.x): play it in Media3 as HDR10/HLG. */
    PLAY_HEVC_BASE,

    /** DV unsupported and no compatible base layer (P5): hand off to MPV. */
    HANDOFF_MPV
}

internal object DolbyVisionPolicy {
    /** Profile 5 has no backward-compatible base layer. Every other DV profile we handle does. */
    private const val PROFILE_NO_BASE_LAYER = 5

    /**
     * Single source of truth. DV support = display supports DV AND a decoder supports the profile.
     */
    fun decide(profile: Int, displayDv: Boolean, decoderDv: Boolean): DvDecision = when {
        displayDv && decoderDv -> DvDecision.PLAY_DV_NATIVE
        profile == PROFILE_NO_BASE_LAYER -> DvDecision.HANDOFF_MPV
        else -> DvDecision.PLAY_HEVC_BASE
    }

    /**
     * Parses a codecs string such as "dvhe.07.06", "dvh1.08.04", "dvav.09.03" into the DV profile
     * number. Returns null if the string is not a DV codec string.
     */
    fun parseProfile(codecs: String?): Int? {
        val first = codecs.orEmpty().trim().lowercase().split(',').first().trim()
        val m = DV_CODEC.matchEntire(first) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    /** Level from the codecs string (e.g. "dvhe.08.06" -> 6), or null. */
    fun parseLevel(codecs: String?): Int? {
        val first = codecs.orEmpty().trim().lowercase().split(',').first().trim()
        return DV_CODEC.matchEntire(first)?.groupValues?.get(2)?.toIntOrNull()
    }

    private val DV_CODEC = Regex("""(?:dvhe|dvh1|dvav|dva1|dav1)\.(\d{1,2})\.(\d{1,2})""")
}
