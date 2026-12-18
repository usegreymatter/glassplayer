package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for [activateSettingsRowAction] and the engine-confirm state; no Compose composition involved. */
class PlayerSettingsRowActionsTest {
    private class Recorder {
        val calls = mutableListOf<String>()
        val cycled = mutableListOf<PlayerSetting>()
        val sleepModes = mutableListOf<SleepTimerMode>()
        val subDelays = mutableListOf<Double>()
        val opened = mutableListOf<Pair<ActiveSheet, Int>>()
        val toasts = mutableListOf<String>()
        fun ops(withSleep: Boolean = true, withSubDelay: Boolean = true) = SettingsRowOps(
            openAudioSheet = { calls += "audio" },
            openSourcesSheet = { calls += "sources" },
            showToast = { toasts += it },
            openSheet = { sheet, idx -> opened += sheet to idx },
            bumpHud = { calls += "bump" },
            cycleSetting = { cycled += it },
            setSleepTimer = if (withSleep) ({ m: SleepTimerMode -> sleepModes += m }) else null,
            subDelayChanged = if (withSubDelay) ({ d: Double -> subDelays += d }) else null
        )
    }

    private fun act(
        row: SettingsSheetRow?,
        rec: Recorder,
        sheetState: PlayerSettingsSheetState = PlayerSettingsSheetState(),
        engineRowIdx: Int = 1,
        hasOtherSources: Boolean = true,
        chapterFocusIdx: Int = 3,
        sleep: SleepTimerMode = SleepTimerMode.OFF,
        nowMs: Long = 10_000L,
        ops: SettingsRowOps = rec.ops()
    ) = activateSettingsRowAction(row, engineRowIdx, sheetState, hasOtherSources, "none", chapterFocusIdx, sleep, nowMs, ops)

    @Test fun nullRow_doesNothing() {
        val rec = Recorder()
        act(null, rec)
        assertTrue(rec.calls.isEmpty() && rec.cycled.isEmpty() && rec.opened.isEmpty())
    }

    @Test fun audioDelayRow_opensAudioSheet_withoutBump() {
        val rec = Recorder()
        act(SettingsSheetRow.QuickFixAudioDelay, rec)
        assertEquals(listOf("audio"), rec.calls)
    }

    @Test fun engineRow_firstPressArms_secondPressConfirmsAndCycles() {
        val rec = Recorder()
        val state = PlayerSettingsSheetState()
        act(SettingsSheetRow.QuickFixEngine, rec, state, nowMs = 10_000L)
        assertTrue(rec.cycled.isEmpty())
        assertTrue(state.isEngineArmedForDisplay(1))
        act(SettingsSheetRow.QuickFixEngine, rec, state, nowMs = 12_000L)
        assertEquals(listOf(PlayerSetting.ENGINE), rec.cycled)
        assertFalse(state.isEngineArmedForDisplay(1))
        assertEquals(-1, state.engineConfirmIdx)
    }

    @Test fun engineRow_pressAfterWindow_rearmsInsteadOfCycling() {
        val rec = Recorder()
        val state = PlayerSettingsSheetState()
        act(SettingsSheetRow.QuickFixEngine, rec, state, nowMs = 10_000L)
        act(SettingsSheetRow.QuickFixEngine, rec, state, nowMs = 10_000L + PlayerSettingsSheetModel.ENGINE_CONFIRM_WINDOW_MS + 1)
        assertTrue(rec.cycled.isEmpty())
        assertTrue(state.isEngineArmedForDisplay(1))
    }

