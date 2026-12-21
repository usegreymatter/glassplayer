package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.joinMeta

/** What the area under the Search header shows. */
internal enum class SearchView { IDLE, LOADING, RESULTS, EMPTY, ERROR }

internal object SearchEmptyState {
    /**
     * [pending] covers both the typing debounce and the request in flight. Invariant: [SearchView.EMPTY] ("No
     * results") only describes a finished answer, never a pending query.
     */
    fun resolve(query: String, pending: Boolean, resultCount: Int, error: String?): SearchView = when {
        !error.isNullOrBlank() -> SearchView.ERROR
        resultCount > 0 -> SearchView.RESULTS
        pending -> SearchView.LOADING
        query.isBlank() -> SearchView.IDLE
        else -> SearchView.EMPTY
    }
}

/**
 * The clipped poster grid under the header. Focus scrolling rests the focused row on a row boundary, so a row is
 * never cut by the top edge. [upTarget] is where Up leaves the first row; [anchorIndex] holds [anchorFocus].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SearchResultsGrid(
    results: List<MediaItemMeta>,
    layout: SearchGridLayout,
    gridState: LazyGridState,
    showTypeBadge: Boolean,
    isLoadingMore: Boolean,
    anchorIndex: Int,
    anchorFocus: FocusRequester,
    upTarget: FocusRequester,
    onItemFocused: (Int, MediaItemMeta) -> Unit,
    onOpen: (MediaItemMeta) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val density = LocalDensity.current
    val topPx = with(density) { SearchDimens.GRID_TOP.dp.toPx() }
    val pitchPx = with(density) { layout.rowPitch.dp.toPx() }
    val rowSnap = remember(topPx, pitchPx) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                searchRowScrollDistance(offset, size, containerSize, topPx, pitchPx)
        }
    }

    BoxWithConstraints(modifier = modifier.clipToBounds().reach("grid")) {
        val bottomPad = layout.bottomPad(maxHeight.value)
        CompositionLocalProvider(LocalBringIntoViewSpec provides rowSnap) {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(layout.columns),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(SearchDimens.COLUMN_GAP.dp),
                verticalArrangement = Arrangement.spacedBy(SearchDimens.ROW_GAP.dp),
                contentPadding = PaddingValues(
                    start = layout.sidePad.dp,
                    end = layout.sidePad.dp,
                    top = SearchDimens.GRID_TOP.dp,
                    bottom = bottomPad.dp
                )
            ) {
                itemsIndexed(
                    results,
                    key = { _, it -> "${it.mediaType}_${it.tmdbId}" },
                    contentType = { _, _ -> "search_poster" }
                ) { index, item ->
                    HubPosterCard(
                        title = item.title,
                        subtitle = item.year?.toString().orEmpty(),
                        posterUrl = item.posterUrl("w500"),
                        badge = if (showTypeBadge) {
                            stringResource(if (item.isTv) R.string.home_badge_tv else R.string.home_badge_movie)
                        } else {
                            null
                        },
                        width = layout.cellWidth.dp,
                        posterWidth = layout.posterWidth.dp,
                        height = layout.posterHeight.dp,
                        modifier = Modifier
                            .then(if (index == anchorIndex) Modifier.focusRequester(anchorFocus) else Modifier)
                            .then(if (index < layout.columns) Modifier.focusProperties { up = upTarget } else Modifier)
                            .reach("result_$index"),
                        onFocused = { onItemFocused(index, item) },
                        onClick = { onOpen(item) }
                    )
                }
                if (isLoadingMore) {
                    item(key = "search_loading_more", span = { GridItemSpan(maxLineSpan) }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.home_search_loading_more),
                                color = palette.textSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Search failed: the message and a retry button, which takes [retryFocus]. */
