package com.glassplayer.tv.hub.ui

/**
 * A requested landing category may only be replaced by the user. The sidebar selects whatever gets focus, so
 * focus the system hands out by itself (the first entry, Picture & sound) before the first key press must not
 * win over "open Phone setup". Entries with no special request (the default) are never held.
 */
internal class SettingsLanding(private val target: SettingsCategory) {
    private var userActed = target == SettingsCategory.PICTURE_SOUND

    /** A repeat belongs to a key held since before Settings opened, so only a fresh press counts. */
    fun onUserKey(repeatCount: Int = 0) {
        if (repeatCount == 0) userActed = true
    }

    /** Whether [focused] may become the selected category. */
    fun accepts(focused: SettingsCategory): Boolean = userActed || focused == target
}
