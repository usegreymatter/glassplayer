package com.glassplayer.tv.hub.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.focus.SafeFocus
import kotlinx.coroutines.launch

/**
 * Calm, D-pad-first TV Search: one header row (Back, field, mic), one filter row (All / Movies / Shows + Filters,
 * led by the person on a person search), then a clipped poster grid sized by [searchGridLayout]. Works with or
 * without an OpenAI key, over a living w1280 backdrop with a movie-matched ambient glow.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun HubSearchScreen(
    state: HubSearchUiState,
    gridState: LazyGridState = rememberLazyGridState(),
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit = onQueryChange,
    onClearQuery: () -> Unit,
    onSelectQuickChip: (label: String, genreName: String?, mediaType: String) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit,
    onVoiceClick: (() -> Unit)? = null,
    onBrowseByGenre: ((mediaType: String, genreId: Int, genreLabel: String) -> Unit)? = null,
    selectedProvider: StreamingProvider? = null,
    onBrowseByProvider: ((mediaType: String, provider: StreamingProvider) -> Unit)? = null,
    onBrowseByVibe: ((mediaType: String, vibe: TmdbClient.DiscoveryVibe) -> Unit)? = null,
    onLoadMore: () -> Unit = {},
    activeBrowseHeading: String? = null,
    initialType: String = "all",
    onTypeChanged: ((String) -> Unit)? = null,
    recentSearches: List<String> = emptyList(),
    onRecentClick: (String) -> Unit = onSubmitSearch,
    voiceOverlayVisible: Boolean = false
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val coroutineScope = rememberCoroutineScope()
    // Vertical focus tiers: searchFieldFocus (header row), modeBarFocus (filter row), then either
    // activeChipRowFocus (recent-search chips of the empty state) or firstResultFocus (poster grid / recovery).
    val backFocus = remember { FocusRequester() }
    val searchFieldFocus = remember { FocusRequester() }
    val clearButtonFocus = remember { FocusRequester() }
    val voiceMicFocus = remember { FocusRequester() }
    val modeBarFocus = remember { FocusRequester() }
    val filtersFocus = remember { FocusRequester() }
    val activeChipRowFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    var filtersOpen by remember { mutableStateOf(false) }
    var returnToFilters by remember { mutableStateOf(false) }
    var selectedType by remember(initialType) { mutableStateOf(initialType) }
    val inferredProvider = remember(selectedProvider, state.activeChip) {
        selectedProvider?.takeIf { it != StreamingProvider.ALL }
            ?: SEARCH_SERVICE_CHIPS.firstOrNull { provider ->
                state.activeChip?.headingStartsWith(provider.displayName, ignoreCase = true) == true
            }
    }
    fun genreInHeading(): SearchGenreChip? = SEARCH_GENRE_CHIPS.firstOrNull { genre ->
        state.activeChip?.headingStartsWith(context.getString(genre.labelRes), ignoreCase = true) == true
    }
    val inferredGenre = remember(state.activeChip, inferredProvider) {
        if (inferredProvider == null) genreInHeading() else null
    }
    var selectedGenre by remember { mutableStateOf(inferredGenre) }
    var activeProvider by remember(selectedProvider) { mutableStateOf(inferredProvider) }
    val inferredVibe = remember(state.activeChip, inferredProvider, inferredGenre) {
        if (inferredProvider == null && inferredGenre == null) {
            TmdbClient.DiscoveryVibe.entries.firstOrNull { vibe ->
                state.activeChip?.headingStartsWith(context.getString(vibe.labelRes), ignoreCase = true) == true
            }
        } else {
            null
        }
    }
    var activeVibe by remember { mutableStateOf(inferredVibe) }

    fun updateSelectedType(next: String) {
        selectedType = next
        onTypeChanged?.invoke(next)
    }

    fun forgetFilters() {
        selectedGenre = null
        activeProvider = null
        activeVibe = null
    }

    fun clearAll() {
        updateSelectedType("all")
        forgetFilters()
        onClearQuery()
    }

    val displayedResults = remember(state.results, state.query, selectedType) {
        if (state.query.isNotBlank() && selectedType != "all") {
            state.results.filter { item -> if (selectedType == "tv") item.isTv else !item.isTv }
        } else {
            state.results
        }
    }
    val view = SearchEmptyState.resolve(state.query, state.isSearching, displayedResults.size, state.errorMessage)
    val hasError = view == SearchView.ERROR
    val hasFocusableResults = view == SearchView.RESULTS || view == SearchView.EMPTY || hasError
    val showRecents = view == SearchView.IDLE && recentSearches.isNotEmpty()
    val reveal = rememberSearchReveal(
        query = state.query,
        resultsQuery = state.resultsQuery,
        pending = state.isSearching,
        resultCount = if (view == SearchView.RESULTS) displayedResults.size else 0,
        blocked = filtersOpen || voiceOverlayVisible
    ) {
        keyboardController?.hide()
        if (!SafeFocus.requestWhenAttached(firstResultFocus)) SafeFocus.requestWhenAttached(modeBarFocus)
    }
    val contentFocus = when {
        hasFocusableResults -> firstResultFocus
        showRecents -> activeChipRowFocus
        else -> FocusRequester.Cancel
    }
    var focusedResultMeta by remember { mutableStateOf<MediaItemMeta?>(null) }
    val activePreviewMeta = remember(focusedResultMeta, displayedResults) {
        val current = focusedResultMeta
        if (current != null && displayedResults.any { it.tmdbId == current.tmdbId && it.mediaType == current.mediaType }) {
            current
        } else {
            displayedResults.firstOrNull()
        }
    }
    val targetGlowColor = remember(activePreviewMeta?.tmdbId, activePreviewMeta?.genres, activePreviewMeta?.title) {
        resolveMovieAmbientGlow(activePreviewMeta)
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = targetGlowColor,
        animationSpec = tween(420),
        label = "search_ambient_glow"
    )

    fun triggerGenreBrowse(mediaType: String, genre: SearchGenreChip) {
        val browseType = if (mediaType == "tv") "tv" else "movie"
        val genreId = genre.genreIdFor(browseType)
        val headingRes = if (browseType == "tv") R.string.home_search_heading_tv else R.string.home_search_heading_movies
        val label = context.getString(headingRes, context.getString(genre.labelRes))
        if (onBrowseByGenre != null) {
            onBrowseByGenre(browseType, genreId, label)
        } else {
            onSelectQuickChip(label, genre.tmdbGenreName, browseType)
        }
    }

    fun triggerProviderBrowse(mediaType: String, provider: StreamingProvider) {
        val browseType = if (mediaType == "tv") "tv" else "movie"
        if (onBrowseByProvider != null) {
            onBrowseByProvider(browseType, provider)
        } else {
            val headingRes = if (browseType == "tv") R.string.home_search_heading_tv else R.string.home_search_heading_movies
            onSelectQuickChip(context.getString(headingRes, provider.displayName), null, browseType)
        }
    }

    /** A sheet pick browses movies or shows, never "all". */
    fun pickFilterType(): String {
        if (selectedType == "all") updateSelectedType("movie")
        return if (selectedType == "tv") "tv" else "movie"
    }

    fun closeFilters() {
        returnToFilters = true
        filtersOpen = false
    }

    fun applyFilter(browse: (String) -> Unit) {
        val type = pickFilterType()
        forgetFilters()
        coroutineScope.launch { gridState.scrollToItem(0) }
        browse(type)
        closeFilters()
    }

    fun onSegmentSelect(nextType: String) {
        updateSelectedType(nextType)
        coroutineScope.launch { gridState.scrollToItem(0) }
        val currentProvider = activeProvider
        val currentVibe = activeVibe
        val activeGenre = selectedGenre ?: if (currentProvider == null && currentVibe == null) genreInHeading() else null
        if (state.query.isNotBlank()) {
            // Existing search results are filtered by selectedType.
        } else if (nextType == "all") {
            forgetFilters()
            if (onBrowseByGenre != null) {
                onBrowseByGenre("all", 0, context.getString(R.string.home_search_trending))
            } else {
                onSelectQuickChip(context.getString(R.string.home_search_trending), null, "all")
            }
        } else if (currentVibe != null && onBrowseByVibe != null) {
            onBrowseByVibe(nextType, currentVibe)
        } else if (currentProvider != null) {
            triggerProviderBrowse(nextType, currentProvider)
        } else if (activeGenre != null) {
            selectedGenre = activeGenre
            triggerGenreBrowse(nextType, activeGenre)
        } else {
            val trendingLabel = context.getString(if (nextType == "tv") R.string.home_search_trending_tv else R.string.home_search_trending_movies)
            if (onBrowseByGenre != null) {
                onBrowseByGenre(nextType, 0, trendingLabel)
            } else {
                onSelectQuickChip(trendingLabel, null, nextType)
            }
        }
    }

    fun retry() {
        val currentVibe = activeVibe
        val currentProvider = activeProvider
        val currentGenre = selectedGenre
        val browseType = if (selectedType == "tv") "tv" else "movie"
        SafeFocus.requestNow(modeBarFocus) // the retry button goes away while loading
        reveal.expect(state.query)
        when {
            state.query.isNotBlank() -> onSubmitSearch(state.query)
            currentVibe != null && onBrowseByVibe != null -> onBrowseByVibe(browseType, currentVibe)
            currentProvider != null -> triggerProviderBrowse(browseType, currentProvider)
            currentGenre != null -> triggerGenreBrowse(browseType, currentGenre)
            else -> {
                val fallbackLabel = context.getString(
                    when (selectedType) {
                        "movie" -> R.string.home_search_trending_movies
                        "tv" -> R.string.home_search_trending_tv
                        else -> R.string.home_search_trending
                    }
                )
                if (onBrowseByGenre != null) {
                    onBrowseByGenre(selectedType, 0, fallbackLabel)
                } else {
                    onSelectQuickChip(fallbackLabel, null, selectedType)
                }
            }
        }
    }

    fun submitAndFocusResults() {
        keyboardController?.hide()
        reveal.expect(state.query)
        onSubmitSearch(state.query)
    }

    // Only auto-focus text input when fresh & empty — returning from Detail preserves grid scroll & avoids reopening TV IME
    val returnIdx = rememberReturnIndex("search", displayedResults, displayedResults)
    LaunchedEffect(Unit) {
        if (returnIdx.intValue >= 0) {
            SafeFocus.requestWhenAttached(firstResultFocus)
            returnIdx.intValue = -1
        } else if (state.results.isEmpty() && state.query.isEmpty()) {
            SafeFocus.requestWhenAttached(searchFieldFocus)
        } else {
            SafeFocus.requestWhenAttached(modeBarFocus) // arriving mid-search must not leave focus nowhere
        }
    }

    LaunchedEffect(filtersOpen) {
        if (!filtersOpen && returnToFilters) {
            returnToFilters = false
            SafeFocus.requestWhenAttached(filtersFocus)
        }
    }

    LaunchedEffect(state.query) {
        if (state.query.isNotBlank()) {
            forgetFilters()
            val parsedPerson = TmdbClient.parsePersonQuery(state.query)
            if (parsedPerson.isExplicitPersonIntent) {
                val targetType = parsedPerson.mediaTypeFilter ?: "all"
                if (selectedType != targetType) {
                    updateSelectedType(targetType)
                }
            }
        }
    }

    val shownGenre = selectedGenre ?: if (activeProvider == null && activeVibe == null) genreInHeading() else null
    val activeFilter = shownGenre?.let { stringResource(it.labelRes) }
        ?: activeProvider?.displayName
        ?: activeVibe?.let { stringResource(it.labelRes) }

    // The count line that used to be its own strip; it now ends the filter row. A person has counts of their own.
    val heading = if (state.personSummary != null || hasError || displayedResults.isEmpty()) {
        null
    } else {
        searchHeading(state, activeBrowseHeading, selectedType, displayedResults.size)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .cancelRevealOnNavigation(reveal)
    ) {
        val layout = searchGridLayout(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
        val isCompact = maxWidth < 600.dp

        SearchCinemaBackdropLayer(
            meta = activePreviewMeta,
            ambientGlowColor = ambientGlowColor,
            canvasColor = palette.canvas,
            isLight = palette.isLight
        )

        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(layout.headerHeight.dp)
                    .reach("header")
                    .padding(
                        start = layout.sidePad.dp,
                        end = layout.sidePad.dp,
                        top = SearchDimens.HEADER_TOP.dp
                    )
            ) {
                SearchTopRow(
                    query = state.query,
                    isSearching = state.isSearching,
                    showClear = state.query.isNotEmpty() ||
                        state.activeChip != null ||
                        !activeBrowseHeading.isNullOrBlank() ||
                        activeFilter != null,
                    isCompact = isCompact,
                    focus = remember { SearchHeaderFocus(backFocus, searchFieldFocus, clearButtonFocus, voiceMicFocus) },
                    below = modeBarFocus,
                    onBack = onBack,
                    onQueryChange = { updated ->
                        if (updated.isNotBlank()) forgetFilters()
                        onQueryChange(updated)
                    },
                    onSubmit = { submitAndFocusResults() },
                    onClear = { clearAll() },
                    onVoiceClick = onVoiceClick?.let { launchVoice ->
                        {
                            keyboardController?.hide()
                            forgetFilters()
                            if (state.query.isBlank() && selectedType != "all") updateSelectedType("all")
                            launchVoice()
                        }
                    }
                )
                Spacer(modifier = Modifier.height(SearchDimens.HEADER_GAP.dp))
                SearchFilterRow(
                    selectedType = selectedType,
                    onSelectType = { onSegmentSelect(it) },
                    person = state.personSummary,
                    isCompact = isCompact,
                    activeFilter = activeFilter,
                    heading = heading,
                    tabFocus = modeBarFocus,
                    filtersFocus = filtersFocus,
                    above = searchFieldFocus,
                    below = contentFocus,
                    onOpenFilters = {
                        keyboardController?.hide()
                        filtersOpen = true
                    }
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when (view) {
                    SearchView.ERROR -> Box(modifier = Modifier.padding(horizontal = layout.sidePad.dp, vertical = 12.dp)) {
                        SearchErrorPane(
                            message = state.errorMessage.orEmpty(),
                            retryFocus = firstResultFocus,
                            upTarget = modeBarFocus,
                            onRetry = { retry() }
                        )
                    }

                    SearchView.RESULTS -> {
                        val anchorIndex by remember(displayedResults.size, gridState, returnIdx) {
                            derivedStateOf {
                                returnIdx.intValue.takeIf { it >= 0 }
                                    ?: gridState.firstVisibleItemIndex.coerceIn(0, (displayedResults.size - 1).coerceAtLeast(0))
                            }
                        }
                        SearchResultsGrid(
                            results = displayedResults,
                            layout = layout,
                            gridState = gridState,
                            showTypeBadge = selectedType == "all",
                            isLoadingMore = state.isLoadingMore,
                            anchorIndex = anchorIndex,
                            anchorFocus = firstResultFocus,
                            upTarget = modeBarFocus,
                            onItemFocused = { index, item ->
                                focusedResultMeta = item
                                prefetchBackdrop(context, displayedResults.getOrNull(index + 1)?.backdropUrl("w1280"))
                                prefetchBackdrop(context, displayedResults.getOrNull(index - 1)?.backdropUrl("w1280"))
                                if (state.hasMore && !state.isLoadingMore && index >= (displayedResults.size - 2 * layout.columns).coerceAtLeast(0)) {
                                    onLoadMore()
                                }
                            },
                            onOpen = { item ->
                                returnFocus.save("search", item.returnKey)
                                onOpenDetails(item)
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    SearchView.LOADING -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.5.dp)
                    }

                    SearchView.EMPTY -> SearchNoResultsPane(
                        query = state.query,
                        selectedType = selectedType,
                        sidePad = layout.sidePad,
                        firstFocus = firstResultFocus,
                        upTarget = modeBarFocus,
                        onShowAll = { updateSelectedType("all") },
                        onClear = {
                            clearAll()
                            SafeFocus.requestNow(searchFieldFocus)
                        }
                    )

                    SearchView.IDLE -> SearchEmptyPane(
                        recentSearches = recentSearches,
                        sidePad = layout.sidePad,
                        firstChipFocus = activeChipRowFocus,
                        upTarget = modeBarFocus,
                        onRecent = { query ->
                            SafeFocus.requestNow(modeBarFocus) // the chip goes away with the empty state
                            reveal.expect(query)
                            onRecentClick(query)
                        }
                    )
                }
            }
        }

        if (filtersOpen) {
            SearchFiltersSheet(
                selectedGenre = shownGenre,
                selectedProvider = activeProvider,
                selectedVibe = activeVibe,
                onGenre = { genre ->
                    applyFilter { type ->
                        selectedGenre = genre
                        triggerGenreBrowse(type, genre)
                    }
                },
                onProvider = { provider ->
                    applyFilter { type ->
                        activeProvider = provider
                        triggerProviderBrowse(type, provider)
                    }
                },
                onVibe = { vibe ->
                    applyFilter { type ->
                        activeVibe = vibe
                        onBrowseByVibe?.invoke(type, vibe)
                    }
                },
                onDismiss = { closeFilters() }
            )
        }
    }
}
