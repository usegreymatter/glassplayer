package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R

/** A voice lookup made during playback: [open] a match, otherwise explain with a [toast]. */
internal suspend fun <T : Any> openOrExplain(
    lookup: suspend () -> T?,
    stillPlaying: () -> Boolean,
    open: (T) -> Unit,
    toast: (Int) -> Unit
) {
    openOnlyOnMatch(
        lookup = lookup,
        stillPlaying = stillPlaying,
        open = open,
        reject = { toast(R.string.home_toast_command_unsupported) },
        onError = { toast(R.string.home_error_search) }
    )
}
