package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.Locale

private enum class LibrarySort(val label: String) {
    RECENT("Recent"),
    RATING("Rating"),
    YEAR("Year"),
    TITLE("A–Z");

    fun next(): LibrarySort = entries[(ordinal + 1) % entries.size]
}

private fun MediaItemMeta.libraryKey(): String = "${mediaType.lowercase()}:$tmdbId"

/**
 * Dedicated ultra-minimalist Apple TV+ / Infuse style Library screen.
 * Displays saved Watchlist and Continue Watching titles with unified media type switcher,
 * independent Continue Watching toggle, adaptive poster grid, In-Cloud badges, and long-press quick actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HubLibraryScreen(
    watchlist: List<MediaItemMeta>,
    continueWatching: List<MediaItemMeta>,
    inCloudKeys: Set<String> = emptySet(),
    watchedKeys: Set<String> = emptySet(),
    onOpenItem: (MediaItemMeta) -> Unit,
    onPlayItem: (MediaItemMeta) -> Unit,
    onToggleWatchlist: (MediaItemMeta) -> Unit,
    onRemoveContinueWatching: (MediaItemMeta) -> Unit,
    onMarkWatched: (MediaItemMeta) -> Unit,
    onBack: () -> Unit
) {
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val canvasColor = palette.canvas
    val isCompact = LocalConfiguration.current.screenWidthDp < 600

    var selectedMediaType by remember { mutableStateOf("all") }
    var continueOnly by remember { mutableStateOf(false) }
    var selectedSort by remember { mutableStateOf(LibrarySort.RECENT) }
    var hideWatched by remember { mutableStateOf(false) }
    var quickMenuItem by remember { mutableStateOf<MediaItemMeta?>(null) }
    var hadQuickMenu by remember { mutableStateOf(false) }

    val gridState = rememberLazyGridState()
    val firstPosterFocus = remember { FocusRequester() }
    val firstFilterFocus = remember { FocusRequester() }

    val watchlistKeys = remember(watchlist) {
        watchlist.map { it.libraryKey() }.toSet()
    }
    val continueWatchingKeys = remember(continueWatching) {
        continueWatching.map { it.libraryKey() }.toSet()
    }
    val allItems = remember(watchlist, continueWatching) {
        val merged = LinkedHashMap<String, MediaItemMeta>()
        watchlist.forEach { merged.putIfAbsent(it.libraryKey(), it) }
        continueWatching.forEach { merged.putIfAbsent(it.libraryKey(), it) }
        merged.values.toList()
    }
    val categoryFilteredItems = remember(selectedMediaType, continueOnly, allItems, continueWatching) {
        val base = if (continueOnly) continueWatching else allItems
        when (selectedMediaType) {
            "movie" -> base.filter { it.isMovie }
            "tv" -> base.filter { it.isTv }
            else -> base
        }
    }
    val displayedItems = remember(categoryFilteredItems, selectedSort, hideWatched, watchedKeys) {
        val filtered = if (hideWatched && watchedKeys.isNotEmpty()) {
            categoryFilteredItems.filterNot { it.libraryKey() in watchedKeys }
        } else {
            categoryFilteredItems
        }
        when (selectedSort) {
            LibrarySort.RECENT -> filtered
            LibrarySort.RATING -> filtered.sortedByDescending { it.rating }
            LibrarySort.YEAR -> filtered.sortedByDescending { it.year ?: 0 }
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase(Locale.US) }
        }
    }

    LaunchedEffect(Unit) {
        if (displayedItems.isNotEmpty()) {
            runCatching { firstPosterFocus.requestFocus() }
        } else {
            runCatching { firstFilterFocus.requestFocus() }
        }
    }

    LaunchedEffect(selectedMediaType, continueOnly, selectedSort, hideWatched) {
        gridState.scrollToItem(0)
    }

    LaunchedEffect(quickMenuItem) {
        if (quickMenuItem != null) {
            hadQuickMenu = true
        } else if (hadQuickMenu) {
            hadQuickMenu = false
            if (displayedItems.isNotEmpty()) {
                runCatching { firstPosterFocus.requestFocus() }
            } else {
                runCatching { firstFilterFocus.requestFocus() }
            }
        }
    }

    BackHandler(enabled = quickMenuItem == null, onBack = onBack)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (isCompact) 16.dp else 44.dp,
                    vertical = if (isCompact) 16.dp else 26.dp
                )
        ) {
            // Row 1: Library title + count on left | Sort + Hide Watched on right
            if (isCompact) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Library",
                            color = palette.textPrimary,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text(
                            text = "${displayedItems.size}",
                            color = palette.textMuted,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HubGlassPill(
                            label = "Sort: ${selectedSort.label}",
                            borderless = true,
                            onClick = { selectedSort = selectedSort.next() },
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp
                        )
                        HubGlassPill(
                            label = "Hide Watched",
                            selected = hideWatched,
                            borderless = true,
                            onClick = { hideWatched = !hideWatched },
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Library",
                            color = palette.textPrimary,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text(
                            text = "${displayedItems.size} · Hold OK for options",
                            color = palette.textMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HubGlassPill(
                            label = "Sort: ${selectedSort.label}",
                            borderless = true,
                            onClick = { selectedSort = selectedSort.next() },
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp
                        )
                        HubGlassPill(
                            label = "Hide Watched",
                            selected = hideWatched,
                            borderless = true,
                            onClick = { hideWatched = !hideWatched },
                            horizontalPadding = 14.dp,
                            verticalPadding = 8.dp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Row 2: Unified Media Type Segment Control on left + independent Continue Watching toggle on right
            if (isCompact) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubMediaSegmentControl(
                        selectedType = selectedMediaType,
                        onSelectType = { selectedMediaType = it },
                        modifier = Modifier.focusRequester(firstFilterFocus)
                    )
                    HubGlassPill(
                        label = "Continue Watching",
                        icon = Icons.Rounded.PlayArrow,
                        selected = continueOnly,
                        onClick = { continueOnly = !continueOnly },
                        horizontalPadding = 12.dp,
                        verticalPadding = 7.dp
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    HubMediaSegmentControl(
                        selectedType = selectedMediaType,
                        onSelectType = { selectedMediaType = it },
                        modifier = Modifier.focusRequester(firstFilterFocus)
                    )
                    HubGlassPill(
                        label = "Continue Watching",
                        icon = Icons.Rounded.PlayArrow,
                        selected = continueOnly,
                        onClick = { continueOnly = !continueOnly },
                        horizontalPadding = 14.dp,
                        verticalPadding = 8.dp
                    )
                }
            }

            Spacer(modifier = Modifier.height(if (isCompact) 14.dp else 18.dp))

            if (displayedItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.widthIn(max = 520.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideoLibrary,
                            contentDescription = null,
                            tint = palette.textMuted,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = when {
                                hideWatched && categoryFilteredItems.isNotEmpty() ->
                                    "All items in this view are marked watched. Toggle Hide Watched to show them."
                                continueOnly && selectedMediaType == "movie" ->
                                    "No movies in Continue Watching right now."
                                continueOnly && selectedMediaType == "tv" ->
                                    "No TV shows in Continue Watching right now."
                                continueOnly ->
                                    "Nothing in Continue Watching right now."
                                allItems.isEmpty() || selectedMediaType == "all" ->
                                    "Your Library is empty. Press + Library on any movie or hold OK on a poster to save it here."
                                selectedMediaType == "movie" ->
                                    "No movies in your Library yet."
                                else ->
                                    "No TV shows in your Library yet."
                            },
                            color = palette.textSecondary,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val columns = adaptiveGridColumns(maxWidth.value.toInt())
                    val spacing = if (isCompact) 10.dp else 18.dp
                    val sidePad = if (isCompact) 4.dp else 8.dp
                    val cardWidth = adaptiveGridCardWidth(
                        availableWidthDp = maxWidth,
                        columns = columns,
                        gapDp = spacing,
                        horizontalContentPadDp = sidePad * 2
                    )
                    val cardHeight = cardWidth * 1.45f

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 22.dp),
                        contentPadding = PaddingValues(start = sidePad, end = sidePad, top = 10.dp, bottom = 32.dp)
                    ) {
                        itemsIndexed(
                            items = displayedItems,
                            key = { _, item -> item.libraryKey() }
                        ) { index, item ->
                            val key = item.libraryKey()
                            val isInCloud = key in inCloudKeys || "${item.mediaType}:${item.tmdbId}" in inCloudKeys
                            val subtitle = listOfNotNull(
                                item.year?.toString(),
                                if (item.rating > 0.1) String.format(Locale.US, "★ %.1f", item.rating) else null
                            ).joinToString(" · ")

                            HubPosterCard(
                                title = item.title,
                                subtitle = subtitle,
                                posterUrl = item.posterUrl("w500"),
                                badge = when {
                                    isInCloud -> "✓ In Cloud"
                                    item.isTv -> "TV"
                                    else -> null
                                },
                                badgeTint = if (isInCloud) Color(0xE00E2418) else Color(0xCC0D1017),
                                badgeBorderTint = if (isInCloud) {
                                    HubTokens.AccentSuccess.copy(alpha = 0.85f)
                                } else {
                                    Color(0x66FFFFFF)
                                },
                                badgeTextColor = if (isInCloud) HubTokens.AccentSuccess else Color.White,
                                width = cardWidth,
                                height = cardHeight,
                                onClick = { onOpenItem(item) },
                                onLongClick = { quickMenuItem = item },
                                modifier = if (index == 0) Modifier.focusRequester(firstPosterFocus) else Modifier
                            )
                        }
                    }
                }
            }
        }

        quickMenuItem?.let { activeMeta ->
            val key = activeMeta.libraryKey()
            val isInWl = key in watchlistKeys
            val isInCw = key in continueWatchingKeys
            PosterQuickMenuModal(
                meta = activeMeta,
                isInWatchlist = isInWl,
                isInContinueWatching = isInCw,
                onPlay = { onPlayItem(activeMeta) },
                onOpenDetails = {
                    onOpenItem(activeMeta)
                    quickMenuItem = null
                },
                onToggleWatchlist = { onToggleWatchlist(activeMeta) },
                onRemoveContinueWatching = if (isInCw) {
                    { onRemoveContinueWatching(activeMeta) }
                } else {
                    null
                },
                onMarkWatched = { onMarkWatched(activeMeta) },
                onDismiss = { quickMenuItem = null }
            )
        }
    }
}

/**
 * Compact focus-trapped quick-action modal opened via long-press (hold OK) on any poster card.
 * Shared across Library and Home screens.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PosterQuickMenuModal(
    meta: MediaItemMeta,
    isInWatchlist: Boolean,
    isInContinueWatching: Boolean,
    onPlay: () -> Unit,
    onToggleWatchlist: () -> Unit,
    onRemoveContinueWatching: (() -> Unit)? = null,
    onMarkWatched: () -> Unit,
    onDismiss: () -> Unit,
    onOpenDetails: (() -> Unit)? = null,
    onMoreLikeThis: (() -> Unit)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val playFocus = remember { FocusRequester() }
    // Guard against the long-press OK KeyUp from the poster that opened this modal
    // accidentally activating the newly-focused "Play" button when the user lifts their finger.
    var sawFreshOkDown by remember(meta.tmdbId, meta.mediaType) { mutableStateOf(false) }

    LaunchedEffect(meta.tmdbId, meta.mediaType) {
        runCatching { playFocus.requestFocus() }
    }
    BackHandler(onBack = onDismiss)

    val subtitle = listOfNotNull(
        meta.year?.toString(),
        if (meta.isTv) "TV Series" else "Movie"
    ).joinToString(" · ")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .onPreviewKeyEvent { keyEvent ->
                val isOk = keyEvent.key == Key.DirectionCenter ||
                    keyEvent.key == Key.Enter ||
                    keyEvent.key == Key.NumPadEnter
                if (!isOk) return@onPreviewKeyEvent false
                when (keyEvent.type) {
                    KeyEventType.KeyDown -> {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0) {
                            sawFreshOkDown = true
                            false
                        } else {
                            !sawFreshOkDown
                        }
                    }
                    KeyEventType.KeyUp -> {
                        if (!sawFreshOkDown) true else false
                    }
                    else -> false
                }
            }
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(if (isCompact) 16.dp else 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = if (isCompact) 280.dp else 340.dp, max = 420.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface.copy(alpha = 0.96f))
                .border(1.2.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
                .padding(horizontal = 22.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = meta.title,
                color = palette.textPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            QuickMenuActionRow(
                label = "Play",
                icon = Icons.Rounded.PlayArrow,
                accentColor = palette.textPrimary,
                onClick = {
                    onDismiss()
                    onPlay()
                },
                modifier = Modifier.focusRequester(playFocus)
            )

            if (onOpenDetails != null) {
                QuickMenuActionRow(
                    label = "Open Details",
                    icon = Icons.Rounded.Info,
                    accentColor = palette.textPrimary,
                    onClick = {
                        onDismiss()
                        onOpenDetails()
                    }
                )
            }

            if (onMoreLikeThis != null) {
                QuickMenuActionRow(
                    label = "More Like This",
                    icon = Icons.Rounded.AutoAwesome,
                    accentColor = palette.textPrimary,
                    onClick = {
                        onDismiss()
                        onMoreLikeThis()
                    }
                )
            }

            QuickMenuActionRow(
                label = if (isInWatchlist) "Remove from Library" else "Add to Library",
                icon = if (isInWatchlist) Icons.Rounded.BookmarkRemove else Icons.Rounded.Add,
                accentColor = palette.textPrimary,
                onClick = {
                    onDismiss()
                    onToggleWatchlist()
                }
            )

            if (isInContinueWatching && onRemoveContinueWatching != null) {
                QuickMenuActionRow(
                    label = "Remove from Continue Watching",
                    icon = Icons.Rounded.DeleteOutline,
                    accentColor = warnColor,
                    onClick = {
                        onDismiss()
                        onRemoveContinueWatching()
                    }
                )
            }

            QuickMenuActionRow(
                label = "Mark Watched",
                icon = Icons.Rounded.CheckCircle,
                accentColor = successColor,
                onClick = {
                    onDismiss()
                    onMarkWatched()
                }
            )

            Spacer(modifier = Modifier.height(2.dp))

            QuickMenuActionRow(
                label = "Cancel",
                icon = Icons.Rounded.Close,
                accentColor = palette.textSecondary,
                onClick = onDismiss
            )
        }
    }
}

@Composable
private fun QuickMenuActionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = Color.Unspecified
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val resolvedAccent = if (accentColor != Color.Unspecified) accentColor else palette.textPrimary
    var focused by remember { mutableStateOf(false) }
    val bg = if (focused) palette.focusFill else palette.pillFill
    val border = if (focused) palette.focusFill else palette.borderSubtle
    val contentColor = if (focused) palette.focusText else resolvedAccent

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, border, RoundedCornerShape(12.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
        Text(
            text = label,
            color = contentColor,
            fontSize = 14.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
