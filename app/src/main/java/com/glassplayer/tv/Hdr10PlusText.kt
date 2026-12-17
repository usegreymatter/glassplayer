package com.glassplayer.tv

/**
 * The single shared "does this text say HDR10+" detector (hub tag, title, filename, url, scraper text).
 * Matches HDR10+, HDR10+DV, HDR10Plus, HDR10 Plus, HDR10.Plus, HDR10-Plus, HDR10_Plus and HDR10P
 * (but not e.g. "HDR10Pro"). A match can only ever BLOCK app-driven refresh-rate switches; it never enables one.
 */
private val HDR10_PLUS_REGEX = Regex("(?i)(?<![A-Za-z0-9])HDR10(?:\\+|[\\s._-]?Plus|P(?![A-Za-z]))")

fun isHdr10PlusText(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    // URLs carry "+" / " " percent-encoded.
    val decoded = if (text.contains('%')) text.replace("%2B", "+", ignoreCase = true).replace("%20", " ") else text
    return HDR10_PLUS_REGEX.containsMatchIn(decoded)
}
