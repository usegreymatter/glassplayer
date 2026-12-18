package com.glassplayer.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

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

    /** Moving focus off the armed row cancels the "Press OK again" confirmation; staying on it keeps it. */
    fun onFocusChanged(focusIndex: Int) {
        if (engineConfirmIdx >= 0 && focusIndex != engineConfirmIdx) disarmEngine()
    }

    /** Display only; the effect in [rememberPlayerSettingsSheetState] clears the arm when the window ends. */
    fun isEngineArmedForDisplay(engineRowIdx: Int): Boolean =
        engineConfirmAtMs > 0L && engineConfirmIdx == engineRowIdx
}

@Composable
internal fun rememberPlayerSettingsSheetState(activeSheet: ActiveSheet, focusIndex: Int): PlayerSettingsSheetState {
    val sheetState = remember { PlayerSettingsSheetState() }
    LaunchedEffect(activeSheet) {
        // The "More options" expansion and an armed video-mode confirmation never outlive the sheet.
        if (activeSheet == ActiveSheet.NONE) sheetState.reset()
    }
    LaunchedEffect(focusIndex) { sheetState.onFocusChanged(focusIndex) }
    LaunchedEffect(sheetState.engineConfirmAtMs) {
        if (sheetState.engineConfirmAtMs > 0L) {
            delay(PlayerSettingsSheetModel.ENGINE_CONFIRM_WINDOW_MS)
            sheetState.disarmEngine()
        }
    }
    return sheetState
}
