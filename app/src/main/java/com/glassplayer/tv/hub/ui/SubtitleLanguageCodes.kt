package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.LANGUAGE_OPTIONS
import java.util.Locale

/**
 * Maps a language name or code ("Arabic", "ar", "ara") to its two-letter code through the one shared mapping
 * ([LANGUAGE_OPTIONS] aliases, built from ISO_639_2_TO_1). Unknown names use their first two letters.
 */
internal fun mapLanguageNameToCode(targetLang: String): String {
    val key = targetLang.trim().lowercase(Locale.ROOT)
    return LANGUAGE_OPTIONS.firstOrNull { key in it.aliases }?.code
        ?: key.take(2).ifBlank { "en" }
}
