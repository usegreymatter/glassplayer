package com.glassplayer.tv.hub.versions

import android.view.KeyEvent

/**
 * Who owns the D-pad while the in-player "Switch Version" sheet is open.
 *
 * Root cause of the dead sheet: the player overlay's preview key handler consumed DPAD / OK / FF / REW for its own
 * index-driven sheets (`sheetFocusIndex`) before they ever reached the versions panel, which is Compose-focus driven,
 * and its focus effect also pulled focus back from the sheet. While SOURCES is open the panel owns those keys and the
 * focus; only Back/Escape (close the sheet) stay with the overlay.
 */
object SourcesSheetKeyPolicy {
    private val PANEL_KEYS = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN
    )

    /** True when the overlay must NOT consume [keyCode] (let it reach the focused panel row). */
    fun passesToSheet(sourcesSheetOpen: Boolean, keyCode: Int): Boolean = sourcesSheetOpen && keyCode in PANEL_KEYS

    /** The overlay pulls focus back to itself for its own sheets; never from the compose-focus-driven SOURCES sheet. */
    fun overlayReclaimsFocus(voiceOverlayVisible: Boolean, sourcesSheetOpen: Boolean): Boolean =
        !voiceOverlayVisible && !sourcesSheetOpen
}
