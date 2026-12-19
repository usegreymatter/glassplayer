package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.focus.SafeFocus

/** What a stacked row is showing right now. Every kind puts the row's requester on one focusable node. */
internal enum class RowContent { EXPLORE, SKELETON, RETRY, CARDS }

internal fun rowContent(
    isExplore: Boolean,
    hasCards: Boolean,
    isLoading: Boolean,
    isLazyRemote: Boolean,
    needsRetry: Boolean
): RowContent = when {
    isExplore -> RowContent.EXPLORE
    hasCards -> RowContent.CARDS
    isLoading || (isLazyRemote && !needsRetry) -> RowContent.SKELETON
    else -> RowContent.RETRY
}

/** Item that carries the row's requester: the last focused card clamped to what exists now, else the first item. */
internal fun rowTargetIndex(content: RowContent, focusedIdx: Int, cardCount: Int): Int =
    if (content == RowContent.CARDS) SafeFocus.clampIndex(focusedIdx, cardCount) else 0

/**
 * Which placeholder kind holds focus after a focus event of a [node] placeholder. A loss reported while the row
 * already shows something else ([live]) is the node being removed, so the hold is kept and focus can be handed on.
 */
internal fun heldAfterFocusEvent(
    held: RowContent?,
    node: RowContent,
    live: RowContent,
    wasFocused: Boolean,
    isFocused: Boolean
): RowContent? = when {
    isFocused -> node
    wasFocused && live == node -> null
    else -> held
}

internal fun reclaimsFocus(held: RowContent?, now: RowContent): Boolean = held != null && held != now

/**
 * Where focus goes after a list of focusable things changed: unchanged while the focused one is still there, else the
 * first newly added one, else whatever now sits where it was. Null only when the new list is empty.
 */
internal object FocusAfterMutation {
    fun <K> target(oldKeys: List<K>, newKeys: List<K>, focusedKey: K?): K? {
        if (focusedKey != null && focusedKey in newKeys) return focusedKey
        val old = oldKeys.toHashSet()
        return newKeys.firstOrNull { it !in old }
            ?: newKeys.getOrNull(oldKeys.indexOf(focusedKey).coerceIn(0, (newKeys.size - 1).coerceAtLeast(0)))
    }
}

/** DOWN from the top capsule goes to the always-composed rows container, never to one particular card. */
internal fun <T> capsuleDownTarget(deckCount: Int, rowsAnchor: T, fallback: T): T =
    if (deckCount > 0) rowsAnchor else fallback
