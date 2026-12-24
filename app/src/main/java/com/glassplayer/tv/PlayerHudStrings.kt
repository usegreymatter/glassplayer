package com.glassplayer.tv

import android.content.res.Resources
import android.view.View
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

/*
 * Player overlay strings, kept OUT of the MinimalGlassOverlay composable body on purpose:
 * that function is so large that every extra local pushes its dex register count toward the 256 limit,
 * and ART's verifier then rejects the class (VerifyError "copy1 ... MutableState"). One holder object
 * here costs the overlay one local instead of ~15.
 */

/** Every plain-words string the HUD pills / settings toast need, resolved once per locale/configuration. */
@Immutable
internal data class PlayerHudStrings(
    val toastNoOtherVersions: String,
    val timeLeftHmTemplate: String,
    val timeLeftMTemplate: String,
    val timeLeftUnknown: String,
    val labelPlay: String,
    val labelPause: String,
    val labelSubtitlesOff: String,
    val labelSound: String,
    val labelSettings: String,
    val cdSubtitlesTemplate: String,
    val cdSoundTemplate: String,
    val trackWords: TrackWords,
    val resources: Resources,
    val pauseWords: PauseWords,
    /** Letter spacing for small capital headings; 0 under RTL because tracking breaks Arabic letter joining. */
    val headingSpacingSp: Float,
    val kidsViewer: Boolean = false
) {
    /** Any other overlay string, resolved through this holder so the overlay needs no extra locals. */
    fun text(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)

    val locale: Locale get() = resources.configuration.locales[0]

    /** Chapter titles are data; only a missing title or the built-in "Intro"/"Recap" placeholder is translated. */
    fun skippedName(segment: SkippableSegment): String {
        val title = com.glassplayer.tv.hub.ui.kidsSkipTitle(kidsViewer, segment.title)
        val placeholder = title.isBlank() || title.equals("Intro", ignoreCase = true) || title.equals("Recap", ignoreCase = true)
        if (!placeholder) return title
        return text(if (segment.kind == SkipSegmentKind.RECAP) R.string.player_recap else R.string.player_intro)
    }

    /** Name toasted after a chapter jump; a missing one is numbered for everyone. */
    fun chapterTitle(index: Int, raw: String): String =
        shownChapterTitle(kidsViewer || raw.isBlank(), index, raw) { text(R.string.player_chapter_number, it) }

    /** Scrub-preview name of the chapter at [sec]. */
    fun chapterAt(chapters: List<MediaChapter>, sec: Double): String? {
        val index = chapters.indexOfLast { it.timeSec <= sec }
        if (index < 0) return null
        return shownChapterTitle(kidsViewer, index, chapters[index].title) { text(R.string.player_chapter_number, it) }
    }

    /** Sound pill text: the selected audio track's menu label, else plain "Sound". */
    fun soundChoice(tracks: List<MediaTrack>): String = hudTrackChoice(tracks, labelSound, trackWords, locale)

    /** Subtitles pill text: the selected subtitle track's menu label, else "Off". */
    fun subtitleChoice(tracks: List<MediaTrack>): String = hudTrackChoice(tracks, labelSubtitlesOff, trackWords, locale)
}

/** Remembered per [LocalConfiguration] so a locale change re-resolves it and nothing else does. */
@Composable
internal fun rememberPlayerHudStrings(): PlayerHudStrings {
    val context = LocalContext.current
    val resources = context.resources
    val configuration = LocalConfiguration.current
    val kids = com.glassplayer.tv.hub.ui.LocalKidsViewer.current
    val strings = remember(configuration) {
        PlayerHudStrings(
            toastNoOtherVersions = resources.getString(R.string.sheet_version_helper_none),
            timeLeftHmTemplate = resources.getString(R.string.hud_time_left_hm),
            timeLeftMTemplate = resources.getString(R.string.hud_time_left_m),
            timeLeftUnknown = resources.getString(R.string.hud_time_left_unknown),
            labelPlay = resources.getString(R.string.hud_pill_play),
            labelPause = resources.getString(R.string.hud_pill_pause),
            labelSubtitlesOff = resources.getString(R.string.settings_value_off),
            labelSound = resources.getString(R.string.hud_pill_sound),
            labelSettings = resources.getString(R.string.settings_title),
            cdSubtitlesTemplate = resources.getString(R.string.hud_cd_subtitles),
            cdSoundTemplate = resources.getString(R.string.hud_cd_sound),
            trackWords = context.trackWords(),
            resources = resources,
            pauseWords = context.pauseWords(),
            headingSpacingSp = if (configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) 0f else 1.4f
        )
    }
    return remember(strings, kids) { if (kids) strings.copy(kidsViewer = true) else strings }
}
