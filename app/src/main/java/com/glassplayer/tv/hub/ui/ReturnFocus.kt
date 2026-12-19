package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import com.glassplayer.tv.hub.data.MediaItemMeta

/**
 * The item each screen was left from, so Back lands on it again. Home rows keep their row/index in [HubHomeUiState];
 * this covers what that cannot. In memory only and one-shot: [take] clears, and reaching Home drops the sub-screen
 * entries, so a fresh visit starts at its default focus. Holds no FocusRequester: screens move their own onto the item.
 */
internal class ReturnFocus {
    private val keys = HashMap<String, String>()

    fun save(screen: String, key: String) {
        keys[screen] = key
    }

    fun take(screen: String): String? = keys.remove(screen)

    fun clearSubScreens() {
        keys.keys.retainAll { it == HOME_CONTINUE_WATCHING }
    }

    companion object {
        /** Continue Watching reorders after playback, so Home finds that card by key, not by its old index. */
        const val HOME_CONTINUE_WATCHING = "home_cw"
    }
}

internal val returnFocus = ReturnFocus()

internal val MediaItemMeta.returnKey: String get() = "${mediaType}_$tmdbId"

/** Position of the saved item in [items], or -1 when nothing was saved or the item is gone. */
internal fun returnIndex(items: List<MediaItemMeta>, saved: String?): Int =
    if (saved == null) -1 else items.indexOfFirst { it.returnKey == saved }

/** [returnIndex] for [screen], read once on entry; falls back to -1 as soon as anything in [resetOn] changes. */
@Composable
internal fun rememberReturnIndex(screen: String, items: List<MediaItemMeta>, vararg resetOn: Any?): MutableIntState =
    remember(screen, *resetOn) { mutableIntStateOf(returnIndex(items, returnFocus.take(screen))) }

internal fun takeReturnSettingsCategory(): SettingsCategory? {
    val saved = returnFocus.take("settings")
    return SettingsCategory.entries.firstOrNull { it.name == saved }
}
