package com.glassplayer.tv.hub.data

/** Stored value meaning "no subtitles". */
const val SUBTITLE_PREF_OFF = "off"

/**
 * Normalises a stored/requested subtitle preference. Returns `"off"` or a two-letter lowercase
 * language code, or null when the value is not acceptable. Single validation point shared by
 * [SecureKeyStore] reads and writes.
 */
fun normalizeSubtitlePref(raw: String?): String? {
    val clean = raw?.trim()?.lowercase() ?: return null
    if (clean == SUBTITLE_PREF_OFF) return clean
    return clean.takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
}

/**
 * Language to prefetch/launch-download subtitles for, or null when nothing should be fetched
 * (preference is off/invalid, or the auto-download toggle is disabled).
 */
fun effectiveSubtitleFetchLang(storedPref: String?, autoDownload: Boolean): String? {
    if (!autoDownload) return null
    val pref = normalizeSubtitlePref(storedPref) ?: return null
    return pref.takeUnless { it == SUBTITLE_PREF_OFF }
}

/** Warmed-subtitle cache key: media type, id, season, episode AND language. */
fun warmedSubtitleKey(mediaType: String, tmdbId: Int, season: Int?, episode: Int?, lang: String): String =
    "${mediaType.lowercase()}:$tmdbId:${season ?: 0}:${episode ?: 0}:${lang.trim().lowercase()}"
