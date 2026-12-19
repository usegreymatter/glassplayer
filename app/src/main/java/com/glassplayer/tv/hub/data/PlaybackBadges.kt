package com.glassplayer.tv.hub.data

import java.util.Locale

internal fun trimmedHz(value: Float): String =
    String.format(Locale.US, "%.3f", value).trimEnd('0').trimEnd('.')

/**
 * Truthful frame-rate badge: reports content fps and the display's current refresh rate and
 * makes no claim about matching. Blank when content fps is unknown.
 */
fun formatFrameRateBadge(contentFps: Float, displayHz: Float, contentPattern: String = "%1\$s content"): String {
    if (!contentFps.isFinite() || contentFps <= 0f) return ""
    val content = String.format(contentPattern, trimmedHz(contentFps))
    if (!displayHz.isFinite() || displayHz <= 0f) return content
    return "$content · TV ${trimmedHz(displayHz)} Hz"
}
