package com.glassplayer.tv

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.SkipCategory
import java.util.Locale

/** The UI language the app is currently drawn in. */
@Composable
internal fun uiLocale(): Locale = LocalConfiguration.current.locales[0]

/** Small-capital heading tracking; none under RTL because it breaks Arabic letter joining. */
@Composable
internal fun headingSpacing(): TextUnit =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0.sp else 1.4.sp

/** Picker label for a subtitle language, in the UI language: "English (en)" / "العربية (ar)". */
internal fun onlineSubLanguageText(code: String, locale: Locale, allLabel: String): String =
    if (code == "all") allLabel else "${languageDisplayName(code, locale)} (\u2066$code\u2069)"

/*
 * Localised wording for the player's pure formatters. Each holder has English defaults so the formatters stay
 * JVM-testable; on-screen callers always pass the resource-backed holder built from a Context below.
 */

/** Sound-track names, lip-sync status, output badges and the "Source -> Output" line. */
data class AudioWords(
    val originalAudio: String = "Original Audio",
    val monoLayout: String = "Mono",
    val atmosSurround: String = "Cinema Surround (Dolby Atmos)",
    val clearStereo: String = "Clear Stereo (2.0)",
    val clearMono: String = "Clear Mono",
    val losslessTrueHd: String = "Studio Lossless (TrueHD)",
    val losslessDtsHd: String = "Studio Lossless (DTS-HD)",
    val lossless: String = "Studio Lossless",
    val homeSurroundLayout: String = "Home Theater Surround (%1\$s)",
    val homeSurround: String = "Home Theater Surround",
    val standardAudio: String = "Standard Audio",
    val bestQuality: String = "Best Quality",
    val inSyncZero: String = "In Sync (0 ms)",
    val shiftedLater: String = "Shifted %1\$dms later (fixes early sound)",
    val shiftedEarlier: String = "Shifted %1\$dms earlier (fixes late sound)",
    val tvSpeakersOutput: String = "TV Speakers",
    val bluetooth: String = "Bluetooth",
    val soundbarHdmi: String = "Soundbar / HDMI",
    val headphones: String = "Headphones",
    val usbOutput: String = "USB Audio",
    val badgeInSync: String = "%1\$s · In Sync",
    val badgeAutoSaved: String = "Auto-saved for %1\$s (%2\$s)",
    val msEarlier: String = "%1\$dms earlier",
    val msLater: String = "%1\$dms later",
    val routeLine: String = "Source: %1\$s -> Output: %2\$s",
    val routeBitstream: String = "%1\$s (%2\$s bitstream)",
    val routeTv: String = "TV",
    val routeTvSpeakers: String = "TV speakers",
    val routeSoundbar: String = "Soundbar",
    val routeReceiver: String = "Receiver",
    val routeUsb: String = "USB audio",
    val routeUnknown: String = "Audio output",
    val genericAudio: String = "Audio",
    val channelMono: String = "mono",
    val channelStereo: String = "stereo"
) {
    fun outputName(type: AudioOutputType): String = when (type) {
        AudioOutputType.TV_SPEAKERS -> tvSpeakersOutput
        AudioOutputType.BLUETOOTH -> bluetooth
        AudioOutputType.HDMI_AVR -> soundbarHdmi
        AudioOutputType.WIRED_HEADPHONES -> headphones
        AudioOutputType.USB_AUDIO -> usbOutput
    }
}

internal fun Context.audioWords(): AudioWords = AudioWords(
    originalAudio = getString(R.string.player_original_audio),
    monoLayout = getString(R.string.hud_sound_mono),
    atmosSurround = getString(R.string.player_quality_atmos),
    clearStereo = getString(R.string.player_quality_stereo),
    clearMono = getString(R.string.player_quality_mono),
    losslessTrueHd = getString(R.string.player_quality_truehd),
    losslessDtsHd = getString(R.string.player_quality_dtshd),
    lossless = getString(R.string.player_quality_lossless),
    homeSurroundLayout = getString(R.string.player_quality_home_surround_layout),
    homeSurround = getString(R.string.player_quality_home_surround),
    standardAudio = getString(R.string.player_quality_standard),
    bestQuality = getString(R.string.player_quality_best),
    inSyncZero = getString(R.string.player_in_sync_zero),
    shiftedLater = getString(R.string.player_shifted_later),
    shiftedEarlier = getString(R.string.player_shifted_earlier),
    tvSpeakersOutput = getString(R.string.player_output_tv_speakers),
    bluetooth = getString(R.string.player_output_bluetooth),
    soundbarHdmi = getString(R.string.player_output_soundbar_hdmi),
    headphones = getString(R.string.player_output_headphones),
    usbOutput = getString(R.string.player_output_usb),
    badgeInSync = getString(R.string.player_badge_output_in_sync),
    badgeAutoSaved = getString(R.string.player_badge_auto_saved),
    msEarlier = getString(R.string.player_ms_earlier),
    msLater = getString(R.string.player_ms_later),
    routeLine = getString(R.string.player_route_line),
    routeBitstream = getString(R.string.player_route_bitstream),
    routeTv = getString(R.string.player_route_tv),
    routeTvSpeakers = getString(R.string.player_route_tv_speakers),
    routeSoundbar = getString(R.string.player_route_soundbar),
    routeReceiver = getString(R.string.player_route_receiver),
    routeUsb = getString(R.string.player_route_usb),
    routeUnknown = getString(R.string.player_route_unknown),
    genericAudio = getString(R.string.player_route_audio),
    channelMono = getString(R.string.player_channel_mono),
    channelStereo = getString(R.string.player_channel_stereo)
)

