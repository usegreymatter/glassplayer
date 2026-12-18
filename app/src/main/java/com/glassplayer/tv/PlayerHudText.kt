package com.glassplayer.tv

import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import kotlin.math.ceil

/**
 * Pure (JVM-testable) text rules for the player HUD. No Android or Compose types; anything that is
 * user-visible prose comes in as a resource-backed template or label from the composable.
 */

/** Title line + optional year line shown at the top-left of the HUD. [title] is blank when nothing usable is known. */
internal data class HudTitle(val title: String, val year: String?)

private val PLACEHOLDER_TITLES = setOf("now playing", "playing", "glassplayer", "external stream")
private val TRAILING_YEAR = Regex("""^(.*?)[\s(\[.\-]*((?:19|20)\d{2})[\s)\].]*$""")
private val HOST_LIKE = Regex("""^[a-z0-9-]+(\.[a-z0-9-]+)+(:\d+)?$""")
private val QUERY_PAIR = Regex("""[?&][\w.\-]+=""")
private val IPV4_LIKE = Regex("""^\d{1,3}(\.\d{1,3}){3}(:\d+)?$""")
private val COMMON_TLDS = setOf(
    "com", "net", "org", "io", "tv", "me", "co", "xyz", "info", "cc", "to", "ws", "biz", "app", "dev", "cloud",
    "link", "live", "site", "online", "top", "club", "vip", "pro", "fun", "uk", "de", "fr", "ru", "cn", "in",
    "local", "lan"
)

/** True when [raw] looks like a URL, host, query string or IP rather than a title a person would read. */
internal fun looksLikeHostOrQuery(raw: String): Boolean {
    val s = raw.trim()
    if (s.isEmpty()) return false
    if (s.contains("://") || s.startsWith("www.", ignoreCase = true)) return true
    if (QUERY_PAIR.containsMatchIn(s)) return true
    if (IPV4_LIKE.matches(s)) return true
    // Host names are lowercase with a well-known TLD; "Spider.Man" or "Movie.Name.2024" are release names, not hosts.
    if (!s.contains(' ') && s == s.lowercase(Locale.ROOT) && HOST_LIKE.matches(s) &&
        s.substringBefore(':').substringAfterLast('.') in COMMON_TLDS
    ) return true
    return false
}

/**
 * Cleans a file name or path for display: drops query/fragment and directories, the extension,
 * dot/underscore separators and release tags (via [cleanTitle]). Never returns a host or query.
 */
internal fun cleanFileNameForHud(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val noQuery = raw.trim().substringBefore('?').substringBefore('#')
    val segment = noQuery.trimEnd('/').substringAfterLast('/')
    if (looksLikeHostOrQuery(segment)) return ""
    return cleanTitle(segment)
}

/**
 * Resolves the HUD title. [candidates] are tried in order (engine title first, then any file-name fallback).
 * Placeholders ("Now Playing", "GlassPlayer"), hosts and queries are skipped, so a placeholder only survives when
 * no title is known at all (then [HudTitle.title] is blank and the caller shows its own neutral line).
 * A trailing release year ("Dune Part Two 2024", "Dune (2024)") is split off into [HudTitle.year];
 * numbers above [maxYear] ("Blade Runner 2049") stay part of the title.
 */
internal fun resolveHudTitle(candidates: List<String?>, maxYear: Int = LocalDate.now().year + 1): HudTitle {
    for (candidate in candidates) {
        val raw = candidate?.trim().orEmpty()
        if (raw.isEmpty() || raw.lowercase(Locale.ROOT) in PLACEHOLDER_TITLES) continue
        if (looksLikeHostOrQuery(raw)) continue
        val cleaned = if (raw.contains('/') || raw.contains('\\')) cleanFileNameForHud(raw) else cleanTitle(raw).ifBlank { raw }
        if (cleaned.isBlank()) continue
        val match = TRAILING_YEAR.matchEntire(cleaned)
        val year = match?.groupValues?.get(2)?.takeIf { (it.toIntOrNull() ?: Int.MAX_VALUE) <= maxYear }
        val base = match?.groupValues?.get(1)?.trim(' ', '-', '(', '[', '.')?.takeIf { it.length >= 2 }
        return if (year != null && base != null) HudTitle(base, year) else HudTitle(cleaned, null)
    }
    return HudTitle("", null)
}

/**
 * "1 h 12 m left · ends 11:48 pm". [hmTemplate] takes (hours, minutes, endsAt), [mTemplate] takes (minutes, endsAt);
 * both are resource-backed so the wording is localisable. Remaining time is wall-clock (divided by [speed]).
 */
