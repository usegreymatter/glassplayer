package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.glassplayer.tv.hub.voice.VoiceSessionState

/** What the Search grid shows for a text search; empty otherwise. Paging appends, so it does not change this. */
internal fun searchScrollKey(state: HubSearchUiState): String =
    if (state.query.isBlank()) "" else "${state.query.trim()}\n${state.results.firstOrNull()?.returnKey.orEmpty()}"

/**
 * Sends the Search grid back to the top for a new text search (typed, voice or recent chip). Lives in the nav
 * host, which stays composed behind Detail, so coming Back keeps the scroll position.
 */
@Composable
internal fun ResetSearchScrollOnNewQuery(viewModel: HubViewModel, searchGridState: LazyGridState) {
    val searchState by viewModel.searchState.collectAsState()
    val key = searchScrollKey(searchState)
    var shownKey by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(key) {
        if (key == shownKey) return@LaunchedEffect
        shownKey = key
        if (key.isNotEmpty()) searchGridState.scrollToItem(0)
    }
}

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
    val voiceState by viewModel.voiceState.collectAsState()

    HubSearchScreen(
        voiceOverlayVisible = voiceState != VoiceSessionState.Idle,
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
