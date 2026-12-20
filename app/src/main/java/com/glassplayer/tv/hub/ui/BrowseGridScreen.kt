package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.browse.BrowseCatalog
import com.glassplayer.tv.hub.browse.BrowseSort
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.focus.SafeFocus

/** The card focus returns to: the one left from, or the first. */
internal fun gridRestoreIndex(items: List<MediaItemMeta>, saved: String?): Int =
    returnIndex(items, saved).coerceAtLeast(0)

/** Retry / Load more pill: after an error, or when every page so far was filtered away but more exist. */
internal fun showBrowseRetry(
    failed: Boolean,
    itemsEmpty: Boolean,
    hasMore: Boolean,
    loading: Boolean,
    stalled: Boolean = false
): Boolean = !loading && (failed || (stalled && hasMore) || (itemsEmpty && hasMore))

/**
 * Near the end of the loaded cards, and not already auto-loaded at this item count. [rearm] (failed or stalled load)
 * lifts that guard so the next focus move in the last rows tries again. It is user-driven, so never an automatic loop.
 */
internal fun shouldAutoLoadMore(
    index: Int,
    itemCount: Int,
    columns: Int,
    lastAutoLoadedAtCount: Int,
    rearm: Boolean = false
): Boolean = index >= itemCount - 2 * columns && (rearm || itemCount != lastAutoLoadedAtCount)

private val BrowseSort.labelRes: Int
    get() = when (this) {
        BrowseSort.POPULAR -> R.string.browse_sort_popular
        BrowseSort.TOP_RATED -> R.string.browse_sort_top
        BrowseSort.NEWEST -> R.string.browse_sort_newest
    }

/** One tile's titles, on the Search results grid under a slim header. */
@Composable
internal fun BrowseGridScreen(
    title: String,
    grid: BrowseGridState,
    hasTmdbKey: Boolean,
    savedFocus: String?,
    onFocused: (String) -> Unit,
    onShow: (mediaType: String, sort: BrowseSort) -> Unit,
    onLoadMore: () -> Unit,
    onOpen: (MediaItemMeta) -> Unit,
    onBack: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val types = BrowseCatalog.mediaTypes(grid.tile)
    val backFocus = remember { FocusRequester() }
    val sortFocus = remember { FocusRequester() }
    val cardFocus = remember(grid.mediaType, grid.sort) { FocusRequester() }
    var entered by remember { mutableStateOf(false) }
    val hasItems = grid.items.isNotEmpty()
    // Focus moves to the titles once, when they first arrive; later sort changes leave it on the header.
    LaunchedEffect(hasItems) {
        if (entered) return@LaunchedEffect
        if (hasItems) {
            entered = true
            SafeFocus.requestWhenAttached(cardFocus)
        } else {
            SafeFocus.requestWhenAttached(backFocus)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val layout = searchGridLayout(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = layout.sidePad.dp, end = layout.sidePad.dp, top = HubSafeArea.Vertical, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HubGlassPill(
                    label = stringResource(R.string.browse_back),
                    horizontalPadding = 14.dp,
                    verticalPadding = 7.dp,
                    onClick = onBack,
                    modifier = Modifier.focusRequester(backFocus).reach("back")
                )
                Text(
                    text = title,
                    color = palette.textPrimary,
                    fontSize = HubType.SheetTitle,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp).widthIn(max = 260.dp)
                )
                if (types.size > 1) {
                    types.forEach { type ->
                        HubGlassPill(
                            label = stringResource(if (type == "tv") R.string.home_nav_tv_shows else R.string.home_nav_movies),
                            selected = type == grid.mediaType,
                            horizontalPadding = 14.dp,
                            verticalPadding = 7.dp,
                            onClick = { if (type != grid.mediaType) onShow(type, grid.sort) }
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                }
                BrowseSort.entries.forEach { sort ->
                    HubGlassPill(
                        label = stringResource(sort.labelRes),
                        selected = sort == grid.sort,
                        horizontalPadding = 14.dp,
                        verticalPadding = 7.dp,
                        onClick = { if (sort != grid.sort) onShow(grid.mediaType, sort) },
                        modifier = if (sort == grid.sort) Modifier.focusRequester(sortFocus) else Modifier
                    )
                }
            }

            when {
                hasItems -> key(grid.mediaType, grid.sort) {
                    val anchor = remember { gridRestoreIndex(grid.items, savedFocus) }
                    val gridState = rememberLazyGridState(
                        initialFirstVisibleItemIndex = anchor - anchor % layout.columns
                    )
                    // The item count an auto-load already ran at: focus moves must not re-fire it for the same count.
                    var lastAutoLoadedAt by remember { mutableStateOf(-1) }
                    SearchResultsGrid(
                        results = grid.items,
                        layout = layout,
                        gridState = gridState,
                        showTypeBadge = false,
                        isLoadingMore = grid.loading,
                        anchorIndex = anchor,
                        anchorFocus = cardFocus,
                        upTarget = sortFocus,
                        onItemFocused = { index, item ->
                            onFocused(item.returnKey)
                            // After a failed or stalled load (3 filtered-away pages, more exist) the guard is lifted so the
                            // next focus move in the last rows retries; a retry clears the stall, so each try is user-driven.
                            val rearm = grid.failed || (grid.stalled && grid.hasMore)
                            if (shouldAutoLoadMore(index, grid.items.size, layout.columns, lastAutoLoadedAt, rearm)) {
                                lastAutoLoadedAt = grid.items.size
                                onLoadMore()
                            }
                        },
                        onOpen = onOpen,
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                }

                else -> Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    if (grid.loading) {
                        CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.dp)
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    when {
                                        !hasTmdbKey -> R.string.browse_need_key
                                        grid.failed -> R.string.browse_load_failed
                                        else -> R.string.browse_empty
                                    }
                                ),
                                color = palette.textSecondary,
                                fontSize = 15.sp,
                                letterSpacing = 0.sp
                            )
                            if (showBrowseRetry(grid.failed, !hasItems, grid.hasMore, grid.loading, grid.stalled)) {
                                HubGlassPill(label = stringResource(R.string.home_row_retry), onClick = onLoadMore)
                            }
                        }
                    }
                }
            }
        }
    }
}
