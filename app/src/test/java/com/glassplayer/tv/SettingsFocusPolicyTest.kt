package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFocusPolicyTest {
    private val allSettings = PlayerSetting.entries.toList()

    private fun rows(chapters: Boolean, cast: Boolean) =
        SettingsFocusPolicy.buildPlayerSheetRows(chapters, cast, allSettings)

    @Test fun sheetOpensOnNonMutatingRow_forEveryLayout() {
        for (ch in listOf(false, true)) for (cast in listOf(false, true)) {
            val r = rows(ch, cast)
            val idx = SettingsFocusPolicy.initialFocusIndex(r)
            assertEquals(SettingsFocusPolicy.PLAYER_SHEET_HEADER_INDEX, idx)
            assertFalse("initial row must not mutate", SettingsFocusPolicy.isMutating(r[idx]))
        }
    }

    @Test fun headerIsFirstAndDownReachesFirstRow() {
        val r = rows(false, false)
        assertEquals(SettingsSheetRow.Header, r[0])
        assertEquals(SettingsSheetRow.QuickFixEngine, r[1])
    }

    @Test fun lateNightAndEngineAreMutating_languageFilterIsNot() {
        assertTrue(SettingsFocusPolicy.isMutating(SettingsSheetRow.Setting(PlayerSetting.NIGHT_MODE)))
        assertTrue(SettingsFocusPolicy.isMutating(SettingsSheetRow.QuickFixEngine))
        assertFalse(SettingsFocusPolicy.isMutating(SettingsSheetRow.Setting(PlayerSetting.LANGUAGE_FILTER)))
    }

    @Test fun initialFocus_skipsMutatingLeadingRows() {
        val legacy = listOf(SettingsSheetRow.QuickFixEngine, SettingsSheetRow.QuickFixVersion)
        assertEquals(1, SettingsFocusPolicy.initialFocusIndex(legacy))
        assertEquals(0, SettingsFocusPolicy.initialFocusIndex(emptyList()))
    }

    @Test fun listItemIndex_mapsEachFocusIndexToOwnItem() {
        // header=0, quick fixes 1..3 -> items 1..3
        assertEquals(0, SettingsFocusPolicy.listItemIndex(0, 3, 0))
        assertEquals(3, SettingsFocusPolicy.listItemIndex(3, 3, 0))
        // first settings row (focus 4, no shortcuts) skips the "ALL SETTINGS" header item
        assertEquals(5, SettingsFocusPolicy.listItemIndex(4, 3, 0))
        // with chapters+cast shortcuts, first settings row is focus 6
        assertEquals(5, SettingsFocusPolicy.listItemIndex(5, 3, 2))
        assertEquals(7, SettingsFocusPolicy.listItemIndex(6, 3, 2))
    }

    @Test fun lateNightToastText() {
        assertEquals("Late-Night Audio: On", SettingsFocusPolicy.lateNightToast(true))
        assertEquals("Late-Night Audio: Off", SettingsFocusPolicy.lateNightToast(false))
    }
}
