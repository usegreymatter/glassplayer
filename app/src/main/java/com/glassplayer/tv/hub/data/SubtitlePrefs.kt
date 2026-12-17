package com.glassplayer.tv.hub.data

/** Stored value meaning "no subtitles". */
const val SUBTITLE_PREF_OFF = "off"

/**
 * Normalises a stored/requested subtitle preference. Returns `"off"` or a two-letter lowercase
 * language code, or null when the value is not acceptable. Single validation point shared by
 * [SecureKeyStore] reads and writes. Language spelling is delegated to [LanguageCodes.normalize]
 * (no second normaliser), so legacy/stored values such as `"ara"` or `"en-US"` resolve to `ar` / `en`
 * instead of being rejected; only the final shape check (two letters) lives here.
 */
fun normalizeSubtitlePref(raw: String?): String? {
    val clean = LanguageCodes.normalize(raw)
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

/**
 * Same as [effectiveSubtitleFetchLang] but with the per-show preference applied first: a per-show Off
 * means nothing is fetched, a valid per-show language wins over the global one, otherwise the global
 * preference decides. The auto-download toggle still gates everything.
 */
fun resolveSubtitleFetchLang(
    showLang: String?,
    showSubtitlesOff: Boolean,
    globalPref: String?,
    autoDownload: Boolean
): String? {
    if (!autoDownload) return null
    if (showSubtitlesOff) return null
    val show = normalizeSubtitlePref(showLang)
    if (show == SUBTITLE_PREF_OFF) return null
    if (show != null) return show
    return effectiveSubtitleFetchLang(globalPref, autoDownload)
}

/** Language code safe to send to subtitle providers: "off"/invalid fall back to [fallback]. */
fun providerSubtitleLang(pref: String?, fallback: String = "en"): String =
    normalizeSubtitlePref(pref)?.takeUnless { it == SUBTITLE_PREF_OFF } ?: fallback

/** Warmed-subtitle cache key: media type, id, season, episode AND language. */
fun warmedSubtitleKey(mediaType: String, tmdbId: Int, season: Int?, episode: Int?, lang: String): String =
    "${mediaType.lowercase()}:$tmdbId:${season ?: 0}:${episode ?: 0}:${lang.trim().lowercase()}"
