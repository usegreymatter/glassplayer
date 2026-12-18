package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Scrolls the initial profile into the composed window, then focuses it. Never throws for focus: each requestFocus is
 * guarded (one retry next frame; CancellationException is rethrown, never swallowed), and if the target stays invisible
 * for 1s or unattached, focus falls back to the first visible tile ([onFallbackIndex] tells the row which tile to wire).
 */
internal suspend fun focusInitialProfileTile(
    rowState: LazyListState,
    profileIds: List<String>,
    targetId: String?,
    targetFocus: FocusRequester,
    fallbackFocus: FocusRequester,
    onFallbackIndex: (Int) -> Unit
) {
    fun visible() = rowState.layoutInfo.visibleItemsInfo.map { it.index }
    val plan = profileFocusPlan(profileIds, targetId, visible()) ?: return
    var targetVisible = true
    if (plan.needsScroll) {
        rowState.scrollToItem(plan.index)
        targetVisible = withTimeoutOrNull(1_000L) {
            snapshotFlow { plan.index in visible() }.first { it }
        } != null
    }
    withFrameNanos { }
    suspend fun tryFocus(requester: FocusRequester): Boolean {
        for (attempt in 0..1) {
            try {
                requester.requestFocus()
                return true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (notAttached: IllegalStateException) {
                if (attempt == 0) withFrameNanos { }
            }
        }
        return false
    }
    if (targetVisible && tryFocus(targetFocus)) return
    onFallbackIndex(profileFallbackFocusIndex(visible(), profileIds.size, plan.index) ?: return)
    withFrameNanos { }
    tryFocus(fallbackFocus)
}

/** Who's Watching opens focused on the last-used (active) profile; falls back to the first profile. */
internal fun initialProfileFocusId(profileIds: List<String>, activeId: String): String? =
    if (activeId in profileIds) activeId else profileIds.firstOrNull()

/** Where the initial-focus target sits in the lazy row and whether it must be scrolled into the composed window first. */
internal data class ProfileFocusPlan(val index: Int, val needsScroll: Boolean)

/**
 * Root cause it encodes: a lazy item outside the composed window has no attached FocusRequester, so focus can only be
 * requested after the target index is visible. Null when the target is not in [profileIds].
 */
internal fun profileFocusPlan(profileIds: List<String>, targetId: String?, visibleIndices: List<Int>): ProfileFocusPlan? {
    if (targetId == null) return null
    val index = profileIds.indexOf(targetId)
    if (index < 0) return null
    return ProfileFocusPlan(index, needsScroll = index !in visibleIndices)
}

/**
 * Focus must never crash: when the target tile never becomes visible (or its requester stays unattached) focus falls back
 * to the first visible profile tile. Null when no profile tile is visible (nothing focusable to fall back to).
 */
internal fun profileFallbackFocusIndex(visibleIndices: List<Int>, profileCount: Int, targetIndex: Int = -1): Int? {
    val visible = visibleIndices.filter { it in 0 until profileCount }
    return visible.filter { it != targetIndex }.minOrNull() ?: visible.minOrNull()
}
