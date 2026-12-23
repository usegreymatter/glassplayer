package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update

/*
 * A content-language reload keeps the viewer and the route stack, but [reset] cancels the producers behind the
 * screens on that stack. Invariant: every cancelled load is either asked for again or its spinner is settled, for
 * the current route and for the ones under it (Back does not reload a Detail or grid it already holds).
 */

/** What [reset] is about to cancel; read before it runs. */
private class DetailWork(
    val details: Boolean,
    val season: Boolean,
    val episode: Boolean,
    val streams: Boolean,
    val collection: Boolean,
    val warmUp: Boolean
)

private fun Job?.running(): Boolean = this?.isActive == true

internal fun HubViewModel.reloadingScreens(reset: () -> Unit) {
    val detailWork = DetailWork(
        details = detailJob.running(),
        season = seasonJob.running(),
        episode = episodeStreamJob.running(),
        streams = streamsJob.running(),
        collection = collectionJob.running(),
        warmUp = warmDetailReadOnlyJob.running()
    )
    val search = _searchState.value
    val searchReplay = searchSession.replay
    val browsing = browse.state.value

    reset()

    settleCancelledSpinners()
    reloadDetail(detailWork)
    reloadSearch(search, searchReplay)
    reloadBrowse(browsing)
}

/** Flags whose producer was cancelled and would otherwise never clear them. A reload below sets its own again. */
private fun HubViewModel.settleCancelledSpinners() {
    _detailState.update {
        it.copy(
            isLoadingDetails = false, isLoadingStreams = false,
            isResolvingStream = false, resolvingStatus = null,
            isLoadingRecap = false, isLoadingEnding = false
        )
    }
    _homeState.update {
        it.copy(
            isLoadingMoreTrendingMovies = false, isLoadingMoreTrendingShows = false,
            isLoadingProvider = false, isLoadingMoreProvider = false
        )
    }
    for (i in backStack.indices) {
        val grid = backStack[i] as? HubRoute.PosterGrid ?: continue
        if (grid.isLoadingMore) backStack[i] = grid.copy(isLoadingMore = false)
    }
    val shown = _currentRoute.value as? HubRoute.PosterGrid
    if (shown != null && shown.isLoadingMore) _currentRoute.value = shown.copy(isLoadingMore = false)
}

/** The Detail whose state is held, whether it is on screen or under another route. */
private fun HubViewModel.reloadDetail(work: DetailWork) {
    val state = _detailState.value
    val meta = state.meta ?: return
    val route = backStack.filterIsInstance<HubRoute.Detail>().lastOrNull { it.meta.tmdbId == meta.tmdbId } ?: return
    if (work.details) {
        loadDetails(route.meta)
        return
    }
    val episode = state.selectedEpisode
    when {
        work.season -> loadSeasonEpisodes(meta, state.selectedSeason, seasonPreferredEpisode)
        work.episode && episode != null -> selectEpisode(episode)
        work.streams -> loadStreamsForMovie(meta)
    }
    if (work.collection) state.details?.collectionId?.let { loadCollectionAsync(it, meta.tmdbId) }
    if (work.warmUp && !work.season) warmDetailReadOnly(meta, episode?.seasonNumber, episode?.episodeNumber)
}

/** The reset empties Search. When it is on the stack, its last request is asked again in the new language. */
private fun HubViewModel.reloadSearch(before: HubSearchUiState, replay: ((Boolean) -> Unit)?) {
    if (replay == null || HubRoute.Search !in backStack) return
    if (before.query.isBlank() && before.activeChip == null && !before.isSearching) return
    _searchState.update { it.copy(selectedType = before.selectedType) }
    replay(before.isSearching)
}

/** Browse state is keyed by language, so its screens on the stack are loaded again. */
private fun HubViewModel.reloadBrowse(before: BrowseUiState) {
    if (backStack.none { it is BrowseRoute }) return
    loadBrowse()
    val grid = before.grid
    if (grid != null && backStack.any { it is BrowseRoute.Grid && it.tile == grid.tile }) {
        showBrowseGrid(BrowseGridState(grid.tile, grid.mediaType, grid.sort))
    }
    if (BrowseRoute.Pick in backStack) answerPick(before.pick.answers)
}
