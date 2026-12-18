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
    private var confirm: (() -> Unit)? = null
    private val swallowed = HashSet<Int>()

    /** Phone-remote parity: any command from the phone wakes the screen too. */
    fun wake() {
        val wake = dismiss ?: return
        unbind()
        wake()
    }

    /** [onConfirm] is what OK does (open the shown title). A new session forgets earlier presses. */
    fun bind(onConfirm: (() -> Unit)? = null, onDismiss: () -> Unit) {
        swallowed.clear()
        dismiss = onDismiss
        confirm = onConfirm
    }

    /** Keeps [swallowed]: the overlay unbinds right after a wake, while that key is still held. */
    fun unbind() {
        dismiss = null
        confirm = null
    }

    /** The activity stopped receiving keys, so a pending release may never arrive. */
    fun reset() {
        swallowed.clear()
    }

    /** True = eat the event. [freshPress] = a first DOWN, which proves any remembered press of the key is over. */
    fun intercept(keyCode: Int, isKeyDown: Boolean, freshPress: Boolean = false): Boolean {
        if (freshPress) swallowed.remove(keyCode)
        // The press that woke the screen keeps being eaten (repeats and its release).
        if (keyCode in swallowed) {
            if (!isKeyDown) swallowed.remove(keyCode)
            return true
        }
        val wake = dismiss ?: return false
        // OK is handled here, never by focus: the overlay may not hold focus yet, and Home must not get it.
        if (keyCode in OK_KEYS) {
            if (isKeyDown) {
                val open = confirm ?: wake
                swallowed += keyCode
                unbind()
                open()
            }
            return true
        }
        if (!isKeyDown) return false
        unbind()
        wake()
        // Volume, media and power belong to the system: they wake the screen and still work.
        if (isScreensaverSystemKey(keyCode)) return false
        swallowed += keyCode
        return true
    }

    private companion object {
        val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
    }
}

private val SYSTEM_KEYS = setOf(
    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE,
    KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_TV_POWER, KeyEvent.KEYCODE_STB_POWER, KeyEvent.KEYCODE_AVR_POWER,
    KeyEvent.KEYCODE_SLEEP, KeyEvent.KEYCODE_WAKEUP,
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_HEADSETHOOK
)

/** Keys the screensaver must leave to the system (they only wake it). */
fun isScreensaverSystemKey(keyCode: Int): Boolean = keyCode in SYSTEM_KEYS

/** The process-wide instance the Activity and the overlay share. */
val screensaverKeys = ScreensaverKeyRouter()
