package com.glassplayer.tv.hub.ui

/** Settings opens on Picture & sound unless an entry point asked for a specific category (e.g. phone setup). */
internal fun resolveInitialSettingsCategory(requested: SettingsCategory?): SettingsCategory =
    requested ?: SettingsCategory.PICTURE_SOUND

/** "Finish setup on your phone": open Settings on the phone-setup (QR) category; every other entry keeps the default. */
internal fun HubViewModel.openSettingsAtPhoneSetup() {
    if (_currentRoute.value == HubRoute.Settings) return // already open; nothing would consume the request
    pendingSettingsCategory.request(SettingsCategory.SETUP_QR)
    navigateTo(HubRoute.Settings)
    // Navigation was refused (PIN gate): do not leak the request into a later open.
    if (_currentRoute.value != HubRoute.Settings) pendingSettingsCategory.consume()
}

/**
 * One-shot hand-off of "open Settings on this category" from a caller (e.g. Finish setup on your phone) to the
 * Settings screen. [consume] returns the request once and clears it, so later opens land on the default again.
 */
internal class PendingSettingsCategory {
    private var requested: SettingsCategory? = null

    fun request(category: SettingsCategory) {
        requested = category
    }

    fun consume(): SettingsCategory? = requested.also { requested = null }
}