@Composable
internal fun SearchErrorPane(message: String, retryFocus: FocusRequester, upTarget: FocusRequester, onRetry: () -> Unit) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(HubShape.Card)
            .background(if (palette.isLight) Color(0x1FB91C1C) else Color(0xCC241216))
            .border(HubStroke.Hairline, HubTokens.AccentDanger.copy(alpha = 0.6f), HubShape.Card)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = message, color = palette.textPrimary, fontSize = 14.sp)
        HubGlassPill(
            label = stringResource(R.string.home_row_retry),
            icon = Icons.Rounded.Refresh,
            horizontalPadding = 14.dp,
            verticalPadding = 8.dp,
            modifier = Modifier
                .focusRequester(retryFocus)
                .focusProperties { up = upTarget },
            onClick = onRetry
        )
    }
}

/** The count line at the end of the filter row. */
@Composable
internal fun searchHeading(state: HubSearchUiState, browseHeading: String?, selectedType: String, count: Int): String {
    val titleCount = pluralStringResource(R.plurals.home_title_count, count, count)
    val lang = LabelLang.of(LocalConfiguration.current.locales.get(0)?.toLanguageTag())
    return when {
        !browseHeading.isNullOrBlank() -> joinMeta(listOf(browseHeading, titleCount), lang)
        state.query.isNotBlank() -> {
            val resultsRes = when (selectedType) {
                "movie" -> R.string.home_search_results_movies
                "tv" -> R.string.home_search_results_tv
                else -> R.string.home_search_results
            }
            stringResource(resultsRes, count, state.query)
        }
        !state.activeChip.isNullOrBlank() -> joinMeta(listOf(state.activeChip.orEmpty(), titleCount), lang)
        else -> titleCount
    }
}

/**
 * A typed search matched nothing. Top-anchored (not centred): the on-screen keyboard covers the lower half of the
 * window on TV, which hid this message when it was vertically centred. [firstFocus] sits on the first button.
 */
@Composable
internal fun SearchNoResultsPane(
    query: String,
    selectedType: String,
    sidePad: Float,
    firstFocus: FocusRequester,
    upTarget: FocusRequester,
    onShowAll: () -> Unit,
    onClear: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val emptyRes = when (selectedType) {
        "movie" -> R.string.home_search_no_results_movies
        "tv" -> R.string.home_search_no_results_tv
        else -> R.string.home_search_no_results_all
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 28.dp, start = sidePad.dp, end = sidePad.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(text = stringResource(emptyRes, query), color = palette.textSecondary, fontSize = 18.sp)
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectedType != "all") {
                HubGlassPill(
                    label = stringResource(R.string.home_search_show_all_types),
                    icon = Icons.Rounded.Apps,
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    modifier = Modifier
                        .focusRequester(firstFocus)
                        .focusProperties { up = upTarget },
                    onClick = onShowAll
                )
            }
            HubGlassPill(
                label = stringResource(R.string.settings_clear),
                icon = Icons.Rounded.Close,
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp,
                modifier = Modifier
                    .then(if (selectedType == "all") Modifier.focusRequester(firstFocus) else Modifier)
                    .focusProperties { up = upTarget },
                onClick = onClear
            )
        }
    }
}

/** Nothing searched yet: the profile's recent searches as chips, or the how-to line when there are none. */
@Composable
internal fun SearchEmptyPane(
    recentSearches: List<String>,
    sidePad: Float,
    firstChipFocus: FocusRequester,
    upTarget: FocusRequester,
    onRecent: (String) -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    if (recentSearches.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = sidePad.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(Icons.Rounded.Search, contentDescription = null, tint = palette.textMuted, modifier = Modifier.size(34.dp))
            Text(text = stringResource(R.string.home_search_prompt), color = palette.textSecondary, fontSize = 15.sp)
        }
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HubSectionHeader(
            title = stringResource(R.string.home_search_recent),
            sidePadding = sidePad.dp,
            bottomPadding = 0.dp
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = sidePad.dp, vertical = 4.dp)
        ) {
            itemsIndexed(recentSearches, key = { _, it -> it }) { index, query ->
                HubGlassPill(
                    label = query,
                    icon = Icons.Rounded.History,
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    modifier = Modifier
                        .then(if (index == 0) Modifier.focusRequester(firstChipFocus) else Modifier)
                        .focusProperties { up = upTarget }
                        .reach("recent_$index"),
                    onClick = { onRecent(query) }
                )
            }
        }
    }
}
