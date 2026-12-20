package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The Detail page's one vertical scroller and its focus-scroll rule. Shared with DetailDpadScrollGateTest, so the
 * D-pad gate walks the same host the screen ships.
 */
@Composable
internal fun DetailScrollHost(
    state: LazyListState,
    contentPadding: PaddingValues,
    rowOwner: String = "",
    content: LazyListScope.() -> Unit
) {
    FocusPivotScroll(state) {
        CompositionLocalProvider(LocalRowOwner provides rowOwner) {
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
                // Tight enough for version rows; each section adds its own top gap on top (22dp between sections).
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        }
    }
}
