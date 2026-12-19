package com.glassplayer.phone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.phone.R

private val ButtonShape = RoundedCornerShape(10.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(
    state: UiState<DetailModel>,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onToggleWatchlist: () -> Unit,
    onMarkWatched: () -> Unit,
    snackbar: SnackbarHostState = remember { SnackbarHostState() }
) {
    Scaffold(
        modifier = Modifier.background(PhoneTokens.BackgroundBrush),
        containerColor = Color.Transparent,
        contentColor = PhoneTokens.TextPrimary,
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            IconButton(onClick = onBack, Modifier.padding(start = 4.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            PullToRefreshBox(state == UiState.Loading, onRefresh, Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (state) {
                        UiState.Loading -> Unit
                        is UiState.Failure -> CalmLine(stringResource(loadFailureLine(state)))
                        is UiState.Ready -> Title(state.data, onToggleWatchlist, onMarkWatched)
                    }
                }
            }
        }
    }
}

@Composable
private fun Title(model: DetailModel, onToggleWatchlist: () -> Unit, onMarkWatched: () -> Unit) {
    val media = model.media
    val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    Poster(media, Modifier.width(168.dp))
    Text(media.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    media.year?.let { Text(it.toString(), color = PhoneTokens.TextMuted, fontSize = 13.sp) }
    Button(onClick = onToggleWatchlist, modifier = button, shape = ButtonShape) {
        Text(stringResource(if (model.inWatchlist) R.string.remove_from_watchlist else R.string.add_to_watchlist))
    }
    OutlinedButton(onClick = onMarkWatched, modifier = button, enabled = !model.markedWatched, shape = ButtonShape) {
        val label = when {
            model.markedWatched -> R.string.watched
            media.mediaType == "tv" -> R.string.mark_show_watched
            else -> R.string.mark_watched
        }
        Text(stringResource(label))
    }
    if (media.overview.isNotBlank()) {
        Text(
            media.overview,
            Modifier.fillMaxWidth(),
            color = PhoneTokens.TextSecondary,
            fontSize = 13.5.sp,
            lineHeight = 21.sp
        )
    }
}
