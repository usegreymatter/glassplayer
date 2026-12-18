package com.glassplayer.tv.hub.versions

/** Whether the key press was eaten by the gate or should continue to the focused UI. */
enum class Consumed { YES, NO }

/**
 * Pure policy for the ambient screensaver: the key that wakes it is swallowed (so waking never also
 * activates whatever is focused underneath); every following key passes through. One instance per host screen.
 *
 * Root cause it fixes: the wake key used to both dismiss the overlay AND reach the focused item (a "click" the
 * viewer never meant). The gate remembers it already swallowed for the current screensaver session, so a
 * second key that arrives before the overlay's state has recomposed away still passes. A session starts when the
 * screensaver turns active, not when a key happens to be seen while it is off.
 */
class ScreensaverWakeGate {
    private var active = false
    private var swallowedThisSession = false

    /** The host reports every change of its screensaver flag; off -> on starts a new session. */
    fun onScreensaverActive(showing: Boolean) {
        if (showing && !active) swallowedThisSession = false
        active = showing
    }

    /**
     * Wiring helper for the host's key path (runs before children). True = eat the event and dismiss the overlay.
     * Only the first KeyDown of a screensaver session is eaten; OK is left to the overlay itself ("open this title")
     * and never changes the gate.
     */
    fun swallowsWakeKey(isKeyDown: Boolean, screensaverShowing: Boolean, isOkKey: Boolean): Boolean {
        onScreensaverActive(screensaverShowing)
        if (!isKeyDown || isOkKey) return false
        return onKey(screensaverShowing) == Consumed.YES
    }

    fun onKey(screensaverShowing: Boolean): Consumed {
        onScreensaverActive(screensaverShowing)
        if (!screensaverShowing || swallowedThisSession) return Consumed.NO
        swallowedThisSession = true
        return Consumed.YES
    }
}
