package com.glassplayer.tv.hub.versions

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.LayoutDirection

/** What the panel does with a D-pad key pressed on a row, before normal focus movement gets it. */
enum class RowKeyAction { PASS, TO_GROUP_HEADER, TO_NEXT_HEADER, TO_CHIPS }

/**
 * Pure key policy for a Full-list row, mirrored by [LayoutDirection].
 *
 * Root cause of the RTL bug: the "jump to the group header" shortcut was bound to the physical LEFT key. A row is laid
 * out `[row][Details][Order]` in reading order, so under RTL the side actions sit on the physical LEFT and the shortcut
 * swallowed the very key that reaches them. The header lies toward the START edge (LEFT in LTR, RIGHT in RTL); the side
 * actions toward the END edge. The shortcut is bound to START only, and never when the side actions lie that way.
 */
fun rowKeyAction(
    key: Key,
    layoutDirection: LayoutDirection,
    hasGroupHeader: Boolean,
    hasNextHeader: Boolean,
    sideActionsAtEnd: Boolean = true,
    underChips: Boolean = false
): RowKeyAction {
    val rtl = layoutDirection == LayoutDirection.Rtl
    val startKey = if (rtl) Key.DirectionRight else Key.DirectionLeft
    return when {
        key == Key.DirectionUp && underChips -> RowKeyAction.TO_CHIPS
        key == Key.DirectionDown && hasNextHeader -> RowKeyAction.TO_NEXT_HEADER
        key == startKey && hasGroupHeader && sideActionsAtEnd -> RowKeyAction.TO_GROUP_HEADER
        else -> RowKeyAction.PASS
    }
}
