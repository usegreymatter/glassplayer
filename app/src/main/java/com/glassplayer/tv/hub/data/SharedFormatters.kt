package com.glassplayer.tv.hub.data

import java.util.Locale

/**
 * Shared ISO-639-1 / ISO-639-2 language-code normalization and track-matching utilities.
 */
object LanguageCodes {

    private val CANONICAL_ALIASES: Map<String, Set<String>> = mapOf(
        "en" to setOf("en", "eng", "english"),
        "ar" to setOf("ar", "ara", "arabic"),
        "es" to setOf("es", "spa", "spanish"),
        "fr" to setOf("fr", "fra", "fre", "french"),
        "de" to setOf("de", "deu", "ger", "german"),
        "tr" to setOf("tr", "tur", "turkish"),
        "hi" to setOf("hi", "hin", "hindi"),
        "ja" to setOf("ja", "jpn", "japanese"),
        "ko" to setOf("ko", "kor", "korean"),
        "it" to setOf("it", "ita", "italian"),
        "pt" to setOf("pt", "por", "portuguese"),
        "ru" to setOf("ru", "rus", "russian"),
        "zh" to setOf("zh", "zho", "chi", "chinese"),
        "pl" to setOf("pl", "pol", "polish")
    )

    private val ALIAS_TO_CANONICAL: Map<String, String> = buildMap {
        for ((canonical, aliases) in CANONICAL_ALIASES) {
            for (alias in aliases) {
                put(alias, canonical)
            }
        }
    }

    private val WORD_SPLIT_REGEX = Regex("[^a-z]+")

    /**
     * Normalizes a raw language tag (ISO-639-1, ISO-639-2/T, ISO-639-2/B, English name, or BCP-47
     * tag such as `"en-US"` / `"zh_CN"`) into its canonical lowercase 2-letter ISO-639-1 code, or
     * returns the cleaned lowercase base tag when unmapped (e.g. `"orig"`, `"off"`, `"sv"`).
     * Returns `""` for null or blank inputs.
     */
    fun normalize(raw: String?): String {
        val cleaned = raw.orEmpty()
            .trim()
            .lowercase(Locale.US)
            .substringBefore('-')
            .substringBefore('_')
        if (cleaned.isEmpty()) return ""
        return ALIAS_TO_CANONICAL[cleaned] ?: cleaned
    }

    /**
     * Returns `true` if a media track with [trackLang] and optional display [trackTitle] matches
     * [targetCode] (resolving ISO-639-1/2 and language-name aliases).
     *
     * When [trackLang] is present and not `"und"`/`"unknown"`, matching is strictly based on the
     * normalized [trackLang]. When [trackLang] is blank or undetermined, falls back to matching
     * [trackTitle] against the target code or its 3+ letter language aliases (word-bounded) so
     * short 2-letter words in titles never trigger false positives.
     */
    fun matches(trackLang: String?, trackTitle: String?, targetCode: String): Boolean {
        val target = normalize(targetCode)
        if (target.isEmpty() || target == "off" || target == "orig") return false

        val normalizedTrackLang = normalize(trackLang)
        if (normalizedTrackLang.isNotEmpty() && normalizedTrackLang != "und" && normalizedTrackLang != "unknown") {
            return normalizedTrackLang == target
        }

        val rawTitle = trackTitle?.trim().orEmpty()
        if (rawTitle.isEmpty()) return false
        if (normalize(rawTitle) == target) return true

        val titleAliases = CANONICAL_ALIASES[target]?.filter { it.length >= 3 }.orEmpty()
        if (titleAliases.isEmpty()) return false
        val tokens = rawTitle.lowercase(Locale.US).split(WORD_SPLIT_REGEX)
        return tokens.any { it in titleAliases }
    }
}

/**
 * Shared playback timestamp formatting helpers.
 */
object TimeFormat {

    /**
     * Formats a playback position or duration in seconds as `H:MM:SS` when >= 1 hour,
     * or `MM:SS` when under 1 hour. Negative, NaN, or infinite values are clamped to `00:00`.
     */
    fun formatPlaybackTimestamp(seconds: Double): String {
        val total = if (!seconds.isFinite() || seconds <= 0.0) 0L else seconds.toLong()
        return formatSeconds(total)
    }

    /**
     * Formats a playback position or duration in whole seconds as `H:MM:SS` when >= 1 hour,
     * or `MM:SS` when under 1 hour. Negative values are clamped to `00:00`.
     */
    fun formatPlaybackTimestamp(seconds: Int): String =
        formatSeconds(seconds.coerceAtLeast(0).toLong())

    private fun formatSeconds(totalSeconds: Long): String {
        val h = totalSeconds / 3600L
        val m = (totalSeconds % 3600L) / 60L
        val s = totalSeconds % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }
}
