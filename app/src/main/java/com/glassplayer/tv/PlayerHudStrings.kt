package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext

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
    val labelOtherVersions: String,
    val labelSettings: String,
    val cdSubtitlesTemplate: String,
    val cdSoundTemplate: String,
    val labelMono: String,
    val labelStereo: String,
    val labelSubtitlesOn: String
) {
    /** Sound pill text for the selected audio track (language, else channel layout, else plain "Sound"). */
    fun soundChoice(track: MediaTrack?): String = hudAudioChoice(track, labelSound, labelMono, labelStereo)

    /** Subtitles pill text for the selected subtitle track (language, else "On", else "Off"). */
    fun subtitleChoice(track: MediaTrack?): String = hudSubtitleChoice(track, labelSubtitlesOff, labelSubtitlesOn)
}

/** Remembered per [LocalConfiguration] so a locale change re-resolves it and nothing else does. */
@Composable
internal fun rememberPlayerHudStrings(): PlayerHudStrings {
    val resources = LocalContext.current.resources
    val configuration = LocalConfiguration.current
    return remember(configuration) {
        PlayerHudStrings(
            toastNoOtherVersions = resources.getString(R.string.sheet_version_helper_none),
            timeLeftHmTemplate = resources.getString(R.string.hud_time_left_hm),
            timeLeftMTemplate = resources.getString(R.string.hud_time_left_m),
            timeLeftUnknown = resources.getString(R.string.hud_time_left_unknown),
            labelPlay = resources.getString(R.string.hud_pill_play),
            labelPause = resources.getString(R.string.hud_pill_pause),
            labelSubtitlesOff = resources.getString(R.string.settings_value_off),
            labelSound = resources.getString(R.string.hud_pill_sound),
            labelOtherVersions = resources.getString(R.string.hud_pill_other_versions),
            labelSettings = resources.getString(R.string.settings_title),
            cdSubtitlesTemplate = resources.getString(R.string.hud_cd_subtitles),
            cdSoundTemplate = resources.getString(R.string.hud_cd_sound),
            labelMono = resources.getString(R.string.hud_sound_mono),
            labelStereo = resources.getString(R.string.hud_sound_stereo),
            labelSubtitlesOn = resources.getString(R.string.settings_value_on)
        )
    }
}
