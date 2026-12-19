package com.glassplayer.tv.hub.versions

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import com.glassplayer.tv.hub.ui.tvSafeHorizontal
import com.glassplayer.tv.hub.ui.tvSafeVertical

/** contentPadding for a list that hosts the panel: never less than the TV-safe 5% on any side. */
@Composable
fun versionsSafeContentPadding(horizontal: Dp, vertical: Dp): PaddingValues {
    val h = tvSafeHorizontal(horizontal)
    val v = tvSafeVertical(vertical)
    return PaddingValues(horizontal = h, vertical = v)
}

/**
 * Pure: adjusts the scroll distance [base] so an item that fits between the insets also ends up between them.
 * [offset] is the item's leading edge now; after scrolling by the result it sits at `offset - result`.
 */
internal fun safeScrollDistance(base: Float, offset: Float, size: Float, container: Float, inset: Float): Float {
    val latest = container - inset - size
    if (latest < inset) return base
    return offset - (offset - base).coerceIn(inset, latest)
}

/** When a child takes focus, the host list scrolls for this whole block, not for the focused child. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.wholeBoundsIntoView(): Modifier = composed {
    val responder = remember { WholeBoundsResponder() }
    Modifier
        .onSizeChanged { responder.size = it }
        .bringIntoViewResponder(responder)
}

@OptIn(ExperimentalFoundationApi::class)
private class WholeBoundsResponder : BringIntoViewResponder {
    var size = IntSize.Zero

    override fun calculateRectForParent(localRect: Rect): Rect = size.toSize().toRect()

    override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
}
