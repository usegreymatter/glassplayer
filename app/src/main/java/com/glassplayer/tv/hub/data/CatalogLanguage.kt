package com.glassplayer.tv.hub.data

/**
 * Language rules for the no-TMDB fallback catalogue. The catalogue may ignore the requested language and
 * carries no title-language field, so titles that are recognisably foreign are screened out here. This is
 * a heuristic: a Spanish title with no Spanish-only character, article or country still looks English.
 */
internal object CatalogLanguage {
    /** `ar` for an Arabic UI, `en` for every other one. */
    fun code(languageTag: String): String =
        if (languageTag.substringBefore('-').equals("ar", ignoreCase = true)) "ar" else "en"

    private val SPANISH_ONLY = Regex("[¿¡ñÑ]")
    private val SPANISH_COUNTRIES = Regex(
        "(?i)\\b(Spain|Mexico|Argentina|Colombia|Chile|Peru|Venezuela|Uruguay|Ecuador|Cuba|Dominican Republic)\\b"
    )
    private val SPANISH_WORDS = Regex(
        "(?i)(?<!\\p{L})(el|la|los|las|del|una|que|mi|tu|sus|por|para|sin|con|y)(?!\\p{L})|[áíóú]"
    )

    /** True when [title] may be shown in a UI whose catalogue language is [ui] (`en` or `ar`). */
    fun titleAllowed(title: String, country: String, ui: String): Boolean {
        val foreignScript = title.indices.any { i ->
            val cp = title.codePointAt(i) // a trailing surrogate is not a letter, so it is skipped
            Character.isLetter(cp) && when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED -> false
                Character.UnicodeScript.ARABIC -> ui != "ar"
                else -> true
            }
        }
        if (foreignScript || SPANISH_ONLY.containsMatchIn(title)) return false
        return !(SPANISH_COUNTRIES.containsMatchIn(country) && SPANISH_WORDS.containsMatchIn(title))
    }
}
