package com.glassplayer.tv.hub.ui

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode

/**
 * Returns true if [keyCode] is a dedicated TV remote voice/assistant key that never
 * collides with text-field typing (`KEYCODE_VOICE_ASSIST`, `KEYCODE_ASSIST`, `KEYCODE_BOOKMARK`,
 * Google TV Streamer Star/Favorite `KEYCODE_MACRO_1`).
 */
fun isDedicatedVoiceHardwareKeyCode(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_VOICE_ASSIST,
    KeyEvent.KEYCODE_ASSIST,
    KeyEvent.KEYCODE_BOOKMARK,
    KeyEvent.KEYCODE_MACRO_1,
    KeyEvent.KEYCODE_MACRO_2,
    KeyEvent.KEYCODE_MACRO_3,
    KeyEvent.KEYCODE_MACRO_4,
    KeyEvent.KEYCODE_SEARCH -> true
    else -> false
}

/**
 * Pure-Kotlin helper identifying TV remote buttons that invoke GlassPlayer Voice AI:
 * Star / Favorite (`KEYCODE_MACRO_1` on Google TV Streamer, `KEYCODE_STAR`, `KEYCODE_BOOKMARK`),
 * Voice Assist (`KEYCODE_VOICE_ASSIST`, `KEYCODE_ASSIST`), Search (`KEYCODE_SEARCH`), Menu, Info, and Guide.
 */
fun isVoiceShortcutKeyCode(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_SEARCH,
    KeyEvent.KEYCODE_STAR,
    KeyEvent.KEYCODE_MACRO_1,
    KeyEvent.KEYCODE_MACRO_2,
    KeyEvent.KEYCODE_MACRO_3,
    KeyEvent.KEYCODE_MACRO_4,
    KeyEvent.KEYCODE_VOICE_ASSIST,
    KeyEvent.KEYCODE_ASSIST,
    KeyEvent.KEYCODE_BOOKMARK,
    KeyEvent.KEYCODE_MENU,
    KeyEvent.KEYCODE_INFO,
    KeyEvent.KEYCODE_GUIDE -> true
    else -> false
}

fun isVoiceShortcutKey(key: Key): Boolean = isVoiceShortcutKeyCode(key.nativeKeyCode)

/**
 * Determines whether a hardware key press should invoke Voice, ensuring keys that can
 * occur while typing in a text field (e.g. `KEYCODE_STAR` or `KEYCODE_SEARCH`) are never
 * hijacked when text input is active.
 */
fun shouldHandleVoiceShortcutKey(
    keyCode: Int,
    isTextInputActive: Boolean
): Boolean {
    if (!isVoiceShortcutKeyCode(keyCode)) return false
    if (isDedicatedVoiceHardwareKeyCode(keyCode)) return true
    return !isTextInputActive
}
