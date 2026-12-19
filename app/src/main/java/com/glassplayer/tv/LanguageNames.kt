package com.glassplayer.tv

import java.util.Locale

/**
 * The ONE language-tag mapping: ISO 639-2 (B and T) three-letter codes -> two-letter codes. [LANGUAGE_OPTIONS] aliases,
 * the HUD pills, the sound-track list and the Settings subtitle row all read it, so no two screens can disagree.
 */
internal val ISO_639_2_TO_1 = mapOf(
    "eng" to "en", "ara" to "ar", "spa" to "es", "fra" to "fr", "fre" to "fr", "deu" to "de", "ger" to "de",
    "ita" to "it", "por" to "pt", "jpn" to "ja", "kor" to "ko", "hin" to "hi", "tur" to "tr", "rus" to "ru",
    "zho" to "zh", "chi" to "zh", "nld" to "nl", "dut" to "nl", "pol" to "pl", "swe" to "sv", "heb" to "he",
    "fas" to "fa", "per" to "fa", "tha" to "th", "vie" to "vi", "ind" to "id", "ukr" to "uk", "ell" to "el",
    "gre" to "el", "ces" to "cs", "cze" to "cs", "ron" to "ro", "rum" to "ro", "hun" to "hu", "dan" to "da",
    "nor" to "no", "fin" to "fi", "tam" to "ta", "tel" to "te", "mal" to "ml", "ben" to "bn", "urd" to "ur",
    "msa" to "ms", "may" to "ms", "bul" to "bg", "hrv" to "hr", "srp" to "sr", "slv" to "sl", "slk" to "sk",
    "slo" to "sk", "est" to "et", "lav" to "lv", "lit" to "lt", "isl" to "is", "ice" to "is", "cat" to "ca"
)

/** A selectable language whose aliases (2-letter code, every 3-letter code, English name) come from [ISO_639_2_TO_1]. */
internal fun languageOption(code: String, label: String): LanguageOption = LanguageOption(
    code = code,
    label = label,
    aliases = setOf(code) + ISO_639_2_TO_1.filterValues { it == code }.keys + label.lowercase(Locale.ROOT)
)

/** "English" for "en"/"eng"; blank when [code] is blank or not a real language ("und", "off"). */
internal fun languageDisplayName(code: String?, inLocale: Locale = Locale.getDefault()): String {
    val c = code.orEmpty().trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
    if (c.isEmpty() || c == "und" || c == "off" || c == "orig") return ""
    val two = ISO_639_2_TO_1[c] ?: c
    val name = Locale.forLanguageTag(two).getDisplayLanguage(inLocale)
    return if (name.isBlank() || name.equals(two, ignoreCase = true)) "" else name.replaceFirstChar { it.titlecase(inLocale) }
}
