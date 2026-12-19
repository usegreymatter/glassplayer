package com.glassplayer.phone.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.glassplayer.phone.AppGraph
import com.glassplayer.phone.R
import com.glassplayer.tv.hub.data.MediaItemMeta

// Each route connects one view model to one stateless screen.

@Composable
fun HomeRoute(graph: AppGraph, session: Int, onOpen: (MediaItemMeta) -> Unit, onSignOut: () -> Unit) {
    val model = viewModel(key = "home$session") { ContinueWatchingViewModel(graph.library) }
    val state by model.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    HomeScreen(keepLast(state), state == UiState.Loading, model::refresh, onOpen, onSignOut)
}

@Composable
fun WatchlistRoute(graph: AppGraph, session: Int, onOpen: (MediaItemMeta) -> Unit, snackbar: SnackbarHostState) {
    val model = viewModel(key = "watchlist$session") { WatchlistViewModel(graph.library) }
    val state by model.state.collectAsStateWithLifecycle()
    val error by model.actionError.collectAsStateWithLifecycle()
    LifecycleResumeEffect(model) {
        model.refresh()
        onPauseOrDispose {}
    }
    val line = error?.let { stringResource(actionFailureLine(it)) }
    LaunchedEffect(line) {
        if (line != null) {
            snackbar.showSnackbar(line)
            model.clearActionError()
        }
    }
    WatchlistScreen(keepLast(state), state == UiState.Loading, model::refresh, onOpen, model::remove)
}

@Composable
fun SearchRoute(
    graph: AppGraph,
    session: Int,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpen: (MediaItemMeta) -> Unit
) {
    val model = viewModel(key = "search$session") { SearchViewModel(graph.tmdb) }
    val state by model.state.collectAsStateWithLifecycle()
    // The text outlives the process, the results do not.
    LaunchedEffect(model) {
        if (model.state.value == UiState.Ready(emptyList<MediaItemMeta>())) model.search(query)
    }
    SearchScreen(
        query = query,
        state = keepLast(state),
        refreshing = state == UiState.Loading,
        onQueryChange = {
            onQueryChange(it)
            model.search(it)
        },
        onRefresh = { model.search(query) },
        onOpen = onOpen
    )
}

@Composable
fun DetailRoute(graph: AppGraph, session: Int, tmdbId: Int, mediaType: String, onBack: () -> Unit) {
    val model = viewModel(key = "detail$session") { DetailViewModel(graph.library, graph.tmdb) }
    val state by model.state.collectAsStateWithLifecycle()
    val error by model.actionError.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    LaunchedEffect(model, tmdbId, mediaType) { model.load(tmdbId, mediaType) }
    BackHandler(onBack = onBack)

    // The shared model may still hold the previous title for a frame.
    val shown = state.let {
        if (it is UiState.Ready && (it.data.media.tmdbId != tmdbId || it.data.media.mediaType != mediaType)) {
            UiState.Loading
        } else {
            it
        }
    }
    val data = (shown as? UiState.Ready)?.data
    var previous by remember { mutableStateOf<DetailModel?>(null) }
    LaunchedEffect(data) {
        val before = previous
        previous = data
        if (before == null || data == null) return@LaunchedEffect
        val line = when {
            data.markedWatched && !before.markedWatched -> R.string.marked_watched
            data.inWatchlist && !before.inWatchlist -> R.string.added_to_watchlist
            !data.inWatchlist && before.inWatchlist -> R.string.removed_from_watchlist
            else -> return@LaunchedEffect
        }
        snackbar.showSnackbar(context.getString(line))
    }
    val errorLine = error?.let { stringResource(actionFailureLine(it)) }
    LaunchedEffect(errorLine) { errorLine?.let { snackbar.showSnackbar(it) } }

    DetailScreen(
        state = shown,
        onBack = onBack,
        onRefresh = { model.load(tmdbId, mediaType) },
        onToggleWatchlist = { model.toggleWatchlist() },
        onMarkWatched = { model.markWatched() },
        snackbar = snackbar
    )
}
