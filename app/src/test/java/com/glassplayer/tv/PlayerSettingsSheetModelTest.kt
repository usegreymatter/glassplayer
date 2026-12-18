package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSettingsSheetModelTest {
    private val settings = listOf(PlayerSetting.NIGHT_MODE, PlayerSetting.SLEEP_TIMER, PlayerSetting.ENGINE, PlayerSetting.SPEED)

    @Test
    fun collapsedRows_areOrderedSomethingWrongThenComfortThenMore() {
        val rows = PlayerSettingsSheetModel.buildRows(hasChapters = true, hasCast = true, settings = settings, moreExpanded = false)
        assertEquals(
            listOf(
                SettingsSheetRow.QuickFixAudioDelay,
                SettingsSheetRow.QuickFixEngine,
                SettingsSheetRow.QuickFixVersion,
                SettingsSheetRow.Setting(PlayerSetting.NIGHT_MODE),
                SettingsSheetRow.Setting(PlayerSetting.SLEEP_TIMER),
                SettingsSheetRow.MoreOptions
            ),
            rows
        )
    }

    @Test
    fun expandedRows_addChaptersCastAndRest_withoutDuplicatingEngine() {
        val rows = PlayerSettingsSheetModel.buildRows(true, true, settings, moreExpanded = true)
        assertEquals(SettingsSheetRow.MoreOptions, rows[5])
        assertEquals(SettingsSheetRow.Chapters, rows[6])
        assertEquals(SettingsSheetRow.Cast, rows[7])
        assertEquals(SettingsSheetRow.Setting(PlayerSetting.SPEED), rows[8])
        assertFalse(rows.contains(SettingsSheetRow.Setting(PlayerSetting.ENGINE)))
        assertEquals(9, rows.size)
        val noExtras = PlayerSettingsSheetModel.buildRows(false, false, settings, moreExpanded = true)
        assertFalse(noExtras.contains(SettingsSheetRow.Chapters))
        assertFalse(noExtras.contains(SettingsSheetRow.Cast))
    }

    @Test
    fun layout_hasGroupLabelsAndKeepsRowIndices() {
        val rows = PlayerSettingsSheetModel.buildRows(false, false, settings, moreExpanded = false)
        val items = PlayerSettingsSheetModel.layout(rows)
        assertEquals(SheetItem.GroupLabel(SheetGroup.SOMETHING_WRONG), items[0])
        assertEquals(SheetItem.RowItem(0), items[1])
        assertEquals(SheetItem.GroupLabel(SheetGroup.COMFORT), items[4])
        assertEquals(SheetItem.RowItem(3), items[5])
        assertEquals(1, PlayerSettingsSheetModel.listItemIndex(items, 0))
        assertEquals(5, PlayerSettingsSheetModel.listItemIndex(items, 3))
    }

    @Test
    fun firstFocus_isNonMutating() {
        for (expanded in listOf(false, true)) {
            val rows = PlayerSettingsSheetModel.buildRows(true, true, settings, expanded)
            val first = SettingsFocusPolicy.initialFocusIndex(rows)
            assertEquals(0, first)
            assertFalse(SettingsFocusPolicy.isMutating(rows[first]))
        }
        assertTrue(SettingsFocusPolicy.isMutating(SettingsSheetRow.QuickFixEngine))
    }

    @Test
    fun rowKeys_areUnique() {
        val rows = PlayerSettingsSheetModel.buildRows(true, true, settings, true)
        val keys = rows.map { PlayerSettingsSheetModel.rowKey(it) }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun engineConfirmWindow() {
        val at = 10_000L
        val window = PlayerSettingsSheetModel.ENGINE_CONFIRM_WINDOW_MS
        assertTrue(PlayerSettingsSheetModel.isEngineConfirmArmed(1, at, at + 1, 1))
        assertTrue(PlayerSettingsSheetModel.isEngineConfirmArmed(1, at, at + window, 1))
        assertFalse(PlayerSettingsSheetModel.isEngineConfirmArmed(1, at, at + window + 1, 1))
        assertFalse(PlayerSettingsSheetModel.isEngineConfirmArmed(1, at, at + 1, 2))
        assertFalse(PlayerSettingsSheetModel.isEngineConfirmArmed(1, 0L, 100L, 1))
        assertFalse(PlayerSettingsSheetModel.isEngineConfirmArmed(1, at, at - 1, 1))
    }

    @Test
    fun audioDelayMs_rounds() {
        assertEquals(250L, PlayerSettingsSheetModel.audioDelayMs(0.25))
        assertEquals(-100L, PlayerSettingsSheetModel.audioDelayMs(-0.1))
        assertEquals(0L, PlayerSettingsSheetModel.audioDelayMs(0.0))
    }
}
