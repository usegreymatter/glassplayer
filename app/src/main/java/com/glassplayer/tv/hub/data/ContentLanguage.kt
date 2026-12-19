package com.glassplayer.tv.hub.data

import java.util.Locale

/**
 * Metadata language for TMDB and Cinemeta requests.
 *
 * Root cause this replaces: TMDB requests carried NO `language` parameter (so titles/overviews came
 * back in whatever TMDB defaults to, falling back to the ORIGINAL title, e.g. a Spanish one on an
 * English profile) and the response caches were keyed by path+params only, so a body fetched in one
 * language was served for any other. Language is now an explicit request parameter AND part of
 * every cache key. Supported content languages are EN and AR; anything else maps to English.
 */
internal object ContentLanguage {
    /** TMDB `language` tag for the app/profile locale: `ar` or `en-US`. */
    fun tag(locale: Locale = Locale.getDefault()): String =
        if (locale.language.equals("ar", ignoreCase = true)) "ar" else "en-US"

    /** [params] plus `language=[tag]` (a caller-supplied `language` always wins). Order preserved. */
    fun withLanguage(params: Map<String, String>, tag: String): Map<String, String> =
        if ("language" in params) params else LinkedHashMap(params).also { it["language"] = tag }

    /**
     * TMDB echoes the original title when it has no translation. Returns null when the only title available is
     * in a language that is neither English nor the UI language.
     */
    fun pickTitle(localized: String, original: String, originalLanguage: String, tag: String): String? {
        val ui = tag.substringBefore('-').lowercase()
        val foreign = originalLanguage.isNotBlank() && originalLanguage != "en" && originalLanguage != ui
        return if (localized.isNotBlank()) {
            localized.takeUnless { foreign && it == original }
        } else {
            original.takeIf { it.isNotBlank() && !foreign }
        }
    }
}
