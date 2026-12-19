package com.glassplayer.tv.hub.versions

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.glassplayer.tv.hub.ui.ScreenFitRules
import com.glassplayer.tv.hub.ui.tvSafeHorizontal
import com.glassplayer.tv.hub.ui.tvSafeVertical

/** Room above the panel for the host's "Available versions" header and its list spacing. */
private const val HEADER_ALLOWANCE_DP = 56
private const val PANEL_MAX_HEIGHT_DP = 560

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

/** Keeps focus scrolling of the host list [state] inside the safe inset; nested rows keep the platform behaviour. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VersionsSafeScroll(state: LazyListState, content: @Composable () -> Unit) {
    val platform = LocalBringIntoViewSpec.current
    val heightDp = LocalConfiguration.current.screenHeightDp
    val inset = with(LocalDensity.current) { (heightDp * ScreenFitRules.SAFE_FRACTION).dp.toPx() }
    val spec = remember(platform, inset, state) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val base = platform.calculateScrollDistance(offset, size, containerSize)
                if (containerSize.toInt() != state.layoutInfo.viewportSize.height) return base
                return safeScrollDistance(base, offset, size, containerSize, inset)
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * For the panel list nested in a host list: it is never taller than the safe area, and the host scrolls to the
 * WHOLE panel (not the focused row), so the chip strip is not pushed past the top inset.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.versionsSafePanel(): Modifier = composed {
    val safeHeight = LocalConfiguration.current.screenHeightDp * (1f - 2 * ScreenFitRules.SAFE_FRACTION)
    val maxHeight = (safeHeight - HEADER_ALLOWANCE_DP).coerceAtMost(PANEL_MAX_HEIGHT_DP.toFloat())
    Modifier
        .heightIn(max = maxHeight.dp)
        .wholeBoundsIntoView()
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
