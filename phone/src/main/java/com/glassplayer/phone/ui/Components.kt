package com.glassplayer.phone.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.phone.R
import com.glassplayer.tv.hub.data.MediaItemMeta

private val PosterShape = RoundedCornerShape(9.dp)

@Composable
fun Poster(media: MediaItemMeta, modifier: Modifier = Modifier, overlay: @Composable BoxScope.() -> Unit = {}) {
    val tint = PhoneTokens.PosterTints[Math.floorMod(media.tmdbId, PhoneTokens.PosterTints.size)]
    Box(
        modifier
            .aspectRatio(2f / 3f)
            .clip(PosterShape)
            .background(tint)
            .border(1.dp, PhoneTokens.GlassBorder, PosterShape)
    ) {
        media.posterUrl()?.let {
            AsyncImage(it, contentDescription = null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
        overlay()
    }
}

/** [progressPercent] is 0..100. [action] sits on the poster's top end corner. */
@Composable
fun PosterCard(
    media: MediaItemMeta,
    subtitle: String?,
    onClick: () -> Unit,
    progressPercent: Float? = null,
    action: @Composable BoxScope.() -> Unit = {}
) {
    Column(Modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Poster(media, Modifier.fillMaxWidth()) {
            if (progressPercent != null) ProgressBar(progressPercent / 100f)
            action()
        }
        Text(media.title, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (subtitle != null) {
            Text(subtitle, color = PhoneTokens.TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun BoxScope.ProgressBar(fraction: Float) {
    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(PhoneTokens.ProgressTrack)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(PhoneTokens.Accent))
    }
}

@Composable
fun ScreenHeader(title: String, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        trailing()
    }
}

@Composable
fun CalmLine(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.fillMaxWidth().padding(vertical = 32.dp),
        color = PhoneTokens.TextSecondary,
        fontSize = 14.sp,
        textAlign = TextAlign.Center
    )
}

@StringRes
fun loadFailureLine(failure: UiState.Failure): Int = when (failure) {
    UiState.NoConnection -> R.string.no_connection_pull
    UiState.SignedOut -> R.string.signed_out
    UiState.Error -> R.string.error_pull
}

@StringRes
fun actionFailureLine(failure: UiState.Failure): Int = when (failure) {
    UiState.NoConnection -> R.string.no_connection_retry
    UiState.SignedOut -> R.string.signed_out
    UiState.Error -> R.string.error_retry
}

/** The one calm line a list shows instead of items, or null when there is nothing to say. */
@Composable
fun <T> listMessage(state: UiState<List<T>>, refreshing: Boolean, @StringRes empty: Int): String? = when (state) {
    UiState.Loading -> null
    is UiState.Ready -> if (state.data.isEmpty() && !refreshing) stringResource(empty) else null
    is UiState.Failure -> stringResource(loadFailureLine(state))
}

/** Holds the last answer on screen while the next one loads, so a refresh does not blank the page. */
@Composable
fun <T> keepLast(state: UiState<T>): UiState<T> {
    val holder = remember { Holder<T>() }
    if (state != UiState.Loading) holder.last = state
    return holder.last
}

private class Holder<T> {
    var last: UiState<T> = UiState.Loading
}

/** Three poster columns with pull-to-refresh. The grid is always there so an empty page can be pulled. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PosterGrid(refreshing: Boolean, onRefresh: () -> Unit, message: String?, content: LazyGridScope.() -> Unit) {
    PullToRefreshBox(refreshing, onRefresh, Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            GridCells.Fixed(3),
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (message != null) item(span = { GridItemSpan(maxLineSpan) }) { CalmLine(message) }
            content()
        }
    }
}
