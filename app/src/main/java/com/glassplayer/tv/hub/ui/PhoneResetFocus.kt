package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.staticCompositionLocalOf

/** Where D-pad focus and the pane's scroll go once "Reset phone link" is pressed. */
internal data class PhoneResetPlan(val focusTag: String, val scrollToTop: Boolean)

/** Focus leaves the reset button for the primary one under the new QR, so one more OK cannot reset again. */
internal fun phoneResetPlan(): PhoneResetPlan = PhoneResetPlan(focusTag = "phone_primary", scrollToTop = true)

/** Carries out [phoneResetPlan]; [focus] receives the reach tag to focus. */
internal fun applyPhoneResetPlan(focus: (tag: String) -> Unit, scrollToTop: () -> Unit) {
    val plan = phoneResetPlan()
    focus(plan.focusTag)
    if (plan.scrollToTop) scrollToTop()
}

/** Provided by [PhonePaneFrame], which owns both the primary button's focus target and the scroll position. */
internal val LocalAfterPhoneReset = staticCompositionLocalOf<() -> Unit> { {} }