internal fun formatTimeLeftLine(
    remainingSec: Double,
    speed: Double,
    now: LocalTime,
    use24h: Boolean,
    hmTemplate: String,
    mTemplate: String,
    locale: Locale = Locale.getDefault()
): String {
    val wallSec = (remainingSec / speed.coerceAtLeast(0.1)).coerceAtLeast(0.0)
    val totalMin = ceil(wallSec / 60.0).toLong().coerceAtLeast(1L)
    // The one existing "ends at" clock (also used by the paused-frame caption).
    val ends = formatEndsAt(wallSec, use24h, now)
    val h = totalMin / 60
    val m = totalMin % 60
    return if (h > 0) String.format(locale, hmTemplate, h, m, ends) else String.format(locale, mTemplate, m, ends)
}

/** Short quality facts for the top-right corner, e.g. "4K · HDR10 · Atmos". Blank parts are dropped. */
internal fun hudQualityFacts(
    resolutionBadge: String,
    hdrBadge: String,
    audioBadge: String,
    surroundLabel: String
): String {
    val res = resolutionBadge.trim()
    val digits = res.dropLast(1)
    val resolution = if (res.endsWith("P") && digits.isNotEmpty() && digits.all(Char::isDigit)) "${digits}p" else res
    val audio = when {
        audioBadge.contains("ATMOS", ignoreCase = true) -> "Atmos"
        audioBadge.contains("5.1") || audioBadge.contains("7.1") ||
            audioBadge.equals("TRUEHD", ignoreCase = true) ||
            audioBadge.equals("DD+", ignoreCase = true) ||
            audioBadge.equals("DTS", ignoreCase = true) -> surroundLabel
        else -> ""
    }
    return listOf(resolution, hdrBadge.trim(), audio).filter { it.isNotBlank() }.joinToString(" · ")
}

/** ISO 639-2 (B and T) three-letter codes -> two-letter codes, so display names do not depend on JVM/ICU tables. */
private val ISO_639_2_TO_1 = mapOf(
    "eng" to "en", "ara" to "ar", "spa" to "es", "fra" to "fr", "fre" to "fr", "deu" to "de", "ger" to "de",
    "ita" to "it", "por" to "pt", "jpn" to "ja", "kor" to "ko", "hin" to "hi", "tur" to "tr", "rus" to "ru",
    "zho" to "zh", "chi" to "zh", "nld" to "nl", "dut" to "nl", "pol" to "pl", "swe" to "sv", "heb" to "he",
    "fas" to "fa", "per" to "fa", "tha" to "th", "vie" to "vi", "ind" to "id", "ukr" to "uk", "ell" to "el",
    "gre" to "el", "ces" to "cs", "cze" to "cs", "ron" to "ro", "rum" to "ro", "hun" to "hu", "dan" to "da",
    "nor" to "no", "fin" to "fi"
)

/** "English" for "en"/"eng"; blank when [code] is blank or not a real language ("und", "off"). */
internal fun languageDisplayName(code: String?, inLocale: Locale = Locale.getDefault()): String {
    val c = code.orEmpty().trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')
    if (c.isEmpty() || c == "und" || c == "off" || c == "orig") return ""
    val two = ISO_639_2_TO_1[c] ?: c
    val name = Locale.forLanguageTag(two).getDisplayLanguage(inLocale)
    return if (name.isBlank() || name.equals(two, ignoreCase = true)) "" else name.replaceFirstChar { it.titlecase(inLocale) }
}

/** Channel layout from the track's channel count: "Mono", "Stereo", "5.1", "7.1"; blank when unknown or unusual. */
private fun channelLabel(channels: Int, mono: String, stereo: String): String =
    when (channels) { 1 -> mono; 2 -> stereo; 6 -> "5.1"; 8 -> "7.1"; else -> "" }

private fun trackName(track: MediaTrack, inLocale: Locale): String =
    languageDisplayName(track.lang, inLocale)
        .ifBlank { track.title.trim().takeIf { it.isNotEmpty() && !looksLikeHostOrQuery(it) }.orEmpty() }

/**
 * Current-choice text for the Sound pill: language name ("English", plus "5.1"/"7.1" when surround), else the channel
 * layout ("Stereo", "Mono", "5.1", "7.1"), and [fallback] only when nothing at all is known about the track.
 */
internal fun hudAudioChoice(
    track: MediaTrack?,
    fallback: String,
    mono: String,
    stereo: String,
    inLocale: Locale = Locale.getDefault()
): String {
    if (track == null) return fallback
    val name = trackName(track, inLocale)
    val layout = channelLabel(track.channels, mono, stereo)
    if (name.isBlank()) return layout.ifBlank { fallback }
    val surround = layout.takeIf { track.channels > 2 }.orEmpty()
    return listOf(name, surround).filter { it.isNotBlank() }.joinToString(" ")
}

/** Current-choice text for the Subtitles pill: language name, [on] for an active but unnamed track, [off] when none is selected. */
internal fun hudSubtitleChoice(track: MediaTrack?, off: String, inLocale: Locale = Locale.getDefault(), on: String = "On"): String =
    if (track == null) off else trackName(track, inLocale).ifBlank { on }
