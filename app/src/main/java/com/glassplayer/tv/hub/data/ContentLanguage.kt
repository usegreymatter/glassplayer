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
     * TMDB echoes the original title when it has no translation. With [strict] (passive discovery rows only),
     * returns null when the only title available is in a language that is neither English nor the UI language
     * AND the text itself shows it ([looksNonEnglishOrUi]), so same-spelling titles like "Dark" (de) stay.
     * Otherwise the user asked for the item, so any title is returned; null only when both are blank.
     */
    fun pickTitle(
        localized: String,
        original: String,
        originalLanguage: String,
        tag: String,
        strict: Boolean = true
    ): String? {
        val shown = clean(localized)
        val source = clean(original)
        val language = clean(originalLanguage).lowercase(Locale.ROOT)
        val ui = tag.substringBefore('-').lowercase(Locale.ROOT)
        val foreign = strict && language.isNotEmpty() && language != "en" && language != ui
        return if (shown.isNotEmpty()) {
            shown.takeUnless { foreign && it == source && looksNonEnglishOrUi(it, ui) }
        } else {
            source.takeIf { it.isNotEmpty() && !(foreign && looksNonEnglishOrUi(it, ui)) }
        }
    }

    /** True for a letter outside Basic Latin (Arabic is fine in an Arabic UI) or a foreign function word. */
    private fun looksNonEnglishOrUi(text: String, uiLang: String): Boolean =
        text.any { it.isLetter() && it.code > 0x7F && !(uiLang == "ar" && isArabic(it.code)) } ||
            text.lowercase(Locale.ROOT).split(NON_LETTERS).any { it in FOREIGN_WORDS }

    private fun isArabic(code: Int): Boolean = code in 0x0600..0x06FF || code in 0x0750..0x077F ||
        code in 0x08A0..0x08FF || code in 0xFB50..0xFDFF || code in 0xFE70..0xFEFF

    private val NON_LETTERS = Regex("""[^\p{L}]+""")

    /** Common Spanish/French/German/Portuguese/Italian function words. */
    private val FOREIGN_WORDS = setOf(
        "en", "de", "del", "la", "las", "el", "los", "le", "les", "un", "une", "der", "die", "das", "und",
        "il", "di", "da", "nombre", "otro", "otra", "para", "por", "con", "sin", "du", "des", "et", "ein",
        "eine", "mit", "nicht", "uma", "dos"
    )

    /** Android's `optString` turns a JSON null into the text "null". */
    private fun clean(value: String): String = if (value.isBlank() || value == "null") "" else value
}
