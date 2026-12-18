package com.glassplayer.tv

/**
 * Focus-safety rules for settings surfaces. A settings sheet must open on a NON-mutating element so a
 * single stray OK press can never flip a persisted setting (Late-Night Audio, Switch Video Mode, ...).
 */
internal object SettingsFocusPolicy {
    /** The player settings sheet always owns a non-mutating header row at this index. */
    const val PLAYER_SHEET_HEADER_INDEX = 0

    /** True when pressing OK on [row] changes persisted state or engine instead of only navigating. */
    fun isMutating(row: SettingsSheetRow): Boolean = when (row) {
        SettingsSheetRow.Header -> false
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

    /** Row model for the player settings sheet: header first, then quick fixes, shortcuts, settings. */
    fun buildPlayerSheetRows(
        hasChapters: Boolean,
        hasCast: Boolean,
        settings: List<PlayerSetting>
    ): List<SettingsSheetRow> = buildList {
        add(SettingsSheetRow.Header)
        add(SettingsSheetRow.QuickFixEngine)
        add(SettingsSheetRow.QuickFixVersion)
        add(SettingsSheetRow.QuickFixAudioDelay)
        if (hasChapters) add(SettingsSheetRow.Chapters)
        if (hasCast) add(SettingsSheetRow.Cast)
        settings.forEach { add(SettingsSheetRow.Setting(it)) }
    }

    /**
     * Lazy-list item index for a sheet focus index. Items: 0 = header, one per row up to the shortcuts,
     * then the "ALL SETTINGS" header, then the settings rows.
     */
    fun listItemIndex(sheetFocusIndex: Int, quickFixCount: Int, shortcutsCount: Int): Int =
        sheetFocusIndex + if (sheetFocusIndex >= 1 + quickFixCount + shortcutsCount) 1 else 0

    fun lateNightToast(on: Boolean): String = "Late-Night Audio: ${if (on) "On" else "Off"}"
}
