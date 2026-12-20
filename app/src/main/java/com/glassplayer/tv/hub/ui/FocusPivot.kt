package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.versions.safeScrollDistance

/** Where the focused item's leading edge rests, as a fraction of the list's height from the top. */
internal const val FOCUS_PIVOT_FRACTION = 0.35f

/**
 * Pure: the one vertical focus-scroll rule. The focused item goes to the pivot, held inside the TV-safe [inset]s.
 * An item too tall for the safe area shows its start.
 */
internal fun pivotScrollDistance(offset: Float, size: Float, container: Float, inset: Float): Float {
    if (size > container - 2 * inset) return offset - inset
    return safeScrollDistance(offset - container * FOCUS_PIVOT_FRACTION, offset, size, container, inset)
}

/** Applies [pivotScrollDistance] to the vertical list [state]; nested rows keep the platform behaviour. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FocusPivotScroll(state: LazyListState, content: @Composable () -> Unit) {
    val platform = LocalBringIntoViewSpec.current
    val heightDp = LocalConfiguration.current.screenHeightDp
    val inset = with(LocalDensity.current) { (heightDp * ScreenFitRules.SAFE_FRACTION).dp.toPx() }
    val spec = remember(platform, inset, state) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                if (containerSize.toInt() != state.layoutInfo.viewportSize.height) {
                    return platform.calculateScrollDistance(offset, size, containerSize)
                }
                return pivotScrollDistance(offset, size, containerSize, inset)
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}
