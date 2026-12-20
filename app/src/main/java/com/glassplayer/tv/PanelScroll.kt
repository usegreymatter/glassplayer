package com.glassplayer.tv

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first

/**
 * Scroll distance (positive = towards the end) that brings an item fully into the viewport, 0 when it already is.
 * Root cause of the old `focusItem - 2` lead: it assumed a row count, so tall rows (2-line titles plus helper text,
 * fontScale >= 1.25) were still clipped. This works on the measured pixel geometry from LazyListState.layoutInfo.
 * An item taller than the viewport is aligned to the viewport start so its beginning stays readable.
 */
internal fun panelScrollDelta(itemOffset: Int, itemSize: Int, viewportStart: Int, viewportEnd: Int): Int {
    val itemEnd = itemOffset + itemSize
    return when {
        itemSize > viewportEnd - viewportStart -> itemOffset - viewportStart
        itemOffset < viewportStart -> itemOffset - viewportStart
        itemEnd > viewportEnd -> itemEnd - viewportEnd
        else -> 0
    }
}

/** Scrolls just enough to show list item [index] completely; no hardcoded row count. */
internal suspend fun LazyListState.revealItem(index: Int) {
    if (index < 0) return
    // First composition: wait for the first measure so the geometry is real.
    snapshotFlow { layoutInfo.visibleItemsInfo.isNotEmpty() || layoutInfo.totalItemsCount == 0 }.first { it }
    if (layoutInfo.totalItemsCount == 0) return
    var target = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
    if (target == null) {
        animateScrollToItem(index)
        target = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    }
    val delta = panelScrollDelta(target.offset, target.size, layoutInfo.viewportStartOffset, layoutInfo.viewportEndOffset)
    if (delta != 0) animateScrollBy(delta.toFloat())
}
