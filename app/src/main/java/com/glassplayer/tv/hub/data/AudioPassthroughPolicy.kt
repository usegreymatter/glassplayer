package com.glassplayer.tv.hub.data

/**
 * libmpv `audio-spdif` list: only formats the TV accepts, in stable order.
 * Empty when passthrough is off or nothing is accepted (including an unknown TV) -> PCM decode,
 * which is always audible.
 */
fun mpvSpdifList(passthroughEnabled: Boolean, accepted: Set<String>): String {
    if (!passthroughEnabled || accepted.isEmpty()) return ""
    return TvProfile.PASSTHROUGH_ORDER.filter { it in accepted }.joinToString(",")
}
