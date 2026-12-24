package com.glassplayer.tv.hub.ui

/*
 * Kids Mode never shows downloaded or release file names. One rule per kind of text; every display point uses
 * these. Adults get the raw text back unchanged.
 */

/** Online subtitle row: "Subtitle 1 · Arabic" instead of the downloaded name. */
internal fun kidsSubtitleLabel(
    kids: Boolean,
    raw: String,
    numbered: String,
    languageName: String,
    separator: String
): String = if (!kids) raw else listOf(numbered, languageName).filter { it.isNotBlank() }.joinToString(separator)

/** External audio taken from another release. */
internal fun kidsAudioLabel(kids: Boolean, raw: String, neutral: String): String = if (kids) neutral else raw

/** A source named in a toast. */
internal fun kidsSourceName(kids: Boolean, raw: String, neutral: String): String = if (kids) neutral else raw

/** Chapter / IntroDB segment name; blank makes the player use its own "Intro" / "Recap". */
internal fun kidsSkipTitle(kids: Boolean, raw: String): String = if (kids) "" else raw

/** The file-name line of a source row; null draws nothing. The item keeps its raw name for audio and identity. */
internal fun shownFileName(kids: Boolean, raw: String): String? = raw.takeUnless { kids }
