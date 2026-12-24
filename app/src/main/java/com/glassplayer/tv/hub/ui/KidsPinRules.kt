package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.UserProfile

/*
 * A Kids profile must not be a way around a grown-up PIN: while one is active, adding a non-Kids profile and every
 * way out of Kids mode need an adult's PIN. [ProfilePinPolicy] decides whose. Everything here reads the store at the
 * moment of the change; no PIN, approval or token is kept.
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
    return pinOpens(holder.id, adultPin)
}

/** Whether [pin] is the current Kids-exit holder's. Changes nothing but the attempt budget. */
internal fun HubViewModel.adultPinOpens(pin: String): Boolean =
    kidsExitPinHolder()?.let { pinOpens(it.id, pin) } == true

/** A budgeted PIN check that unlocks nothing and starts no grace window. A missing PIN never passes. */
private fun HubViewModel.pinOpens(profileId: String, pin: String?): Boolean =
    ProfilePinPolicy.authorize(true, pin) { attempt ->
        pinAttemptLimiter.attempt(profileId) { profileStore.verifyPin(profileId, attempt) }.verified
    }

/** The stored profile for an id as a caller spelled it; null = no such profile. */
private fun HubViewModel.storedProfile(profileId: String): UserProfile? {
    val id = profileId.trim()
    return profileStore.getProfiles().firstOrNull { it.id == id }
}

/** The adult whose PIN a way out of Kids mode needs now; null = none needed. */
internal fun HubViewModel.kidsExitPinHolder(): UserProfile? = activeProfile.value.let {
    ProfilePinPolicy.kidsExitPinHolder(profileStore.getProfiles(), it.id, it.isKids)
}

/** The adult to ask before switching to [profileId], which has no PIN of its own; null = nobody to ask. */
internal fun HubViewModel.switchPinHolder(profileId: String): UserProfile? {
    val target = storedProfile(profileId) ?: return null
    if (target.hasPin || target.isKids || target.id == activeProfile.value.id) return null
    return kidsExitPinHolder()
}

/** A re-read of the store may not move a guarded Kids viewer to someone else, or out of Kids mode. */
internal fun HubViewModel.mayPublishViewer(next: UserProfile, profiles: List<UserProfile>): Boolean {
    val current = activeProfile.value
    if (next.id == current.id && next.isKids) return true
    return ProfilePinPolicy.kidsExitPinHolder(profiles, current.id, current.isKids) == null
}

/** The profile [HubViewModel.switchProfile] may enter; null = unknown id, or a needed PIN is missing or wrong. */
internal fun HubViewModel.switchTarget(profileId: String, pin: String?): UserProfile? {
    val target = storedProfile(profileId) ?: return null
    val allowed = when {
        // A target with its own PIN needs that one. From Kids it is checked without starting a grace window.
        target.hasPin && activeProfile.value.isKids -> pinOpens(target.id, pin)
        target.hasPin -> verifyProfilePin(target.id, pin.orEmpty())
        else -> switchPinHolder(target.id).let { it == null || pinOpens(it.id, pin) }
    }
    return target.takeIf { allowed }
}

/**
 * The adult's PIN, and [target]'s own as well when [ownToo] and they are different profiles. With one PIN to check
 * it may arrive as either argument; with two, [adultPin] is the adult's and [currentPin] the target's.
 */
private fun HubViewModel.adultAllows(
    holder: UserProfile,
    target: UserProfile,
    ownToo: Boolean,
    currentPin: String?,
    adultPin: String?
): Boolean {
    val both = ownToo && target.hasPin && target.id != holder.id
    return pinOpens(holder.id, if (both) adultPin else adultPin ?: currentPin) &&
        (!both || pinOpens(target.id, currentPin))
}

/** The profile whose Kids flag may be flipped now; null = refused. */
internal fun HubViewModel.kidsToggleTarget(profileId: String, currentPin: String?, adultPin: String?): UserProfile? {
    val target = storedProfile(profileId) ?: return null
    val holder = kidsExitPinHolder()
    val allowed = if (holder != null) {
        // The adult's PIN stands in for the active Kids profile's own; another protected Kids profile needs both.
        adultAllows(holder, target, target.isKids && target.id != activeProfile.value.id, currentPin, adultPin)
    } else {
        !(target.hasPin && (target.isKids || currentPin != null)) ||
            (currentPin != null && verifyProfilePin(target.id, currentPin))
    }
    if (!allowed) showToast(str(R.string.home_toast_pin_for_kids))
    return target.takeIf { allowed }
}

/** The profile that may be deleted now; null = refused. A protected one still needs its own PIN. */
internal fun HubViewModel.deletionTarget(profileId: String, currentPin: String?, adultPin: String?): UserProfile? {
    val target = storedProfile(profileId) ?: return null
    // The main profile is never deleted, so no adult is asked for it.
    val holder = kidsExitPinHolder().takeUnless { target.id == ProfileStore.DEFAULT_PROFILE_ID }
    val allowed = if (holder != null) {
        adultAllows(holder, target, true, currentPin, adultPin)
    } else {
        ProfilePinPolicy.authorize(target.hasPin, currentPin) { verifyProfilePin(target.id, it) }
    }
    if (!allowed) showToast(str(R.string.home_toast_pin_delete))
    return target.takeIf { allowed }
}

/** The profile whose PIN may be set or removed now; null = refused. The active profile's own PIN is its own business. */
internal fun HubViewModel.pinChangeTarget(profileId: String, currentPin: String?, adultPin: String?): UserProfile? {
    val target = storedProfile(profileId) ?: return null
    val holder = kidsExitPinHolder().takeUnless { target.id == activeProfile.value.id }
    val allowed = if (holder != null) {
        adultAllows(holder, target, true, currentPin, adultPin)
    } else {
        ProfilePinPolicy.authorize(target.hasPin, currentPin) { verifyProfilePin(target.id, it) }
    }
    if (!allowed) showToast(str(R.string.home_toast_pin_current_first))
    return target.takeIf { allowed }
}

/** Settings' "Add profile": creates without switching. False = nothing was created. */
internal fun HubViewModel.createProfileFromSettings(
    name: String,
    avatarColorHex: Long,
    isKids: Boolean,
    adultPin: String? = null
): Boolean = try {
    createProfile(name, avatarColorHex, isKids, adultPin)
    true
} catch (_: AdultPinRequiredException) {
    false
}

/** The picker's "Add profile": creates and switches to it. True only when the switch happened. */
internal fun HubViewModel.createProfileFromPicker(
    name: String,
    avatarColorHex: Long,
    isKids: Boolean,
    adultPin: String? = null
): Boolean = try {
    createAndSelectProfile(name, avatarColorHex, isKids, adultPin)
} catch (_: AdultPinRequiredException) {
    false
}

/** What a screen needs to ask for an adult PIN. The default never asks. */
class AdultPinGate(
    val holderFor: (isKids: Boolean) -> UserProfile? = { null },
    val createWithPin: (name: String, avatarColorHex: Long, isKids: Boolean, pin: String) -> Boolean =
        { _, _, _, _ -> false },
    val lockoutRemainingMs: (profileId: String) -> Long = { 0L },
    /** Whom the picker asks before entering a profile that has no PIN of its own. */
    val switchHolder: (profileId: String) -> UserProfile? = { null },
    /** Settings' Kids switch and delete. */
    val kidsExit: KidsExitControls = KidsExitControls()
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
