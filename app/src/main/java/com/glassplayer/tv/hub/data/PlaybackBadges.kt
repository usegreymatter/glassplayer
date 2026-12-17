package com.glassplayer.tv.hub.data

import java.util.Locale

internal fun trimmedHz(value: Float): String =
    String.format(Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

/**
 * Truthful frame-rate badge: reports content fps and the display's current refresh rate and
 * makes no claim about matching. Blank when content fps is unknown.
 */
fun formatFrameRateBadge(contentFps: Float, displayHz: Float): String {
    if (!contentFps.isFinite() || contentFps <= 0f) return ""
    val content = "${trimmedHz(contentFps)} content"
    if (!displayHz.isFinite() || displayHz <= 0f) return content
    return "$content · TV ${trimmedHz(displayHz)} Hz"
}

/**
 * MPV HDR badge. PQ/HLG content that is not output as HDR is being tone-mapped to SDR, so say so.
 * Wide-gamut BT.2020 SDR is not HDR and gets no badge unless HDR output is active.
 */
fun mpvHdrBadge(gamma: String, primaries: String, hdrOutputActive: Boolean): String {
    val g = gamma.lowercase()
    val p = primaries.lowercase()
    return when {
        g.contains("pq") || g.contains("st2084") -> if (hdrOutputActive) "HDR10" else "HDR→SDR"
        g.contains("hlg") -> if (hdrOutputActive) "HLG" else "HLG→SDR"
        p.contains("bt.2020") && hdrOutputActive -> "HDR"
        else -> ""
    }
}
