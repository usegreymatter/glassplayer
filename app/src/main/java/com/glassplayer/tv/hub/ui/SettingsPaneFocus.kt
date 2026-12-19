package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/**
 * The one D-pad contract for Settings.
 *
 * Root cause it removes: the sidebar and the pane shared one 2D focus search, so a vertical key could be won by the
 * other region. A sidebar entry selects its category on focus, so such a jump also unmounted the pane being walked.
 *
 * - A pane is a focus group: UP/DOWN never leave it, and only the start-ward key exits to the sidebar.
 * - Items that are always composed (sidebar entries, phone pane) also get explicit vertical neighbours. Do not chain
 *   lazy-list items: a requester whose node is not composed cannot take focus.
 */

internal enum class PaneMove { UP, DOWN, LEFT, RIGHT, OTHER }

internal enum class PaneExit { STAY, SIDEBAR, DEFAULT }

/**
 * What happens when focus tries to leave a pane with [move]. With [sidebarAbove] (compact chip row) nothing is
 * restricted. [PaneMove.OTHER] (programmatic moves, entering a dialog) is never blocked.
 */
internal fun paneExit(move: PaneMove, rtl: Boolean, sidebarAbove: Boolean): PaneExit {
    if (sidebarAbove || move == PaneMove.OTHER) return PaneExit.DEFAULT
    val toSidebar = if (rtl) PaneMove.RIGHT else PaneMove.LEFT
    return if (move == toSidebar) PaneExit.SIDEBAR else PaneExit.STAY
}

/** Vertical neighbours of one item; null at either end of the list. */
internal data class PaneLink<T>(val up: T?, val down: T?)

/** Chains [ordered] (top to bottom) into up/down neighbours. */
internal fun <T> paneChain(ordered: List<T>): Map<T, PaneLink<T>> =
    ordered.withIndex().associate { (i, item) -> item to PaneLink(ordered.getOrNull(i - 1), ordered.getOrNull(i + 1)) }

/** Applies [link]; an end of the chain stays put, except that [exitTop] lets UP leave from the first item. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.paneChainItem(link: PaneLink<FocusRequester>, exitTop: Boolean = false): Modifier =
    focusProperties {
        up = link.up ?: if (exitTop) FocusRequester.Default else FocusRequester.Cancel
        down = link.down ?: FocusRequester.Cancel
    }

private fun paneMove(direction: FocusDirection): PaneMove = when (direction) {
    FocusDirection.Up -> PaneMove.UP
    FocusDirection.Down -> PaneMove.DOWN
    FocusDirection.Left -> PaneMove.LEFT
    FocusDirection.Right -> PaneMove.RIGHT
    else -> PaneMove.OTHER
}

/** Hosts whichever Settings pane is selected, so every pane is under the same contract. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SettingsPaneHost(sidebar: FocusRequester, sidebarAbove: Boolean, content: @Composable () -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        Modifier
            .fillMaxSize()
            .focusProperties {
                exit = { direction ->
                    when (paneExit(paneMove(direction), rtl, sidebarAbove)) {
                        PaneExit.STAY -> FocusRequester.Cancel
                        PaneExit.SIDEBAR -> sidebar
                        PaneExit.DEFAULT -> FocusRequester.Default
                    }
                }
            }
            .focusGroup()
    ) { content() }
}
