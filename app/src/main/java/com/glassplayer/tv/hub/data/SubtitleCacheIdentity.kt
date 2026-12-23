package com.glassplayer.tv.hub.data

import java.io.File
import java.security.MessageDigest

private val SUBTITLE_LANG_ALIASES: Map<String, String> = mapOf(
    "ar" to "ar", "ara" to "ar", "arab" to "ar", "arabic" to "ar", "العربية" to "ar",
    "en" to "en", "eng" to "en", "english" to "en",
    "es" to "es", "spa" to "es", "spanish" to "es", "español" to "es",
    "fr" to "fr", "fra" to "fr", "fre" to "fr", "french" to "fr", "français" to "fr",
    "de" to "de", "deu" to "de", "ger" to "de", "german" to "de", "deutsch" to "de",
    "tr" to "tr", "tur" to "tr", "turkish" to "tr", "türkçe" to "tr",
    "pt" to "pt", "por" to "pt", "portuguese" to "pt", "português" to "pt",
    "it" to "it", "ita" to "it", "italian" to "it", "italiano" to "it",
    "ru" to "ru", "rus" to "ru", "russian" to "ru",
    "ja" to "ja", "jpn" to "ja", "japanese" to "ja",
    "ko" to "ko", "kor" to "ko", "korean" to "ko",
    "zh" to "zh", "zho" to "zh", "chi" to "zh", "chinese" to "zh",
    "hi" to "hi", "hin" to "hi", "hindi" to "hi",
    "nl" to "nl", "nld" to "nl", "dut" to "nl", "dutch" to "nl",
    "pl" to "pl", "pol" to "pl", "polish" to "pl",
    "sv" to "sv", "swe" to "sv", "swedish" to "sv",
    "da" to "da", "dan" to "da", "danish" to "da",
    "no" to "no", "nor" to "no", "nob" to "no", "nno" to "no", "norwegian" to "no",
    "fi" to "fi", "fin" to "fi", "finnish" to "fi",
    "cs" to "cs", "ces" to "cs", "cze" to "cs", "czech" to "cs",
    "el" to "el", "ell" to "el", "gre" to "el", "greek" to "el",
    "he" to "he", "heb" to "he", "hebrew" to "he",
    "id" to "id", "ind" to "id", "indonesian" to "id",
    "fa" to "fa", "fas" to "fa", "per" to "fa", "persian" to "fa", "farsi" to "fa",
    "ur" to "ur", "urd" to "ur", "urdu" to "ur",
    "uk" to "uk", "ukr" to "uk", "ukrainian" to "uk",
    "ro" to "ro", "ron" to "ro", "rum" to "ro", "romanian" to "ro",
    "hu" to "hu", "hun" to "hu", "hungarian" to "hu",
    "th" to "th", "tha" to "th", "thai" to "th",
    "vi" to "vi", "vie" to "vi", "vietnamese" to "vi"
)

private val SAFE_PREFIX_REGEX = Regex("[^A-Za-z0-9_-]")

/** Normalizes provider language values ("arabic", "AR", "ara", "ar-SA") to a canonical lowercase code. */
internal fun normalizeSubtitleLang(raw: String?): String {
    val clean = raw?.trim()?.lowercase().orEmpty()
    if (clean.isEmpty() || clean == "off" || clean == "null") return ""
    SUBTITLE_LANG_ALIASES[clean]?.let { return it }
    val base = clean.substringBefore('-').substringBefore('_').trim()
    SUBTITLE_LANG_ALIASES[base]?.let { return it }
    return base.replace(SAFE_PREFIX_REGEX, "_").trim('_').take(12)
}

/** Prefers the language actually delivered by the provider; never lets an override relabel a known language. */
internal fun resolveDeliveredLang(candidateLang: String?, fallbackLang: String? = null): String {
    val delivered = normalizeSubtitleLang(candidateLang)
    if (delivered.isNotEmpty()) return delivered
    val fallback = normalizeSubtitleLang(fallbackLang)
    return fallback.ifEmpty { "en" }
}

