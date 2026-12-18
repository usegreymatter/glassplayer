package com.glassplayer.tv

import kotlin.math.roundToLong

/**
 * Pure row model for the D1 player settings sheet ("Something wrong?" / "Comfort"). The row list is the single
 * source of truth for D-pad focus, OK handling and rendering, so what is drawn at index N is what OK acts on.
 * Nothing here touches preferences: every row calls the same existing action it did before the restructure.
 */
internal enum class SheetGroup { SOMETHING_WRONG, COMFORT }

internal sealed interface SheetItem {
    data class GroupLabel(val group: SheetGroup) : SheetItem
    data class RowItem(val index: Int) : SheetItem
}

internal object PlayerSettingsSheetModel {
    /** How long the "Press OK again" confirmation for the video-mode switch stays armed. */
    const val ENGINE_CONFIRM_WINDOW_MS = 5_000L

    /** Settings promoted to the Comfort group. Everything else sits behind "More options". */
    private val COMFORT_SETTINGS = listOf(PlayerSetting.NIGHT_MODE, PlayerSetting.SLEEP_TIMER)

    /**
     * Rows in focus order. The sheet opens on index 0 ("Sound doesn't match the picture"), which only opens
     * another sheet, so a stray OK cannot change a saved setting (see [SettingsFocusPolicy]).
     * [PlayerSetting.ENGINE] is not repeated under More options: the "Picture is black or jerky" row is its one entry.
     */
    fun buildRows(
        hasChapters: Boolean,
        hasCast: Boolean,
        settings: List<PlayerSetting>,
        moreExpanded: Boolean
    ): List<SettingsSheetRow> = buildList {
        add(SettingsSheetRow.QuickFixAudioDelay)
        add(SettingsSheetRow.QuickFixEngine)
        add(SettingsSheetRow.QuickFixVersion)
        COMFORT_SETTINGS.filter { it in settings }.forEach { add(SettingsSheetRow.Setting(it)) }
        add(SettingsSheetRow.MoreOptions)
        if (moreExpanded) {
            if (hasChapters) add(SettingsSheetRow.Chapters)
            if (hasCast) add(SettingsSheetRow.Cast)
            settings
                .filter { it !in COMFORT_SETTINGS && it != PlayerSetting.ENGINE }
                .forEach { add(SettingsSheetRow.Setting(it)) }
        }
    }

    fun groupOf(row: SettingsSheetRow): SheetGroup = when (row) {
        SettingsSheetRow.QuickFixAudioDelay, SettingsSheetRow.QuickFixEngine, SettingsSheetRow.QuickFixVersion ->
            SheetGroup.SOMETHING_WRONG
        else -> SheetGroup.COMFORT
    }

    /** Visual list: a group label before the first row of each group, then the rows. */
    fun layout(rows: List<SettingsSheetRow>): List<SheetItem> = buildList {
        var last: SheetGroup? = null
        rows.forEachIndexed { index, row ->
            val group = groupOf(row)
            if (group != last) {
                add(SheetItem.GroupLabel(group))
                last = group
            }
            add(SheetItem.RowItem(index))
        }
    }

    /** Lazy-list item index that shows the focused row (counts the group labels above it). */
    fun listItemIndex(items: List<SheetItem>, focusIndex: Int): Int =
        items.indexOfFirst { it is SheetItem.RowItem && it.index == focusIndex }.coerceAtLeast(0)

    fun rowKey(row: SettingsSheetRow): String = when (row) {
        is SettingsSheetRow.Setting -> "setting-${row.setting.name}"
        SettingsSheetRow.Header -> "header"
        SettingsSheetRow.QuickFixAudioDelay -> "audio-delay"
        SettingsSheetRow.QuickFixEngine -> "engine"
        SettingsSheetRow.QuickFixVersion -> "version"
        SettingsSheetRow.Chapters -> "chapters"
        SettingsSheetRow.Cast -> "cast"
        SettingsSheetRow.MoreOptions -> "more"
    }

    /** True while the "Press OK again" confirmation for [rowIndex] is armed and fresh. */
    fun isEngineConfirmArmed(armedIndex: Int, armedAtMs: Long, nowMs: Long, rowIndex: Int): Boolean =
        armedAtMs > 0L && armedIndex == rowIndex && (nowMs - armedAtMs) in 0..ENGINE_CONFIRM_WINDOW_MS

    /** Audio delay in whole milliseconds; positive = voices shifted later. */
    fun audioDelayMs(delaySec: Double): Long = (delaySec * 1000.0).roundToLong()
}

/**
 * Current value text for a setting row under "More options" (unchanged wording from the old sheet) and whether
 * the setting is "on" (drives the check mark).
 */
internal fun playerSettingValue(
    state: PlayerUiState,
    setting: PlayerSetting,
    sleepTimerMode: SleepTimerMode,
    sleepTimerRemainingMs: Long?
): Pair<String, Boolean> = when (setting) {
    PlayerSetting.NIGHT_MODE -> {
        val dialogueBoostActive = state.supportedSettings.contains(PlayerSetting.DIALOGUE_BOOST) && !state.audioPassthrough
        val label = when {
            !state.nightMode -> "Off"
            dialogueBoostActive -> "On · Dialogue Boost + Dim Subs"
            else -> "On · Dim Subs"
        }
        label to state.nightMode
    }
    PlayerSetting.SLEEP_TIMER -> {
        val label = when (sleepTimerMode) {
            SleepTimerMode.OFF -> "Off"
            SleepTimerMode.END_OF_EPISODE -> "End of Episode"
            else -> {
                val remMs = sleepTimerRemainingMs ?: sleepTimerMode.durationMs ?: 0L
                "${((remMs + 59_999L) / 60_000L).coerceAtLeast(1L)} min"
            }
        }
        label to (sleepTimerMode != SleepTimerMode.OFF)
    }
    PlayerSetting.ENGINE -> engineLabel(state.engineName) to false
    PlayerSetting.LANGUAGE_FILTER -> formatLanguageFilter(state.preferredLanguages) to false
    PlayerSetting.SUB_SIZE -> state.subSize to false
    PlayerSetting.SUB_BRIGHTNESS -> state.subBrightness to false
    PlayerSetting.SUB_DELAY -> String.format(java.util.Locale.US, "%+.1fs", state.subDelaySec) to false
    PlayerSetting.SPEED -> "${state.playbackSpeed}x" to false
    PlayerSetting.ASPECT -> state.aspectMode to false
    PlayerSetting.FRAME_RATE_OVERRIDE -> state.frameRateOverride.label to false
    PlayerSetting.HWDEC -> state.hwdecMode to false
    PlayerSetting.AUDIO_PASSTHROUGH ->
        (if (state.passthroughMode == com.glassplayer.tv.hub.data.PassthroughMode.AUTO) {
            if (state.audioPassthrough) "Auto (Bitstream)" else "Auto (PCM)"
        } else state.passthroughMode.label) to state.audioPassthrough
    PlayerSetting.AUTO_SKIP_INTRO ->
        (if (state.autoSkipIntro) "On (Automatic)" else "Off (Show Button)") to state.autoSkipIntro
    PlayerSetting.DIALOGUE_BOOST -> when {
        // Only explicit ON blocks the DSP; AUTO drops to PCM when Dialogue Boost is enabled.
        state.passthroughMode == com.glassplayer.tv.hub.data.PassthroughMode.ON &&
            state.audioPassthrough -> "Off (Passthrough On)" to false
        state.dialogueBoost -> "On" to true
        else -> "Off" to false
    }
    PlayerSetting.STATS -> (if (state.showStats) "On" else "Off") to state.showStats
}
