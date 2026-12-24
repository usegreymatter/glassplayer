package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.focus.SafeFocus

/** What Settings needs to leave Kids mode with an adult's PIN. The default never asks. */
class KidsExitControls(
    val holder: () -> UserProfile? = { null },
    /** Checks only, to move on to the second pad: the change itself checks again. */
    val holderPinOpens: (pin: String) -> Boolean = { false },
    val turnKidsOff: (profileId: String, adultPin: String) -> Boolean = { _, _ -> false },
    val delete: (profileId: String, adultPin: String, ownPin: String?) -> Boolean = { _, _, _ -> false }
)

/** The screens' adult-PIN wiring. [createWithPin] is the screen's own "Add profile". */
internal fun adultPinGate(
    viewModel: HubViewModel,
    createWithPin: (name: String, avatarColorHex: Long, isKids: Boolean, pin: String) -> Boolean
) = AdultPinGate(
    holderFor = viewModel::profileCreationPinHolder,
    createWithPin = createWithPin,
    lockoutRemainingMs = viewModel::pinLockoutRemainingMs,
    switchHolder = viewModel::switchPinHolder,
    kidsExit = kidsExitControls(viewModel)
)

internal fun kidsExitControls(viewModel: HubViewModel): KidsExitControls {
    // A pad opened for one profile changes nothing once another is active.
    fun stillKids(id: String) = viewModel.activeProfile.value.let { it.id == id && it.isKids }
    return KidsExitControls(
        holder = viewModel::kidsExitPinHolder,
        holderPinOpens = viewModel::adultPinOpens,
        turnKidsOff = { id, adultPin -> stillKids(id) && viewModel.toggleProfileKidsMode(id, adultPin = adultPin) },
        delete = { id, adultPin, ownPin -> stillKids(id) && viewModel.deleteProfile(id, ownPin, adultPin) }
    )
}

/** A Kids switch or delete waiting for PINs. [adultPin] is set while the profile's own PIN is being asked. */
internal data class KidsExitAsk(
    val profile: UserProfile,
    val holder: UserProfile,
    val delete: Boolean,
    val adultPin: String? = null
)

internal class KidsExitState(private val controls: KidsExitControls) {
    var pending by mutableStateOf<KidsExitAsk?>(null)
        private set
    var error by mutableStateOf<String?>(null)

    /** True when an adult's PIN guards this change on the active [profile]; the pad then handles it. */
    fun ask(profile: UserProfile?, delete: Boolean): Boolean {
        if (profile?.isKids != true) return false
        val holder = controls.holder() ?: return false
        pending = KidsExitAsk(profile, holder, delete)
        return true
    }

    /** Returns the profile whose PIN was refused, or null when [entered] was accepted. */
    fun submit(entered: String): String? {
        val ask = pending ?: return null
        val adultPin = ask.adultPin
        val ownPinNext = ask.delete && adultPin == null && ask.profile.hasPin
        val accepted = when {
            !ask.delete -> controls.turnKidsOff(ask.profile.id, entered)
            adultPin != null -> controls.delete(ask.profile.id, adultPin, entered)
            ownPinNext -> controls.holderPinOpens(entered)
            else -> controls.delete(ask.profile.id, entered, null)
        }
        if (!accepted) return if (adultPin != null) ask.profile.id else ask.holder.id
        pending = if (ownPinNext) ask.copy(adultPin = entered) else null
        error = null
        return null
    }

    fun close() {
        pending = null
        error = null
    }
}

/** The shared PIN pad for [state]. Always composed, so focus can return to [returnTo] after it closes. */
@Composable
internal fun KidsExitPinPad(state: KidsExitState, returnTo: FocusRequester, lockoutMs: (profileId: String) -> Long) {
    val ask = state.pending
    var hadPad by remember { mutableStateOf(false) }
    LaunchedEffect(ask != null) {
        if (ask != null) {
            hadPad = true
        } else if (hadPad) {
            hadPad = false
            SafeFocus.requestWhenAttached(returnTo)
        }
    }
    if (ask == null) return
    val context = LocalContext.current
    val ownStep = ask.adultPin != null
    PinEntryModal(
        title = if (ownStep) {
            stringResource(R.string.settings_pin_delete, ask.profile.name)
        } else {
            stringResource(R.string.profile_pin_enter_title, ask.holder.name)
        },
        subtitle = if (ownStep) {
            stringResource(R.string.settings_pin_current_for, ask.profile.name)
        } else {
            stringResource(R.string.profile_pin_kids_exit_subtitle)
        },
        errorMessage = state.error,
        onSubmitPin = { entered ->
            state.submit(entered)?.let { refused ->
                val lockMs = lockoutMs(refused)
                state.error = if (lockMs > 0L) pinLockoutText(context, lockMs) else context.getString(R.string.profile_pin_incorrect)
            }
        },
        onDismiss = state::close
    )
}
