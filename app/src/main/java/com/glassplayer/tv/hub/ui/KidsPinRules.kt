package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.UserProfile

/*
 * A Kids profile must not be a way around a grown-up PIN: while one is active, adding a non-Kids profile
 * needs an adult's PIN. [ProfilePinPolicy] decides whose.
 */

/** [HubViewModel.createProfile] refused: nothing was created. */
internal class AdultPinRequiredException : IllegalStateException("An adult PIN is required to create this profile")

/** The adult whose PIN is needed to create this kind of profile now; null = no PIN needed. */
internal fun HubViewModel.profileCreationPinHolder(isKids: Boolean): UserProfile? =
    ProfilePinPolicy.profileCreationPinHolder(profileStore.getProfiles(), activeProfile.value.id, isKids)

/**
 * Checked with the shared attempt limiter, but not through verifyProfilePin: that records a PIN unlock, and this
 * PIN authorizes one creation only.
 */
internal fun HubViewModel.authorizeProfileCreation(isKids: Boolean, adultPin: String?): Boolean {
    val holder = profileCreationPinHolder(isKids) ?: return true
    return ProfilePinPolicy.authorize(true, adultPin) { attempt ->
        pinAttemptLimiter.attempt(holder.id) { profileStore.verifyPin(holder.id, attempt) }.verified
    }
}

private fun HubViewModel.createIfAllowed(
    name: String,
    avatarColorHex: Long,
    isKids: Boolean,
    adultPin: String?
): UserProfile? = try {
    createProfile(name, avatarColorHex, isKids, adultPin)
} catch (_: AdultPinRequiredException) {
    null
}

/** Settings' "Add profile": creates without switching. False = nothing was created. */
internal fun HubViewModel.createProfileFromSettings(
    name: String,
    avatarColorHex: Long,
    isKids: Boolean,
    adultPin: String? = null
): Boolean = createIfAllowed(name, avatarColorHex, isKids, adultPin) != null

/** The picker's "Add profile": creates and switches to it. False = nothing was created or switched. */
internal fun HubViewModel.createProfileFromPicker(
    name: String,
    avatarColorHex: Long,
    isKids: Boolean,
    adultPin: String? = null
): Boolean {
    val created = createIfAllowed(name, avatarColorHex, isKids, adultPin) ?: return false
    switchProfile(created.id, null)
    return true
}

/** What a screen needs to ask for the adult PIN before a creation. The default never asks. */
class AdultPinGate(
    val holderFor: (isKids: Boolean) -> UserProfile? = { null },
    val createWithPin: (name: String, avatarColorHex: Long, isKids: Boolean, pin: String) -> Boolean =
        { _, _, _, _ -> false },
    val lockoutRemainingMs: (profileId: String) -> Long = { 0L }
)

private class PendingProfile(val name: String, val color: Long, val isKids: Boolean, val holder: UserProfile)

/** The create-profile modal, followed by the shared PIN pad when [gate] names an adult. */
@Composable
internal fun CreateProfileFlow(
    gate: AdultPinGate,
    onCreate: (name: String, avatarColorHex: Long, isKids: Boolean) -> Unit,
    onClose: () -> Unit
) {
    var pending by remember { mutableStateOf<PendingProfile?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val waiting = pending
    if (waiting == null) {
        CreateProfileModal(
            onCreate = { name, color, isKids ->
                val holder = gate.holderFor(isKids)
                if (holder == null) {
                    onCreate(name, color, isKids)
                    onClose()
                } else {
                    pending = PendingProfile(name, color, isKids, holder)
                }
            },
            onDismiss = onClose
        )
    } else {
        PinEntryModal(
            title = stringResource(R.string.profile_pin_enter_title, waiting.holder.name),
            subtitle = stringResource(R.string.profile_pin_adult_create_subtitle),
            errorMessage = error,
            onSubmitPin = { entered ->
                if (gate.createWithPin(waiting.name, waiting.color, waiting.isKids, entered)) {
                    onClose()
                } else {
                    val lockMs = gate.lockoutRemainingMs(waiting.holder.id)
                    error = if (lockMs > 0L) pinLockoutText(context, lockMs) else context.getString(R.string.profile_pin_incorrect)
                }
            },
            onDismiss = onClose
        )
    }
}
