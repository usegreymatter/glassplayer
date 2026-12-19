package com.glassplayer.phone.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.glassplayer.phone.R
import com.glassplayer.phone.data.ContinueItem
import com.glassplayer.tv.hub.data.MediaItemMeta

/** Continue Watching. */
@Composable
fun HomeScreen(
    state: UiState<List<ContinueItem>>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpen: (MediaItemMeta) -> Unit,
    onSignOut: () -> Unit
) {
    Column {
        ScreenHeader(stringResource(R.string.continue_watching)) { OverflowMenu(onSignOut) }
        PosterGrid(refreshing, onRefresh, listMessage(state, refreshing, R.string.home_empty)) {
            items((state as? UiState.Ready)?.data.orEmpty()) { item ->
                val subtitle = if (item.season != null && item.episode != null) {
                    stringResource(R.string.episode_code, item.season, item.episode)
                } else {
                    stringResource(R.string.percent_watched, item.progressPercent.toInt())
                }
                PosterCard(item.media, subtitle, { onOpen(item.media) }, progressPercent = item.progressPercent)
            }
        }
    }
}

@Composable
private fun OverflowMenu(onSignOut: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.sign_out)) },
                onClick = {
                    open = false
                    onSignOut()
                }
            )
        }
    }
}
