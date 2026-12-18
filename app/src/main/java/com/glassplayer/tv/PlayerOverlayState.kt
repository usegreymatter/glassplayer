package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.delay

/*
 * Player overlay state and handlers, kept OUT of the MinimalGlassOverlay composable body on purpose:
 * that function is so large that every extra local pushes its dex register count toward the 256 limit,
 * and ART's verifier then rejects the class (VerifyError "copy1 ... MutableState"). One holder object
 * here costs the overlay one local instead of ~15.
 */

/** Every plain-words string the HUD pills / settings toast need, resolved once per composition. */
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

@Composable
internal fun rememberPlayerHudStrings(): PlayerHudStrings = PlayerHudStrings(
    toastNoOtherVersions = stringResource(R.string.sheet_version_toast_none),
    timeLeftHmTemplate = stringResource(R.string.hud_time_left_hm),
    timeLeftMTemplate = stringResource(R.string.hud_time_left_m),
    timeLeftUnknown = stringResource(R.string.hud_time_left_unknown),
    labelPlay = stringResource(R.string.hud_pill_play),
    labelPause = stringResource(R.string.hud_pill_pause),
    labelSubtitlesOff = stringResource(R.string.hud_pill_subtitles_off),
    labelSound = stringResource(R.string.hud_pill_sound),
    labelOtherVersions = stringResource(R.string.hud_pill_other_versions),
    labelSettings = stringResource(R.string.hud_pill_settings),
    cdSubtitlesTemplate = stringResource(R.string.hud_cd_subtitles),
    cdSoundTemplate = stringResource(R.string.hud_cd_sound),
    labelMono = stringResource(R.string.hud_sound_mono),
    labelStereo = stringResource(R.string.hud_sound_stereo),
    labelSubtitlesOn = stringResource(R.string.settings_value_on)
)

/** "More options" expansion + the armed video-mode confirmation of the settings sheet. */
@Stable
internal class PlayerSettingsSheetState {
    var moreExpanded by mutableStateOf(false)
    var engineConfirmIdx by mutableIntStateOf(-1)
    var engineConfirmAtMs by mutableLongStateOf(0L)

    fun disarmEngine() {
        engineConfirmIdx = -1
        engineConfirmAtMs = 0L
    }

    fun reset() {
        moreExpanded = false
        disarmEngine()
    }

    /** Display only; the effect in [rememberPlayerSettingsSheetState] clears the arm when the window ends. */
    fun isEngineArmedForDisplay(engineRowIdx: Int): Boolean =
        engineConfirmAtMs > 0L && engineConfirmIdx == engineRowIdx
}

@Composable
internal fun rememberPlayerSettingsSheetState(activeSheet: ActiveSheet): PlayerSettingsSheetState {
    val sheetState = remember { PlayerSettingsSheetState() }
    LaunchedEffect(activeSheet) {
        // The "More options" expansion and an armed video-mode confirmation never outlive the sheet.
        if (activeSheet == ActiveSheet.NONE) sheetState.reset()
    }
    LaunchedEffect(sheetState.engineConfirmAtMs) {
        if (sheetState.engineConfirmAtMs > 0L) {
            delay(PlayerSettingsSheetModel.ENGINE_CONFIRM_WINDOW_MS)
            sheetState.disarmEngine()
        }
    }
    return sheetState
}

/** Side effects the settings rows trigger; supplied by the overlay so this file holds no overlay state. */
internal class SettingsRowOps(
    val openAudioSheet: () -> Unit,
    val openSourcesSheet: () -> Unit,
    val showToast: (String) -> Unit,
    val openSheet: (sheet: ActiveSheet, focusIndex: Int) -> Unit,
    val bumpHud: () -> Unit,
    val cycleSetting: (PlayerSetting) -> Unit,
    val setSleepTimer: ((SleepTimerMode) -> Unit)?,
    val subDelayChanged: ((Double) -> Unit)?
)

/** One OK/click handler for the settings panel rows; same existing actions as before, plus the video-mode confirm. */
internal fun activateSettingsRowAction(
    row: SettingsSheetRow?,
    engineRowIdx: Int,
    sheetState: PlayerSettingsSheetState,
    hasOtherSources: Boolean,
    noOtherVersionsToast: String,
    chapterFocusIdx: Int,
    sleepTimerMode: SleepTimerMode,
    nowMs: Long,
    ops: SettingsRowOps
) {
    when (row) {
        null -> Unit
        SettingsSheetRow.QuickFixAudioDelay -> ops.openAudioSheet()
        SettingsSheetRow.QuickFixEngine -> {
            if (PlayerSettingsSheetModel.isEngineConfirmArmed(sheetState.engineConfirmIdx, sheetState.engineConfirmAtMs, nowMs, engineRowIdx)) {
                sheetState.disarmEngine()
                ops.cycleSetting(PlayerSetting.ENGINE)
            } else {
                sheetState.engineConfirmIdx = engineRowIdx
                sheetState.engineConfirmAtMs = nowMs
            }
            ops.bumpHud()
        }
        SettingsSheetRow.QuickFixVersion -> {
            if (hasOtherSources) {
                ops.openSourcesSheet()
            } else {
                ops.showToast(noOtherVersionsToast)
                ops.bumpHud()
            }
        }
        SettingsSheetRow.MoreOptions -> {
            sheetState.moreExpanded = !sheetState.moreExpanded
            ops.bumpHud()
        }
        SettingsSheetRow.Chapters -> {
            ops.openSheet(ActiveSheet.CHAPTERS, chapterFocusIdx.coerceAtLeast(0))
            ops.bumpHud()
        }
        SettingsSheetRow.Cast -> {
            ops.openSheet(ActiveSheet.CAST, 0)
            ops.bumpHud()
        }
        is SettingsSheetRow.Setting -> {
            when (row.setting) {
                PlayerSetting.LANGUAGE_FILTER -> ops.openSheet(ActiveSheet.LANGUAGES, 0)
                PlayerSetting.SLEEP_TIMER -> ops.setSleepTimer?.invoke(sleepTimerMode.next())
                PlayerSetting.SUB_DELAY -> {
                    ops.cycleSetting(PlayerSetting.SUB_DELAY)
                    ops.subDelayChanged?.invoke(0.0)
                }
                else -> ops.cycleSetting(row.setting)
            }
            ops.bumpHud()
        }
    }
}
