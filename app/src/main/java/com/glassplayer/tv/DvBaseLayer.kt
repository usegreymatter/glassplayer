package com.glassplayer.tv

/** Backward-compatible base-layer codec carried under a Dolby Vision profile. */
internal enum class DvBase(val mime: String?) {
    NONE(null),
    HEVC("video/hevc"),
    AVC("video/avc"),
    AV1("video/av01")
}

/**
 * The ONE profile -> base-layer table. P5 (and the legacy/unknown profiles 1/3/4/6) have no
 * backward-compatible base layer; anything not listed is NONE so it can only go to MPV.
 */
internal fun dvBaseLayer(profile: Int): DvBase = when (profile) {
    7, 8 -> DvBase.HEVC
    9 -> DvBase.AVC
    10 -> DvBase.AV1
    else -> DvBase.NONE
}
