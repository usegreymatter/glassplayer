package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.HdrSwitchOwner
import com.glassplayer.tv.MatchFrameRateMode
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.CinemaClarity
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.languageDisplayName
import java.util.Locale

/**
 * Current value shown under each Settings landing row. Pure mapping from state the Settings screen already holds
 * (credentials, active profile, app version); no new prefs and no I/O. Wording comes from string resources in [settingsRowValueText].
 */
internal sealed interface SettingsRowValue {
    data object Automatic : SettingsRowValue
    data object Off : SettingsRowValue
    data class Text(val text: String) : SettingsRowValue
}

/** Everything the landing rows read. All fields come from existing call-site state. */
internal data class SettingsLandingState(
    val hdrModeKey: String,
    val subtitleLangCode: String,
    val activeProfileName: String?,
    val appVersion: String
)

internal fun settingsRowValue(
    category: SettingsCategory,
    state: SettingsLandingState,
    locale: Locale = Locale.getDefault()
): SettingsRowValue? = when (category) {
    SettingsCategory.PICTURE_SOUND -> HdrMode.fromKey(state.hdrModeKey).let {
        if (it == HdrMode.AUTO) SettingsRowValue.Automatic else SettingsRowValue.Text(it.label)
    }
    SettingsCategory.SUBTITLES_LANG -> languageDisplayName(state.subtitleLangCode, locale)
        .let { if (it.isBlank()) SettingsRowValue.Off else SettingsRowValue.Text(it) }
    SettingsCategory.PROFILES_PIN -> state.activeProfileName?.takeIf { it.isNotBlank() }?.let { SettingsRowValue.Text(it) }
    SettingsCategory.HELP -> state.appVersion.takeIf { it.isNotBlank() }?.let { SettingsRowValue.Text(it) }
    SettingsCategory.ACCOUNTS_ADDONS, SettingsCategory.SETUP_QR -> null
}

/** The one "On"/"Off" wording for Settings values. */
internal fun onOffRes(on: Boolean): Int = if (on) R.string.settings_value_on else R.string.settings_value_off

/* Display names for option enums; their `label` stays the non-UI English name. */
internal fun frameRateModeRes(mode: MatchFrameRateMode): Int = when (mode) {
    MatchFrameRateMode.MOVIES -> R.string.settings_rate_movies
    MatchFrameRateMode.SEAMLESS_ONLY -> R.string.settings_rate_seamless
    MatchFrameRateMode.OFF -> R.string.settings_value_off
}

internal fun hdrSwitchOwnerRes(owner: HdrSwitchOwner): Int = when (owner) {
    HdrSwitchOwner.LEARNED -> R.string.settings_hdr_learned
    HdrSwitchOwner.ON -> R.string.settings_value_on
    HdrSwitchOwner.OFF -> R.string.settings_value_off
}

internal fun cinemaClarityRes(clarity: CinemaClarity): Int = when (clarity) {
    CinemaClarity.OFF -> R.string.settings_value_off
    CinemaClarity.SUBTLE -> R.string.settings_clarity_subtle
    CinemaClarity.CRISP -> R.string.settings_clarity_crisp
}

@Composable
internal fun settingsRowValueText(value: SettingsRowValue?): String? = when (value) {
    null -> null
    SettingsRowValue.Automatic -> stringResource(R.string.settings_value_automatic)
    SettingsRowValue.Off -> stringResource(R.string.settings_value_off)
    is SettingsRowValue.Text -> value.text
}