/** Frame-rate diagnostics line (Stream Stats only). */
data class FrameRateWords(
    val manual: String = "%1\$s (manual)",
    val content: String = "%1\$s content",
    val matchOff: String = "%1\$s (match off)",
    val switchRequested: String = "%1\$s (switch requested)",
    val keptSteadyBecause: String = "%1\$s (%2\$s — kept steady)",
    val keptSteady: String = "%1\$s (kept steady)",
    val colourUnknown: String = "colour unknown"
)

internal fun Context.frameRateWords(): FrameRateWords = FrameRateWords(
    manual = getString(R.string.player_rate_manual),
    content = getString(R.string.player_rate_content),
    matchOff = getString(R.string.player_rate_match_off),
    switchRequested = getString(R.string.player_rate_switch_requested),
    keptSteadyBecause = getString(R.string.player_rate_kept_steady_because),
    keptSteady = getString(R.string.player_rate_kept_steady),
    colourUnknown = getString(R.string.player_rate_colour_unknown)
)

/** Paused Frame caption wording. */
data class PauseWords(
    val leftEnds: String = "%1\$s left · ends %2\$s",
    val hoursMinutes: String = "%1\$dh %2\$dm",
    val minutesLeft: String = "%1\$d min",
    val runtimeMinutes: String = "%1\$dm",
    val season: String = "S%1\$d",
    val episode: String = "E%1\$d"
)

internal fun Context.pauseWords(): PauseWords = PauseWords(
    leftEnds = getString(R.string.player_left_ends),
    hoursMinutes = getString(R.string.player_hours_minutes),
    minutesLeft = getString(R.string.sheet_sleep_minutes),
    runtimeMinutes = getString(R.string.player_runtime_minutes),
    season = getString(R.string.player_season_tag),
    episode = getString(R.string.player_episode_tag)
)

/** Display text for the value tokens engines and prefs store in English; anything else (codecs, ratios) passes through. */
internal fun Resources.playerValueText(token: String): String {
    val id = when (token) {
        "On" -> R.string.settings_value_on
        "Off" -> R.string.settings_value_off
        "Auto" -> R.string.player_value_auto
        "Small" -> R.string.player_value_small
        "Medium" -> R.string.player_value_medium
        "Large" -> R.string.player_value_large
        "Soft HDR" -> R.string.player_value_soft_hdr
        "Bright" -> R.string.player_value_bright
        "Dim" -> R.string.player_value_dim
        "Fit" -> R.string.player_value_fit
        "Fill" -> R.string.player_value_fill
        "Fast" -> R.string.player_value_fast
        "Compatibility" -> R.string.player_value_compatibility
        "All Languages" -> R.string.player_all_languages
        TitleFrameRateOverride.ON.label -> R.string.player_value_frame_rate_on
        else -> return token
    }
    return getString(id)
}

@StringRes
internal fun playerSettingLabelRes(setting: PlayerSetting): Int = when (setting) {
    PlayerSetting.NIGHT_MODE -> R.string.player_setting_night_audio
    PlayerSetting.SLEEP_TIMER -> R.string.player_setting_sleep_timer
    PlayerSetting.ENGINE -> R.string.player_setting_video_mode
    PlayerSetting.LANGUAGE_FILTER -> R.string.player_setting_language_filter
    PlayerSetting.SUB_SIZE -> R.string.player_setting_sub_size
    PlayerSetting.SUB_BRIGHTNESS -> R.string.player_setting_sub_brightness
    PlayerSetting.SUB_DELAY -> R.string.player_setting_sub_delay
    PlayerSetting.SPEED -> R.string.player_setting_speed
    PlayerSetting.ASPECT -> R.string.player_setting_aspect
    PlayerSetting.FRAME_RATE_OVERRIDE -> R.string.player_setting_frame_rate
    PlayerSetting.HWDEC -> R.string.player_setting_hwdec
    PlayerSetting.DIALOGUE_BOOST -> R.string.player_setting_dialogue_boost
    PlayerSetting.AUDIO_PASSTHROUGH -> R.string.player_setting_passthrough
    PlayerSetting.AUTO_SKIP_INTRO -> R.string.player_setting_auto_skip
    PlayerSetting.STATS -> R.string.player_setting_stats
}

@StringRes
internal fun audioPresetLabelRes(delayMs: Int): Int =
    if (delayMs == -150) R.string.player_preset_bluetooth else R.string.player_preset_soundbar

/** Family Skip category name for the toast when the skip list gives no label of its own. */
internal fun Context.skipCategoryText(category: SkipCategory): String = when (category) {
    SkipCategory.PROFANITY -> getString(R.string.player_category_profanity)
    SkipCategory.NUDITY -> getString(R.string.player_category_nudity)
    SkipCategory.SEX -> getString(R.string.player_category_sex)
    SkipCategory.GORE -> getString(R.string.player_category_gore)
    SkipCategory.CUSTOM -> getString(R.string.player_category_custom)
    SkipCategory.INTRO -> getString(R.string.player_intro)
}