    @Test fun engineConfirm_disarmsWhenFocusLeavesTheEngineRow() {
        val state = PlayerSettingsSheetState()
        act(SettingsSheetRow.QuickFixEngine, Recorder(), state)
        state.onFocusChanged(1) // still on the armed row: stays armed
        assertTrue(state.isEngineArmedForDisplay(1))
        state.onFocusChanged(2) // moved away: cancelled
        assertFalse(state.isEngineArmedForDisplay(1))
        assertEquals(-1, state.engineConfirmIdx)
        // and a later OK on the engine row only re-arms, never switches mode
        val rec = Recorder()
        act(SettingsSheetRow.QuickFixEngine, rec, state, nowMs = 10_500L)
        assertTrue(rec.cycled.isEmpty())
    }

    @Test fun focusChange_withNothingArmed_isHarmless() {
        val state = PlayerSettingsSheetState()
        state.onFocusChanged(4)
        assertEquals(-1, state.engineConfirmIdx)
    }

    @Test fun versionRow_opensSourcesWhenAvailable_elseToastsAndBumps() {
        val withSources = Recorder()
        act(SettingsSheetRow.QuickFixVersion, withSources, hasOtherSources = true)
        assertEquals(listOf("sources"), withSources.calls)
        assertTrue(withSources.toasts.isEmpty())
        val without = Recorder()
        act(SettingsSheetRow.QuickFixVersion, without, hasOtherSources = false)
        assertEquals(listOf("none"), without.toasts)
        assertEquals(listOf("bump"), without.calls)
    }

    @Test fun moreOptionsRow_togglesExpansion() {
        val rec = Recorder()
        val state = PlayerSettingsSheetState()
        act(SettingsSheetRow.MoreOptions, rec, state)
        assertTrue(state.moreExpanded)
        act(SettingsSheetRow.MoreOptions, rec, state)
        assertFalse(state.moreExpanded)
        assertEquals(listOf("bump", "bump"), rec.calls)
    }

    @Test fun chaptersAndCastRows_openTheirSheets() {
        val rec = Recorder()
        act(SettingsSheetRow.Chapters, rec, chapterFocusIdx = 5)
        act(SettingsSheetRow.Chapters, rec, chapterFocusIdx = -1)
        act(SettingsSheetRow.Cast, rec)
        assertEquals(
            listOf(ActiveSheet.CHAPTERS to 5, ActiveSheet.CHAPTERS to 0, ActiveSheet.CAST to 0),
            rec.opened
        )
    }

    @Test fun languageFilterSetting_opensLanguagesSheet_andNeverCycles() {
        val rec = Recorder()
        act(SettingsSheetRow.Setting(PlayerSetting.LANGUAGE_FILTER), rec)
        assertEquals(listOf(ActiveSheet.LANGUAGES to 0), rec.opened)
        assertTrue(rec.cycled.isEmpty())
    }

    @Test fun sleepTimerSetting_advancesToNextMode_orIsNoOpWithoutHandler() {
        val rec = Recorder()
        act(SettingsSheetRow.Setting(PlayerSetting.SLEEP_TIMER), rec, sleep = SleepTimerMode.OFF)
        assertEquals(listOf(SleepTimerMode.MIN_30), rec.sleepModes)
        val none = Recorder()
        act(SettingsSheetRow.Setting(PlayerSetting.SLEEP_TIMER), none, ops = none.ops(withSleep = false))
        assertTrue(none.sleepModes.isEmpty())
    }

    @Test fun subDelaySetting_cyclesThenResetsLiveDelay() {
        val rec = Recorder()
        act(SettingsSheetRow.Setting(PlayerSetting.SUB_DELAY), rec)
        assertEquals(listOf(PlayerSetting.SUB_DELAY), rec.cycled)
        assertEquals(listOf(0.0), rec.subDelays)
    }

    @Test fun otherSettings_cycleOnce() {
        val rec = Recorder()
        act(SettingsSheetRow.Setting(PlayerSetting.NIGHT_MODE), rec)
        act(SettingsSheetRow.Setting(PlayerSetting.SPEED), rec)
        assertEquals(listOf(PlayerSetting.NIGHT_MODE, PlayerSetting.SPEED), rec.cycled)
        assertNull(rec.opened.firstOrNull())
    }
}
