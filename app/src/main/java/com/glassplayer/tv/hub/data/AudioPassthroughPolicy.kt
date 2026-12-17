package com.glassplayer.tv.hub.data

/**
 * libmpv `audio-spdif` list: only formats the TV accepts, in stable order.
 * Empty when passthrough is off or nothing is accepted (including an unknown TV) -> PCM decode,
 * which is always audible.
 */
fun mpvSpdifList(passthroughEnabled: Boolean, accepted: Set<String>): String {
    if (!passthroughEnabled || accepted.isEmpty()) return ""
    // Atmos (eac3-joc) is carried on an E-AC-3 stream; mpv only knows "eac3".
    val names = if ("eac3-joc" in accepted) accepted + "eac3" else accepted
    return TvProfile.PASSTHROUGH_ORDER.filter { it in names }.joinToString(",")
}
