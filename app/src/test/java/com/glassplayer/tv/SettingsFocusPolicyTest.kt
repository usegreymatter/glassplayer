package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsFocusPolicyTest {
    private val allSettings = PlayerSetting.entries.toList()

    private fun rows(chapters: Boolean, cast: Boolean, moreExpanded: Boolean) =
        PlayerSettingsSheetModel.buildRows(chapters, cast, allSettings, moreExpanded)

    @Test fun sheetOpensOnNonMutatingRow_forEveryLayout() {
        for (ch in listOf(false, true)) for (cast in listOf(false, true)) for (more in listOf(false, true)) {
            val r = rows(ch, cast, more)
            val idx = SettingsFocusPolicy.initialFocusIndex(r)
            assertEquals(SettingsFocusPolicy.PLAYER_SHEET_FIRST_ROW_INDEX, idx)
            assertFalse("initial row must not mutate", SettingsFocusPolicy.isMutating(r[idx]))
        }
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

    @Test fun lateNightToast_isResourceBacked() {
        assertEquals(R.string.toast_late_night_on, SettingsFocusPolicy.lateNightToastRes(true))
        assertEquals(R.string.toast_late_night_off, SettingsFocusPolicy.lateNightToastRes(false))
    }
}
