package com.glassplayer.tv.hub.versions

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.LayoutDirection

/**
 * Pure D-pad moves into and along the chip strip.
 *
 * Root cause of the unreachable chips: the panel's key policy owned DOWN, START and paging but not UP, so getting from
 * the list into the pinned strip (a separate sticky item drawn over the rows) was left to 2D focus search.
 */
internal object VersionsChipNav {
    /** True for the row directly under the strip: UP from it goes to the chips. */
    fun isFirstRowUnderChips(rows: List<VersionsRow>, index: Int): Boolean =
        index == 1 && rows.firstOrNull() == VersionsRow.Chips

    /** The chip one step along the strip in reading order; null when [key] is not horizontal or there is no chip. */
    fun neighbour(chipKeys: List<String>, current: String, key: Key, layoutDirection: LayoutDirection): String? {
        val rtl = layoutDirection == LayoutDirection.Rtl
        val step = when (key) {
            Key.DirectionRight -> if (rtl) -1 else 1
            Key.DirectionLeft -> if (rtl) 1 else -1
            else -> return null
        }
        val at = chipKeys.indexOf(current)
        return if (at < 0) null else chipKeys.getOrNull(at + step)
    }
}
