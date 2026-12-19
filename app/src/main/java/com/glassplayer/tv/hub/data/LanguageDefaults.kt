package com.glassplayer.tv.hub.data

import java.io.File
import java.util.Locale

// What the player uses until the user picks a language. An explicit choice always wins over all of this.

/** The app's UI language as a two-letter code (the system and per-app language both set the default locale). */
internal fun uiLanguage(): String = Locale.getDefault().language.lowercase(Locale.ROOT)

/** Unchosen subtitle language: the UI language if the app offers it for subtitles, else English. */
internal fun defaultSubtitleLang(uiLang: String, offered: Set<String>): String =
    uiLang.takeIf { it != SUBTITLE_PREF_OFF && it in offered } ?: "en"

/** English backs up the UI-language default; an explicit choice (global or per show) has no backup. */
internal fun subtitleFallbackLang(userChose: Boolean, preferred: String): String? =
    "en".takeIf { !userChose && preferred != it }

/** The audio language that settings and source ranking report: an explicit choice, else the UI language, else English. */
internal fun resolveAudioLang(stored: String?, uiLang: String): String =
    stored?.takeIf { it.length == 2 } ?: uiLang.takeIf { it.length == 2 } ?: "en"

/**
 * Audio languages to try, in order. A choice wins ("orig" = leave the track alone); with no choice it is the UI
 * language, then the title's original language. Empty means keep the player's own pick.
 */
internal fun audioLanguageOrder(choice: String?, uiLang: String, originalLang: String?): List<String> = when (choice) {
    null -> listOfNotNull(uiLang, originalLang).map { LanguageCodes.normalize(it) }.filter { it.isNotBlank() }.distinct()
    "orig" -> emptyList()
    else -> listOf(choice)
}

/** Tries [langs] in order until [fetch] delivers an existing file; returns it with its language. */
internal suspend fun firstDownloaded(langs: List<String>, fetch: suspend (String) -> File?): Pair<File, String>? =
    langs.firstNotNullOfOrNull { lang -> fetch(lang)?.takeIf { it.exists() }?.let { it to lang } }
