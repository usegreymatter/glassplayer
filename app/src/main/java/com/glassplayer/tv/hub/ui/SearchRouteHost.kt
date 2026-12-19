package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

/** Connects [HubSearchScreen] to the view model. */
@Composable
internal fun SearchRouteHost(
    viewModel: HubViewModel,
    searchGridState: LazyGridState,
    onLaunchVoice: () -> Unit
) {
    val searchState by viewModel.searchState.collectAsState()
    val activeBrowseHeading by viewModel.activeBrowseHeading.collectAsState()
    val recentSearches by viewModel.recentSearches.collectAsState()

    HubSearchScreen(
        state = searchState,
        gridState = searchGridState,
        initialType = searchState.selectedType,
        onTypeChanged = viewModel::setSearchMediaType,
        onBack = { viewModel.navigateBack() },
        onQueryChange = viewModel::searchManual,
        onSubmitSearch = viewModel::submitSearch,
        onClearQuery = viewModel::clearSearch,
        onSelectQuickChip = viewModel::searchQuickChip,
        onOpenDetails = { meta -> viewModel.navigateTo(HubRoute.Detail(meta)) },
        onVoiceClick = onLaunchVoice,
        onBrowseByGenre = viewModel::browseByGenre,
        onBrowseByProvider = viewModel::browseByProviderInSearch,
        onBrowseByVibe = viewModel::browseByVibeInSearch,
        onLoadMore = viewModel::loadMoreSearchResults,
        activeBrowseHeading = activeBrowseHeading,
        recentSearches = recentSearches,
        onRecentClick = { query -> viewModel.searchRecent(query) }
    )
}
