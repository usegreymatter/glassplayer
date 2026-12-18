package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.ScraperStream

/**
 * Cached / uncached evidence in an addon's text. Reads name + title + source + filename + bingeGroup.
 *
 * Precedence: an explicit uncached statement ("uncached", "not cached", "[RD download]") always wins; a status
 * glyph or queue word means uncached only when nothing says cached. Never log the text passed here.
 */
object UncachedMarkers {
    private val EXPLICIT = Regex(
        "(?i)(?:\\b(?:rd|ad|tb|pm)[\\s_-]+download\\b|\\buncached\\b|\\bnot[\\s_-]+cached\\b|\\bdownload[\\s_-]+to[\\s_-]+debrid\\b)"
    )
    private val HINT = Regex(
        "(?i)(?:⏳|⬇\\uFE0F?|📥|☁\\uFE0F?|❌|🔴|🔎|⚪|🟡|🟠|❓|🐢|💤|🔄|\\bnot[\\s_-]+ready\\b|\\bdownload[\\s_-]+in[\\s_-]+progress\\b|\\bqueued\\b|\\[dl\\])"
    )
    private val CACHED = Regex("(?i)(?:⚡|(?<![a-z0-9])(?:rd|ad|tb|pm|dl|en)\\+|(?<!not[\\s_-])\\b(?:cached|instant)\\b)")
    private val SPACES = Regex("\\s+")

    fun isUncached(stream: ScraperStream): Boolean {
        val text = listOfNotNull(stream.name, stream.title, stream.source, stream.filename, stream.bingeGroup)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace(SPACES, " ")
        if (EXPLICIT.containsMatchIn(text)) return true
        return HINT.containsMatchIn(text) && !CACHED.containsMatchIn(text)
    }
}
