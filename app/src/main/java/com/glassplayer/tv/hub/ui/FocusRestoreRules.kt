package com.glassplayer.tv.hub.ui

/**
 * The Library card that holds the grid's FocusRequester: the long-pressed one while [menuIdx] is set, else the one
 * the screen was left from. Removing the last card from its quick menu leaves [menuIdx] one past the end.
 */
internal fun libraryAnchorIndex(menuIdx: Int, returnIdx: Int, lastIndex: Int): Int =
    if (menuIdx >= 0) menuIdx.coerceAtMost(lastIndex) else returnIdx.coerceAtLeast(0)

/**
 * Where a Home row's focus index must move once the played card's position [playedIdx] is known, or null to leave it.
 * Continue Watching reorders after playback; [syncedIdx] is the last index set from that, so a row the user has
 * since moved along ([focusedIdx] differs) is left alone.
 */
internal fun playedSyncTarget(playedIdx: Int?, focusedIdx: Int, syncedIdx: Int): Int? =
    playedIdx?.takeIf { focusedIdx == syncedIdx && it != syncedIdx }