/** Returns true iff [candidateLang] matches one of [requestedLangs] (or all languages are requested). */
internal fun subtitleLangMatches(candidateLang: String, requestedLangs: Set<String>): Boolean {
    if (requestedLangs.isEmpty() || "all" in requestedLangs) return true
    val cand = normalizeSubtitleLang(candidateLang)
    return cand.isNotEmpty() && cand in requestedLangs
}

internal fun shortHash(raw: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    val chars = CharArray(12)
    val hex = "0123456789abcdef"
    for (i in 0 until 6) {
        val b = digest[i].toInt() and 0xFF
        chars[i * 2] = hex[b ushr 4]
        chars[i * 2 + 1] = hex[b and 0x0F]
    }
    return String(chars)
}

/** Human-readable prefix (capped) plus short SHA-256 hash of the raw un-truncated [rawKey]. */
internal fun hashedCachePrefix(rawKey: String): String {
    val clean = rawKey.replace(SAFE_PREFIX_REGEX, "_").trim('_').take(36).ifEmpty { "sub" }
    return "${clean}_${shortHash(rawKey)}"
}

/** Unambiguous candidate identity hash covering provider source, candidate id, and download URL. */
internal fun candidateCacheSuffix(source: String, id: String, downloadUrl: String): String =
    shortHash("${source.trim().lowercase()}\u0000${id.trim()}\u0000${downloadUrl.trim()}")

/**
 * Unambiguous subtitle cache key over media type, id kind + full value (or full title / url),
 * season, and episode. Never collapses ID-less picks onto a shared `"live"` key.
 */
internal fun subtitleCacheKey(
    imdbId: String? = null,
    tmdbId: Int? = null,
    title: String? = null,
    mediaType: String = "movie",
    season: Int? = null,
    episode: Int? = null,
    fallbackUrl: String? = null
): String {
    val normType = if (mediaType.equals("tv", ignoreCase = true) || (season != null && episode != null)) {
        "tv"
    } else {
        "movie"
    }
    val cleanImdb = imdbId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() }
    val cleanUrl = fallbackUrl?.trim()?.takeIf { it.isNotEmpty() }
    val (idKind, idValue) = when {
        cleanImdb != null -> "imdb" to cleanImdb
        tmdbId != null && tmdbId > 0 -> "tmdb" to tmdbId.toString()
        cleanTitle != null -> "title" to cleanTitle
        cleanUrl != null -> "url" to cleanUrl
        else -> "untitled" to "none"
    }
    val raw = buildString {
        append(normType).append('\u0000')
        append(idKind).append('\u0000')
        append(idValue).append('\u0000')
        append(season?.toString().orEmpty()).append('\u0000')
        append(episode?.toString().orEmpty())
    }
    val epPart = if (normType == "tv" && (season != null || episode != null)) {
        "_s${season ?: 0}e${episode ?: 0}"
    } else {
        ""
    }
    val readable = "${normType}_${idValue.replace(SAFE_PREFIX_REGEX, "_").trim('_').take(24)}$epPart"
    return "${readable}_${shortHash(raw)}"
}

/**
 * Finds an already-cached versioned subtitle in [cacheDir] matching [keyPrefix] and [normLang]
 * across any supported subtitle extension, ignoring temp files and other languages.
 */
internal fun findCachedSubtitleForRequest(
    cacheDir: File,
    keyPrefix: String,
    normLang: String,
    versionSuffix: String,
    extensions: List<String>
): File? {
    val lang = normalizeSubtitleLang(normLang)
    if (lang.isEmpty() || !cacheDir.isDirectory) return null
    val matchPrefix = "${keyPrefix}_${lang}_"
    return cacheDir.listFiles()?.firstOrNull { f ->
        if (!f.isFile || f.length() <= 64) return@firstOrNull false
        val name = f.name
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in extensions) return@firstOrNull false
        val stem = name.dropLast(ext.length + 1)
        stem.startsWith(matchPrefix) && stem.endsWith(versionSuffix)
    }
}
