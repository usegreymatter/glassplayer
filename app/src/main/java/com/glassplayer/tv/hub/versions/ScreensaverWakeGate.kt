package com.glassplayer.tv.hub.versions

/** Whether the key press was eaten by the gate or should continue to the focused UI. */
enum class Consumed { YES, NO }

/**
 * Pure policy for the ambient screensaver: the key that wakes it is swallowed (so waking never also
 * activates whatever is focused underneath); every following key passes through. One instance per host screen.
 *
 * Root cause it fixes: the wake key used to both dismiss the overlay AND reach the focused item (a "click" the
 * viewer never meant). The gate remembers it already swallowed for the current screensaver session, so a
 * second key that arrives before the overlay's state has recomposed away still passes.
 */
class ScreensaverWakeGate {
    private var swallowedThisSession = false

    /**
     * Wiring helper for the host's key path (runs before children). True = eat the event and dismiss the overlay.
     * Only the first KeyDown of a screensaver session is eaten; OK is left to the overlay itself ("open this title").
     */
    fun swallowsWakeKey(isKeyDown: Boolean, screensaverShowing: Boolean, isOkKey: Boolean): Boolean {
        if (!isKeyDown) return false
        return onKey(screensaverShowing) == Consumed.YES && !isOkKey
    }

    fun onKey(screensaverShowing: Boolean): Consumed {
        if (!screensaverShowing) {
            swallowedThisSession = false
            return Consumed.NO
        }
        if (swallowedThisSession) return Consumed.NO
        swallowedThisSession = true
        return Consumed.YES
    }
}
