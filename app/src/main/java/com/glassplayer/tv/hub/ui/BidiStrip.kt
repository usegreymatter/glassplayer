package com.glassplayer.tv.hub.ui

/** Unicode directional isolate controls: LRI, RLI, FSI, PDI. */
private val BIDI_ISOLATES = '\u2066'..'\u2069'

/**
 * True when a browse heading begins with a chip [label]. Localized headings may wrap the label in
 * directional isolates, so leading isolates, and isolates or spaces around the label, are ignored.
 */
internal fun String.headingStartsWith(label: String, ignoreCase: Boolean = true): Boolean =
    trimStart { it in BIDI_ISOLATES }
        .startsWith(label.trim { it.isWhitespace() || it in BIDI_ISOLATES }, ignoreCase)
