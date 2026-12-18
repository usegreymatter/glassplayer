package com.glassplayer.tv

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
