package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.focus.SafeFocus

/** What the "Ask for PIN again after" row needs from the store and the view model. */
internal class PinGraceControls(
    val current: () -> PinGraceWindow = { PinGraceWindow.DEFAULT },
    val pinHolder: () -> UserProfile? = { null },
    val change: (PinGraceWindow, String?) -> Boolean = { _, _ -> false },
    val lockoutMs: (profileId: String) -> Long = { 0L }
) {
    companion object {
        fun of(viewModel: HubViewModel) = PinGraceControls(
            current = { viewModel.profileStore.pinGraceWindow() },
            pinHolder = {
                val store = viewModel.profileStore
                ProfilePinPolicy.graceSettingPinHolder(store.getProfiles(), store.getActiveProfile().id)
            },
            change = { window, pin ->
                viewModel.profileStore.changePinGraceWindow(window, pin) { id, attempt ->
                    viewModel.verifyProfilePin(id, attempt)
                }
            },
            lockoutMs = { viewModel.pinLockoutRemainingMs(it) }
        )
    }
}

internal class PinGraceState(val controls: PinGraceControls) {
    var selected by mutableStateOf(controls.current())
    /** A choice waiting for the PIN, and whose PIN it is. */
    var pending by mutableStateOf<Pair<PinGraceWindow, UserProfile>?>(null)
    var error by mutableStateOf<String?>(null)
    var returnFocus by mutableStateOf(false)
    val pillFocus = PinGraceWindow.entries.associateWith { FocusRequester() }

    fun pick(window: PinGraceWindow) {
        if (window == selected) return
        val holder = controls.pinHolder()
        if (holder != null) {
            pending = window to holder
        } else if (controls.change(window, null)) {
            selected = window
        }
    }

    fun close() {
        pending = null
        error = null
        returnFocus = true
    }
}

private fun labelRes(window: PinGraceWindow): Int = when (window) {
    PinGraceWindow.EVERY_TIME -> R.string.settings_pin_grace_every_time
    PinGraceWindow.ONE_HOUR -> R.string.settings_pin_grace_1h
    PinGraceWindow.THREE_HOURS -> R.string.settings_pin_grace_3h
    PinGraceWindow.EIGHT_HOURS -> R.string.settings_pin_grace_8h
    PinGraceWindow.UNTIL_RESTART -> R.string.settings_pin_grace_restart
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PinGraceRow(state: PinGraceState) {
    // Here, not in the modal: the modal is gone by the time focus has to go back to the row.
    LaunchedEffect(state.returnFocus) {
        if (state.returnFocus) {
            SafeFocus.requestWhenAttached(state.pillFocus.getValue(state.selected))
            state.returnFocus = false
        }
    }
    SettingsRowSection(
        title = stringResource(R.string.settings_pin_grace_title),
        subtitle = stringResource(R.string.settings_pin_grace_sub)
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PinGraceWindow.entries.forEach { window ->
                HubGlassPill(
                    label = stringResource(labelRes(window)),
                    selected = window == state.selected,
                    onClick = { state.pick(window) },
                    modifier = Modifier
                        .focusRequester(state.pillFocus.getValue(window))
                        .reach("pin_grace_${window.key}")
                )
            }
        }
    }
}

@Composable
internal fun PinGracePinGate(state: PinGraceState) {
    val (window, holder) = state.pending ?: return
    val context = LocalContext.current
    PinEntryModal(
        title = stringResource(R.string.settings_pin_grace_confirm),
        subtitle = stringResource(R.string.settings_pin_current_for, holder.name),
        errorMessage = state.error,
        onSubmitPin = { entered ->
            if (state.controls.change(window, entered)) {
                state.selected = window
                state.close()
            } else {
                val lockMs = state.controls.lockoutMs(holder.id)
                state.error = if (lockMs > 0L) pinLockoutText(context, lockMs) else context.getString(R.string.settings_pin_incorrect)
            }
        },
        onDismiss = { state.close() }
    )
}
