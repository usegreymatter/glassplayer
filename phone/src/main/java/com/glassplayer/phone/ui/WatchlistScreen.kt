package com.glassplayer.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.glassplayer.phone.R
import com.glassplayer.tv.hub.data.MediaItemMeta

@Composable
fun WatchlistScreen(
    state: UiState<List<MediaItemMeta>>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpen: (MediaItemMeta) -> Unit,
    onRemove: (MediaItemMeta) -> Unit
) {
    Column {
        ScreenHeader(stringResource(R.string.tab_watchlist))
        PosterGrid(refreshing, onRefresh, listMessage(state, refreshing, R.string.watchlist_empty)) {
            items((state as? UiState.Ready)?.data.orEmpty()) { media ->
                PosterCard(media, media.year?.toString(), { onOpen(media) }) {
                    // 48dp to touch, a smaller disc to look at.
                    IconButton(onClick = { onRemove(media) }, Modifier.align(Alignment.TopEnd).size(48.dp)) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.remove_named, media.title),
                            modifier = Modifier.size(28.dp).background(PhoneTokens.GlassCard, CircleShape).padding(5.dp)
                        )
                    }
                }
            }
        }
    }
}
