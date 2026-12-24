package com.glassplayer.tv

import android.content.Context
import java.util.Locale

/*
 * The one name for an audio or subtitle track. Menu rows and player buttons both read [trackLabels], so they
 * cannot disagree. Codecs, containers and file titles never appear in a label.
 */

/** Resource-backed words used in track labels; English defaults keep [trackLabels] JVM-testable. */
internal data class TrackWords(
    val trackNumber: String = "Track %1\$d",
    val sdh: String = "SDH",
    val forced: String = "Forced",
    val commentary: String = "Commentary",
    val mono: String = "Mono",
    val stereo: String = "Stereo"
)

internal fun Context.trackWords(): TrackWords = TrackWords(
    trackNumber = getString(R.string.player_track_number),
    sdh = getString(R.string.player_track_sdh),
    forced = getString(R.string.player_track_forced),
    commentary = getString(R.string.player_track_commentary),
    mono = getString(R.string.hud_sound_mono),
    stereo = getString(R.string.hud_sound_stereo)
)

internal val SDH_TITLE = Regex("(?i)\\b(sdh|cc|hearing[ ._-]?impaired)\\b")
internal val FORCED_TITLE = Regex("(?i)\\bforced\\b")
internal val COMMENTARY_TITLE = Regex("(?i)\\bcommentary\\b")

/** Full language name for a tag or an English language name; blank when it is neither. */
private fun spokenName(raw: String, locale: Locale): String {
    val tag = raw.trim().lowercase(Locale.ROOT)
    val code = LANGUAGE_OPTIONS.firstOrNull { tag in it.aliases }?.code ?: tag
    return languageDisplayName(code, locale)
}

/** A title names a language only when it is the full English name: "SRT", "SDH" or "sub" are also ISO 639 codes. */
private fun titleLanguageName(title: String, locale: Locale): String {
    val option = LANGUAGE_OPTIONS.firstOrNull { it.label.equals(title.trim(), ignoreCase = true) } ?: return ""
    return languageDisplayName(option.code, locale)
}

private fun layoutName(channels: Int, words: TrackWords): String = when {
    channels <= 0 -> ""
    channels == 1 -> words.mono
    channels == 2 -> words.stereo
    channels == 6 -> "5.1"
    channels == 8 -> "7.1"
    else -> "$channels ch"
}

/**
 * Track id -> label for one list (all audio or all subtitles). The label is the language name, or "Track N".
 * Only tracks that share a name get a differentiator: SDH, Forced, Commentary, channel layout (when it
 * differs inside the group), and "· 2" as the last resort.
 */
internal fun trackLabels(
    tracks: List<MediaTrack>,
    locale: Locale = Locale.getDefault(),
    words: TrackWords = TrackWords()
): Map<Int, String> {
    val named = tracks.mapIndexed { index, track ->
        val name = spokenName(track.lang, locale)
            .ifBlank { titleLanguageName(track.title, locale) }
            .ifBlank { String.format(locale, words.trackNumber, index + 1) }
        name to track
    }
    val labels = LinkedHashMap<Int, String>()
    named.groupBy({ it.first }, { it.second }).forEach { (name, group) ->
        val layoutsDiffer = group.map { layoutName(it.channels, words) }.distinct().size > 1
        val used = HashMap<String, Int>()
        group.forEach { track ->
            val label = if (group.size == 1) name else listOfNotNull(
                name,
                words.sdh.takeIf { track.sdh || SDH_TITLE.containsMatchIn(track.title) },
                words.forced.takeIf { track.forced || FORCED_TITLE.containsMatchIn(track.title) },
                words.commentary.takeIf { COMMENTARY_TITLE.containsMatchIn(track.title) },
                layoutName(track.channels, words).takeIf { layoutsDiffer && it.isNotEmpty() }
            ).joinToString(com.glassplayer.tv.hub.versions.listSeparatorFor(locale))
            val count = (used[label] ?: 0) + 1
            used[label] = count
            labels[track.id] = if (count == 1) label else "$label${com.glassplayer.tv.hub.versions.listSeparatorFor(locale)}$count"
        }
    }
    return labels
}

/** Drops tracks that are identical in everything but their id, keeping the selected copy in the first one's place. */
internal fun dedupeTracks(tracks: List<MediaTrack>): List<MediaTrack> =
    tracks.groupBy { track ->
        val tag = normalizedLang(track.lang)
        track.copy(
            id = 0,
            selected = false,
            lang = ISO_639_2_TO_1[tag] ?: tag,
            title = track.title.trim().lowercase(Locale.ROOT)
        )
    }.values.map { same -> same.firstOrNull { it.selected } ?: same.first() }
