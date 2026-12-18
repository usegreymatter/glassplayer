package com.glassplayer.tv.hub.ui

/** Maps a language name or code ("Arabic", "ar") to its two-letter code; unknown names use their first two letters. */
internal fun mapLanguageNameToCode(targetLang: String): String = when (targetLang.trim().lowercase()) {
    "arabic", "ar" -> "ar"
    "english", "en" -> "en"
    "spanish", "es" -> "es"
    "french", "fr" -> "fr"
    "german", "de" -> "de"
    "japanese", "ja" -> "ja"
    "korean", "ko" -> "ko"
    "italian", "it" -> "it"
    "portuguese", "pt" -> "pt"
    "turkish", "tr" -> "tr"
    else -> targetLang.trim().take(2).lowercase().ifBlank { "en" }
}
