package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import com.glassplayer.tv.hub.browse.BrowseCatalog
import com.glassplayer.tv.hub.data.MediaItemMeta

/** Connects the Browse routes to the view model; the screens themselves take plain state and callbacks. */
@Composable
internal fun BrowseRouteHost(viewModel: HubViewModel, route: BrowseRoute) {
    val profile by viewModel.activeProfile.collectAsState()
    val state by viewModel.browse.state.collectAsState()
    val configuration = LocalConfiguration.current
    val owner = remember(profile, configuration) { viewModel.browseOwner() }
    LaunchedEffect(owner) { viewModel.loadBrowse() }
    // Another profile's (or language's) tiles are never drawn, not even for one frame.
    val current = state.takeIf { it.owner == owner } ?: return
    val kids = profile.isKids
    val open: (MediaItemMeta) -> Unit = { viewModel.navigateTo(HubRoute.Detail(it)) }

    when (route) {
        BrowseRoute.Main -> BrowseScreen(
            rows = remember(kids) { BrowseCatalog.rows(kids) },
            genreNames = current.genreNames,
            art = current.art,
            savedFocus = viewModel.browse.focus["$owner|main"],
            onFocused = { viewModel.browse.focus["$owner|main"] = it },
            onTile = viewModel::openBrowseTile,
            onJustPlay = viewModel::browseJustPlay,
            onHelpPick = viewModel::openBrowsePick
        )

        is BrowseRoute.Grid -> {
            LaunchedEffect(owner, route.tile) { viewModel.ensureBrowseGrid(route.tile) }
            val grid = current.grid?.takeIf { it.tile == route.tile } ?: return
            BrowseGridScreen(
                title = browseTileLabel(grid.tile, current.genreNames),
                grid = grid,
                hasTmdbKey = viewModel.tmdbClient.hasApiKey(),
                savedFocus = viewModel.browse.focus["$owner|grid"],
                onFocused = { viewModel.browse.focus["$owner|grid"] = it },
                onShow = { type, sort ->
                    viewModel.browse.focus.remove("$owner|grid")
                    viewModel.showBrowseGrid(BrowseGridState(grid.tile, type, sort))
                },
                onLoadMore = { viewModel.loadMoreBrowse() },
                onOpen = open,
                onBack = { viewModel.navigateBack() }
            )
        }

        BrowseRoute.Pick -> BrowsePickScreen(
            kidsViewer = kids,
            pick = current.pick,
            genreNames = current.genreNames,
            savedFocus = viewModel.browse.focus["$owner|pick"],
            onFocused = { viewModel.browse.focus["$owner|pick"] = it },
            onAnswer = viewModel::answerPick,
            onRetry = { viewModel.loadPicks(current.pick.answers) },
            onOpen = open,
            onStepBack = viewModel::pickBack,
            onExit = { viewModel.navigateBack() }
        )
    }
}
