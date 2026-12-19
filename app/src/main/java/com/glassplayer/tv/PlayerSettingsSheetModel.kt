package com.glassplayer.tv

import kotlin.math.roundToLong

/**
 * Pure row model for the player settings panel ("Something wrong?" / "Comfort"). The row list is the single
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

    /** Whole minutes left on a running sleep timer, rounded up and never below 1 (HUD chip and settings row share it). */
    fun sleepMinutesLeft(mode: SleepTimerMode, remainingMs: Long?): Long =
        (((remainingMs ?: mode.durationMs ?: 0L) + 59_999L) / 60_000L).coerceAtLeast(1L)
}

/** Numeric unit format (not prose): "+0.5s". Kept as a named constant so it is not mistaken for a UI label. */
private const val SUB_DELAY_FORMAT = "%+.1fs"

/**
 * Current value text for a setting row under "More options" (unchanged wording from the old sheet) and whether
 * the setting is "on" (drives the check mark).
 */
internal fun playerSettingValue(
    state: PlayerUiState,
    setting: PlayerSetting,
    sleepTimerMode: SleepTimerMode,
    labels: PlayerSettingValueLabels
): Pair<String, Boolean> = when (setting) {
    // Night mode and sleep timer rows are rendered from string resources in PlayerSettingsPanel; they never reach here.
    PlayerSetting.NIGHT_MODE -> "" to state.nightMode
    PlayerSetting.SLEEP_TIMER -> "" to (sleepTimerMode != SleepTimerMode.OFF)
    PlayerSetting.ENGINE -> labels.value(engineLabel(state.engineName)) to false
    PlayerSetting.LANGUAGE_FILTER -> labels.value(formatLanguageFilter(state.preferredLanguages, labels.locale)) to false
    PlayerSetting.SUB_SIZE -> labels.value(state.subSize) to false
    PlayerSetting.SUB_BRIGHTNESS -> labels.value(state.subBrightness) to false
    PlayerSetting.SUB_DELAY -> String.format(java.util.Locale.US, SUB_DELAY_FORMAT, state.subDelaySec) to false
    PlayerSetting.SPEED -> String.format(labels.speedTemplate, state.playbackSpeed) to false
    PlayerSetting.ASPECT -> labels.value(state.aspectMode) to false
    PlayerSetting.FRAME_RATE_OVERRIDE -> labels.value(state.frameRateOverride.label) to false
    PlayerSetting.HWDEC -> state.hwdecMode to false
    PlayerSetting.AUDIO_PASSTHROUGH ->
        (if (state.passthroughMode == com.glassplayer.tv.hub.data.PassthroughMode.AUTO) {
            if (state.audioPassthrough) labels.autoBitstream else labels.autoPcm
        } else labels.value(state.passthroughMode.label)) to state.audioPassthrough
    PlayerSetting.AUTO_SKIP_INTRO ->
        (if (state.autoSkipIntro) labels.onAutomatic else labels.offShowButton) to state.autoSkipIntro
    PlayerSetting.DIALOGUE_BOOST -> when {
        // Only explicit ON blocks the DSP; AUTO drops to PCM when Dialogue Boost is enabled.
        state.passthroughMode == com.glassplayer.tv.hub.data.PassthroughMode.ON &&
            state.audioPassthrough -> labels.offPassthroughOn to false
        state.dialogueBoost -> labels.on to true
        else -> labels.off to false
    }
    PlayerSetting.STATS -> (if (state.showStats) labels.on else labels.off) to state.showStats
}
