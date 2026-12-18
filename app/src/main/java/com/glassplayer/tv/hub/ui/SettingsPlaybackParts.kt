package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope

/**
 * The old "Look & Playback" pane is shown as three plain-named sections. Presentation only:
 * each existing row keeps its own state/prefs and is assigned to exactly one part (the "more options"
 * toggle is offered in the two parts that own gated rows). Nothing is added, removed or migrated.
 */
internal enum class PlaybackPart { PICTURE_SOUND, SUBTITLES_LANGUAGE, HELP }

internal object PlaybackParts {
    /** Row key -> the part(s) that show it. Every key used by PlaybackAppPane must be listed here. */
    val rows: Map<String, Set<PlaybackPart>> = mapOf(
        "playback_header" to PlaybackPart.entries.toSet(),
        "everyday_picture" to setOf(PlaybackPart.PICTURE_SOUND),
        "everyday_sound" to setOf(PlaybackPart.PICTURE_SOUND),
        "everyday_voices" to setOf(PlaybackPart.PICTURE_SOUND),
        "everyday_night" to setOf(PlaybackPart.PICTURE_SOUND),
        "everyday_engine" to setOf(PlaybackPart.PICTURE_SOUND),
        "look_toggle" to setOf(PlaybackPart.PICTURE_SOUND),
        "theme_mode" to setOf(PlaybackPart.PICTURE_SOUND),
        "home_layout" to setOf(PlaybackPart.PICTURE_SOUND),
        "cinema_display" to setOf(PlaybackPart.PICTURE_SOUND),
        "wifi_speed_check" to setOf(PlaybackPart.PICTURE_SOUND),
        "more_playback_options_toggle" to setOf(PlaybackPart.PICTURE_SOUND, PlaybackPart.SUBTITLES_LANGUAGE),
        "ambient_screensaver" to setOf(PlaybackPart.PICTURE_SOUND),
        "auto_day_night" to setOf(PlaybackPart.PICTURE_SOUND),
        "hdr_profile" to setOf(PlaybackPart.PICTURE_SOUND),
        "cinema_clarity" to setOf(PlaybackPart.PICTURE_SOUND),
        "hide_cam_streams" to setOf(PlaybackPart.PICTURE_SOUND),
        "play_button_behavior" to setOf(PlaybackPart.PICTURE_SOUND),
        "subtitle_lang" to setOf(PlaybackPart.SUBTITLES_LANGUAGE),
        "audio_lang" to setOf(PlaybackPart.SUBTITLES_LANGUAGE),
        "family_safe_mode" to setOf(PlaybackPart.SUBTITLES_LANGUAGE),
        "watch_region" to setOf(PlaybackPart.SUBTITLES_LANGUAGE),
        "app_updates" to setOf(PlaybackPart.HELP),
        "legal_footer" to setOf(PlaybackPart.HELP)
    )

    fun shows(part: PlaybackPart, key: String): Boolean = rows[key]?.contains(part) == true
}

internal fun playbackPartTitleRes(part: PlaybackPart): Int = when (part) {
    PlaybackPart.PICTURE_SOUND -> R.string.settings_cat_picture_sound
    PlaybackPart.SUBTITLES_LANGUAGE -> R.string.settings_cat_subtitles
    PlaybackPart.HELP -> R.string.settings_cat_help
}

internal fun playbackPartLeadRes(part: PlaybackPart): Int = when (part) {
    PlaybackPart.PICTURE_SOUND -> R.string.settings_lead
    PlaybackPart.SUBTITLES_LANGUAGE -> R.string.settings_subtitles_lead
    PlaybackPart.HELP -> R.string.settings_help_lead
}

internal fun playbackMoreLabelRes(part: PlaybackPart, expanded: Boolean): Int = when {
    expanded -> R.string.settings_more_hide
    part == PlaybackPart.SUBTITLES_LANGUAGE -> R.string.settings_more_subtitles
    else -> R.string.settings_more_picture
}

internal fun onOffRes(on: Boolean): Int = if (on) R.string.settings_value_on else R.string.settings_value_off

internal fun LazyListScope.partItem(
    part: PlaybackPart,
    key: String,
    content: @androidx.compose.runtime.Composable LazyItemScope.() -> Unit
) {
    if (PlaybackParts.shows(part, key)) item(key = key, content = content)
}
