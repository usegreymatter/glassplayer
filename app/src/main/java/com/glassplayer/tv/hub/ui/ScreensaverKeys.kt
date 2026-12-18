package com.glassplayer.tv.hub.ui

import android.view.KeyEvent

/**
 * Screensaver wake at the Activity's key entry point, so ANY key (MENU, BACK, voice, vendor keys) dismisses it
 * before any shortcut or focused item can act. One [bind] per screensaver session.
 *
 * Root cause it fixes: waking lived inside the Compose focus tree, which never sees keys that
 * `dispatchKeyEvent` handles first, or any key while focus is elsewhere.
 */
class ScreensaverKeyRouter {
    @Volatile
    private var dismiss: (() -> Unit)? = null
    private val swallowed = HashSet<Int>()

    /** Phone-remote parity: any command from the phone wakes the screen too. */
    fun wake() {
        val wake = dismiss ?: return
        dismiss = null
        wake()
    }

    fun bind(onDismiss: () -> Unit) {
        dismiss = onDismiss
    }

    fun unbind() {
        dismiss = null
    }

    /** True = eat the event. */
    fun intercept(keyCode: Int, isKeyDown: Boolean): Boolean {
        // The press that woke the screen keeps being eaten (repeats and its release).
        if (keyCode in swallowed) {
            if (!isKeyDown) swallowed.remove(keyCode)
            return true
        }
        val wake = dismiss ?: return false
        // OK keeps the D4 meaning (the overlay opens the shown title).
        if (!isKeyDown || keyCode in OK_KEYS) return false
        dismiss = null
        wake()
        // Volume and power belong to the system: they wake the screen and still work.
        if (keyCode in SYSTEM_KEYS) return false
        swallowed += keyCode
        return true
    }

    private companion object {
        val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
        val SYSTEM_KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_POWER
        )
    }
}

/** The process-wide instance the Activity and the overlay share. */
val screensaverKeys = ScreensaverKeyRouter()
