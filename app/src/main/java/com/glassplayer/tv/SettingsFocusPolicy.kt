package com.glassplayer.tv

import androidx.annotation.StringRes

/**
 * Focus-safety rules for settings surfaces. A settings sheet must open on a NON-mutating element so a
 * single stray OK press can never flip a persisted setting (Late-Night Audio, Switch Video Mode, ...).
 */
internal object SettingsFocusPolicy {
    /** The player settings sheet opens on its first row (index 0), which only opens another sheet and never mutates. */
    const val PLAYER_SHEET_FIRST_ROW_INDEX = 0

    /** True when pressing OK on [row] changes persisted state or engine instead of only navigating. */
    fun isMutating(row: SettingsSheetRow): Boolean = when (row) {
        SettingsSheetRow.QuickFixEngine -> true
        SettingsSheetRow.QuickFixVersion,
        SettingsSheetRow.QuickFixAudioDelay,
        SettingsSheetRow.Chapters,
        SettingsSheetRow.Cast,
        SettingsSheetRow.MoreOptions -> false
        is SettingsSheetRow.Setting -> row.setting != PlayerSetting.LANGUAGE_FILTER
    }

    /** Index of the first row that is safe to press OK on; falls back to 0. */
    fun initialFocusIndex(rows: List<SettingsSheetRow>): Int =
        rows.indexOfFirst { !isMutating(it) }.coerceAtLeast(0)

    /** String resource for the Late-Night Audio confirmation toast; callers resolve it with their own Context. */
    @StringRes
    fun lateNightToastRes(on: Boolean): Int = if (on) R.string.toast_late_night_on else R.string.toast_late_night_off
}
