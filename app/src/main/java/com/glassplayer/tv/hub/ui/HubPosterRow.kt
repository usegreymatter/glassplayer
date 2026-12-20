package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp

/**
 * Pure: how far a row scrolls for a focused item. Zero while the item sits inside both [inset]s, otherwise just
 * enough to bring it back. The TV default pivots the focused card and would scroll a fully visible one.
 */
internal fun rowScrollDistance(offset: Float, size: Float, container: Float, inset: Float): Float {
    val latest = container - inset - size
    return when {
        offset < inset || latest < inset -> offset - inset
        offset > latest -> offset - latest
        else -> 0f
    }
}

/**
 * Horizontal row of cards. It pads itself (sides by [sidePadding], top and bottom so the focus scale and outline
 * are not clipped), so the host must not add side padding of its own.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun <T> HubPosterRow(
    items: List<T>,
    key: ((T) -> Any)?,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    sidePadding: Dp = HubSafeArea.Horizontal,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    /** Optional last cell after [items] (a loading spinner, a "View all" tile). */
    trailing: (@Composable () -> Unit)? = null,
    itemContent: @Composable (T) -> Unit
) {
    val inset = with(LocalDensity.current) { sidePadding.toPx() }
    val spec = remember(inset) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                rowScrollDistance(offset, size, containerSize, inset)
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
        LazyRow(
            modifier = modifier,
            state = state,
            contentPadding = PaddingValues(start = sidePadding, top = HubSpace.S12, end = sidePadding, bottom = HubSpace.S12),
            horizontalArrangement = Arrangement.spacedBy(HubSpace.S16),
            verticalAlignment = verticalAlignment
        ) {
            items(items, key = key) { itemContent(it) }
            if (trailing != null) item(key = "poster_row_trailing") { trailing() }
        }
    }
}
