package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.Locale

private enum class LibrarySort(val labelRes: Int) {
    RECENT(R.string.home_sort_recent),
    RATING(R.string.home_sort_rating),
    YEAR(R.string.home_sort_year),
    TITLE(R.string.home_sort_title);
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
    val context = LocalContext.current
    val isCompact = LocalConfiguration.current.screenWidthDp < 600

    var selectedMediaType by remember { mutableStateOf("all") }
    var continueOnly by remember { mutableStateOf(false) }
    var selectedSort by remember { mutableStateOf(LibrarySort.RECENT) }
    var hideWatched by remember { mutableStateOf(false) }
    var quickMenuItem by remember { mutableStateOf<MediaItemMeta?>(null) }
    var hadQuickMenu by remember { mutableStateOf(false) }
    var focusedLibraryMeta by remember { mutableStateOf<MediaItemMeta?>(null) }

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

    val activePreviewMeta = remember(focusedLibraryMeta, displayedItems) {
        val current = focusedLibraryMeta
        if (current != null && displayedItems.any { it.libraryKey() == current.libraryKey() }) {
            current
        } else {
            displayedItems.firstOrNull()
        }
    }
    val targetGlowColor = remember(activePreviewMeta?.tmdbId, activePreviewMeta?.genres, activePreviewMeta?.title) {
        resolveMovieAmbientGlow(activePreviewMeta)
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = targetGlowColor,
        animationSpec = tween(420),
        label = "library_ambient_glow"
    )

    val glassSurfaceFill = when {
        palette.isLight -> Color(0xE8FFFFFF)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xCC0D1017)
        else -> Color(0xBD121620)
    }
    val glassSpecularBorder = remember(palette.isLight) {
        if (palette.isLight) {
            Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.05f))
            )
        } else {
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.08f))
            )
        }
    }

    val returnIdx by rememberReturnIndex("library", displayedItems, selectedMediaType, continueOnly, selectedSort, hideWatched)
    var menuIdx by remember { mutableIntStateOf(-1) } // long-pressed card: closing the quick menu returns to it
    LaunchedEffect(Unit) {
        if (returnIdx > 0) gridState.scrollToItem(returnIdx)
        com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(if (displayedItems.isNotEmpty()) firstPosterFocus else firstFilterFocus)
    }

    LaunchedEffect(selectedMediaType, continueOnly, selectedSort, hideWatched) {
        menuIdx = -1
        if (returnIdx < 0) gridState.scrollToItem(0)
    }

    LaunchedEffect(quickMenuItem) {
        if (quickMenuItem != null) {
            hadQuickMenu = true
        } else if (hadQuickMenu) {
            hadQuickMenu = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(if (displayedItems.isNotEmpty()) firstPosterFocus else firstFilterFocus)
        }
    }

    BackHandler(enabled = quickMenuItem == null, onBack = onBack)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
    ) {
        // 1. Living Cinema w1280 ARGB_8888 Backdrop + Movie-Matched Ambient Glow + Theme-Anchored Glass Scrim
        LibraryCinemaBackdropLayer(
            meta = activePreviewMeta,
            ambientGlowColor = ambientGlowColor,
            canvasColor = canvasColor,
            isLight = palette.isLight
        )

        // 2. Foreground Library Content
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (isCompact) 16.dp else 44.dp,
                    vertical = if (isCompact) 14.dp else 24.dp
                )
        ) {
            // Row 1: VisionOS Frosted Glass Top Header Bar
            val headerShape = RoundedCornerShape(if (isCompact) 20.dp else 999.dp)
            if (isCompact) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .shadow(
                            elevation = 10.dp,
                            shape = headerShape,
                            ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.40f),
                            spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.48f)
                        )
                        .clip(headerShape)
                        .background(glassSurfaceFill)
                        .border(1.dp, glassSpecularBorder, headerShape)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        LibraryGlassBackButton(isCompact = true, onClick = onBack)
                        Text(
                            text = stringResource(R.string.home_top_library),
                            color = palette.textPrimary,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        LibraryCountBadge(count = displayedItems.size, isLight = palette.isLight)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HubGlassPill(
                            label = stringResource(R.string.home_sort_label, stringResource(selectedSort.labelRes)),
                            onClick = { selectedSort = selectedSort.next() },
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp
                        )
                        HubGlassPill(
                            label = stringResource(R.string.home_hide_watched),
                            selected = hideWatched,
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
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    LibraryGlassBackButton(isCompact = false, onClick = onBack)

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .shadow(
                                elevation = 10.dp,
                                shape = headerShape,
                                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.40f),
                                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.48f)
                            )
                            .clip(headerShape)
                            .background(glassSurfaceFill)
                            .border(1.dp, glassSpecularBorder, headerShape)
                            .padding(start = 20.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.home_top_library),
                                color = palette.textPrimary,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            LibraryCountBadge(count = displayedItems.size, isLight = palette.isLight)
                            Text(
                                text = "· ${hubLongPressHintText()}",
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            HubGlassPill(
                                label = stringResource(R.string.home_sort_label, stringResource(selectedSort.labelRes)),
                                borderless = true,
                                onClick = { selectedSort = selectedSort.next() },
                                horizontalPadding = 14.dp,
                                verticalPadding = 7.dp
                            )
                            HubGlassPill(
                                label = stringResource(R.string.home_hide_watched),
                                selected = hideWatched,
                                borderless = true,
                                onClick = { hideWatched = !hideWatched },
                                horizontalPadding = 14.dp,
                                verticalPadding = 7.dp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Row 2: VisionOS Frosted Filter Dock (Media Type Segment Control + Continue Watching toggle)
            val filterDockShape = RoundedCornerShape(if (isCompact) 18.dp else 999.dp)
            val filterDockFill = if (palette.isLight) Color(0xD9FFFFFF) else Color(0x9910141D)
            if (isCompact) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(filterDockShape)
                        .background(filterDockFill)
                        .border(1.dp, glassSpecularBorder, filterDockShape)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubMediaSegmentControl(
                        selectedType = selectedMediaType,
                        onSelectType = { selectedMediaType = it },
                        modifier = Modifier.focusRequester(firstFilterFocus)
                    )
                    HubGlassPill(
                        label = stringResource(R.string.home_chip_continue_watching),
                        icon = Icons.Rounded.PlayArrow,
                        selected = continueOnly,
                        onClick = { continueOnly = !continueOnly },
                        horizontalPadding = 12.dp,
                        verticalPadding = 7.dp
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(filterDockShape)
                        .background(filterDockFill)
                        .border(1.dp, glassSpecularBorder, filterDockShape)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    HubMediaSegmentControl(
                        selectedType = selectedMediaType,
                        onSelectType = { selectedMediaType = it },
                        modifier = Modifier.focusRequester(firstFilterFocus)
                    )
                    HubGlassPill(
                        label = stringResource(R.string.home_chip_continue_watching),
                        icon = Icons.Rounded.PlayArrow,
                        selected = continueOnly,
                        onClick = { continueOnly = !continueOnly },
                        horizontalPadding = 14.dp,
                        verticalPadding = 7.dp
                    )
                }
            }

            Spacer(modifier = Modifier.height(if (isCompact) 10.dp else 12.dp))

            if (displayedItems.isEmpty()) {
                val emptyCardFill = if (palette.isLight) Color(0xDCFFFFFF) else Color(0x99121620)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(emptyCardFill)
                            .border(1.dp, glassSpecularBorder, RoundedCornerShape(24.dp))
                            .padding(horizontal = 28.dp, vertical = 26.dp)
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
                                    stringResource(R.string.home_library_all_watched)
                                continueOnly && selectedMediaType == "movie" ->
                                    stringResource(R.string.home_library_no_cw_movies)
                                continueOnly && selectedMediaType == "tv" ->
                                    stringResource(R.string.home_library_no_cw_shows)
                                continueOnly ->
                                    stringResource(R.string.home_library_no_cw)
                                allItems.isEmpty() || selectedMediaType == "all" ->
                                    stringResource(R.string.home_library_empty)
                                selectedMediaType == "movie" ->
                                    stringResource(R.string.home_library_no_movies)
                                else ->
                                    stringResource(R.string.home_library_no_shows)
                            },
                            color = palette.textSecondary,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                // Quiet 1-Line Focused-Item Preview Strip above the Poster Grid
                LibraryFocusedPreviewStrip(
                    meta = activePreviewMeta,
                    ambientGlowColor = ambientGlowColor,
                    isCompact = isCompact,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = if (isCompact) 8.dp else 10.dp)
                )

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
                        contentPadding = PaddingValues(start = sidePad, end = sidePad, top = 8.dp, bottom = 32.dp)
                    ) {
                        itemsIndexed(
                            items = displayedItems,
                            key = { _, item -> item.libraryKey() },
                            contentType = { _, _ -> "library_poster" }
                        ) { index, item ->
                            val key = item.libraryKey()
                            val isInCloud = key in inCloudKeys || "${item.mediaType}:${item.tmdbId}" in inCloudKeys
                            val subtitle = remember(item.year, item.rating) {
                                listOfNotNull(
                                    item.year?.toString(),
                                    if (item.rating > 0.1) String.format(Locale.US, "★ %.1f", item.rating) else null
                                ).joinToString(" · ")
                            }

                            HubPosterCard(
                                title = item.title,
                                subtitle = subtitle,
                                posterUrl = item.posterUrl("w500"),
                                badge = when {
                                    isInCloud -> stringResource(R.string.home_badge_in_cloud)
                                    item.isTv -> stringResource(R.string.home_badge_tv)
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
                                onClick = { returnFocus.save("library", item.returnKey); onOpenItem(item) },
                                onFocused = {
                                    focusedLibraryMeta = item
                                    prefetchBackdrop(context, displayedItems.getOrNull(index + 1)?.backdropUrl("w1280"))
                                    prefetchBackdrop(context, displayedItems.getOrNull(index - 1)?.backdropUrl("w1280"))
                                },
                                onLongClick = { returnFocus.save("library", item.returnKey); menuIdx = index; quickMenuItem = item },
                                modifier = if (index == libraryAnchorIndex(menuIdx, returnIdx, displayedItems.lastIndex)) Modifier.focusRequester(firstPosterFocus) else Modifier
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
        com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(playFocus)
    }
    BackHandler(onBack = onDismiss)

    val subtitle = listOfNotNull(
        meta.year?.toString(),
        stringResource(if (meta.isTv) R.string.home_type_series else R.string.home_type_movie)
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
                label = stringResource(R.string.hud_pill_play),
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
                    label = stringResource(R.string.home_menu_open_details),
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
                    label = stringResource(R.string.home_menu_more_like_this),
                    icon = Icons.Rounded.AutoAwesome,
                    accentColor = palette.textPrimary,
                    onClick = {
                        onDismiss()
                        onMoreLikeThis()
                    }
                )
            }

            QuickMenuActionRow(
                label = stringResource(if (isInWatchlist) R.string.home_menu_remove_library else R.string.home_menu_add_library),
                icon = if (isInWatchlist) Icons.Rounded.BookmarkRemove else Icons.Rounded.Add,
                accentColor = palette.textPrimary,
                onClick = {
                    onDismiss()
                    onToggleWatchlist()
                }
            )

            if (isInContinueWatching && onRemoveContinueWatching != null) {
                QuickMenuActionRow(
                    label = stringResource(R.string.home_menu_remove_cw),
                    icon = Icons.Rounded.DeleteOutline,
                    accentColor = warnColor,
                    onClick = {
                        onDismiss()
                        onRemoveContinueWatching()
                    }
                )
            }

            QuickMenuActionRow(
                label = stringResource(R.string.home_menu_mark_watched),
                icon = Icons.Rounded.CheckCircle,
                accentColor = successColor,
                onClick = {
                    onDismiss()
                    onMarkWatched()
                }
            )

            Spacer(modifier = Modifier.height(2.dp))
            QuickMenuActionRow(
                label = stringResource(R.string.profile_cancel),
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

@Composable
private fun BoxScope.LibraryCinemaBackdropLayer(
    meta: MediaItemMeta?,
    ambientGlowColor: Color,
    canvasColor: Color,
    isLight: Boolean
) {
    val backdropUrl = meta?.backdropUrl("w1280")
    val context = LocalContext.current

    // Subtle full-bleed living w1280 ARGB_8888 backdrop with 220ms crossfade
    Crossfade(
        targetState = backdropUrl,
        animationSpec = HubMotion.spec(),
        label = "library_cinema_backdrop",
        modifier = Modifier.fillMaxSize()
    ) { url ->
        val backdropRequest = rememberOptimizedImageRequest(
            context = context,
            url = url,
            widthDp = 960.dp,
            heightDp = 540.dp,
            highQuality = true,
            crossfadeMs = 0
        )
        if (backdropRequest != null) {
            AsyncImage(
                model = backdropRequest,
                contentDescription = meta?.title,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (isLight) 0.24f else 0.44f
                    }
            )
        }
    }

    // Movie-matched ambient radial glow (0ms GPU gradient, zero Modifier.blur())
    val glowAlpha = if (isLight) 0.12f else 0.24f
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val radius = maxOf(size.width, size.height) * 0.75f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ambientGlowColor.copy(alpha = glowAlpha),
                            ambientGlowColor.copy(alpha = glowAlpha * 0.42f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.35f, size.height * 0.18f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
    )

    // Theme-anchored vertical glass scrim preserving Daylight Paper & Pure OLED contrast
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.60f else 0.50f),
                    0.26f to canvasColor.copy(alpha = if (isLight) 0.74f else 0.64f),
                    0.56f to canvasColor.copy(alpha = if (isLight) 0.88f else 0.80f),
                    1.0f to canvasColor.copy(alpha = 0.96f)
                )
            )
    )

    // Subtle horizontal edge vignette anchored to palette.canvas
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.horizontalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.45f else 0.48f),
                    0.18f to Color.Transparent,
                    0.82f to Color.Transparent,
                    1.0f to canvasColor.copy(alpha = if (isLight) 0.45f else 0.48f)
                )
            )
    )
}

@Composable
private fun LibraryGlassBackButton(
    isCompact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        animationSpec = HubMotion.spec(),
        label = "library_back_focus_scale"
    )
    val fill = when {
        focused -> palette.focusFill
        palette.isLight -> Color(0xD9FFFFFF)
        else -> Color(0xB312151E)
    }
    val contentColor = if (focused) palette.focusText else palette.textPrimary
    val specularBorder = if (palette.isLight) {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.06f)))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f)))
    }

    Row(
        modifier = modifier
            .height(if (isCompact) 40.dp else 46.dp)
            .then(if (isCompact) Modifier.width(40.dp) else Modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (focused) 12.dp else 8.dp,
                shape = RoundedCornerShape(999.dp),
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.38f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.46f)
            )
            .clip(RoundedCornerShape(999.dp))
            .background(fill)
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, RoundedCornerShape(999.dp))
                } else {
                    Modifier.border(1.dp, specularBorder, RoundedCornerShape(999.dp))
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 0.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_cd_back),
            tint = contentColor,
            modifier = Modifier.size(18.dp)
        )
        if (!isCompact) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.settings_cd_back),
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LibraryCountBadge(
    count: Int,
    isLight: Boolean
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val badgeFill = if (isLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.12f)
    val badgeBorder = if (isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.20f)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(badgeFill)
            .border(1.dp, badgeBorder, RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "$count",
            color = palette.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun LibraryFocusedPreviewStrip(
    meta: MediaItemMeta?,
    ambientGlowColor: Color,
    isCompact: Boolean,
    modifier: Modifier = Modifier
) {
    if (meta == null) return
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val stripFill = if (palette.isLight) Color(0xCCFFFFFF) else Color(0x8C10141D)
    val stripBorder = if (palette.isLight) {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.11f), Color.Black.copy(alpha = 0.04f)))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.07f)))
    }

    val typeTag = stringResource(if (meta.isTv) R.string.home_type_series else R.string.home_type_movie)
    val previewText = remember(meta, typeTag, palette.textPrimary, palette.textSecondary, palette.textMuted) {
        val details = buildList {
            meta.year?.let { add(it.toString()) }
            if (meta.rating > 0.1) add(String.format(Locale.US, "★ %.1f", meta.rating))
            val primaryGenre = meta.genres.firstOrNull() ?: typeTag
            add(primaryGenre)
        }.joinToString(" · ")
        buildAnnotatedString {
            withStyle(SpanStyle(color = palette.textPrimary, fontWeight = FontWeight.SemiBold)) {
                append(meta.title)
            }
            if (details.isNotBlank()) {
                withStyle(SpanStyle(color = palette.textMuted, fontWeight = FontWeight.Normal)) {
                    append("  ·  ")
                }
                withStyle(SpanStyle(color = palette.textSecondary, fontWeight = FontWeight.Medium)) {
                    append(details)
                }
            }
        }
    }

    val stripShape = RoundedCornerShape(if (isCompact) 14.dp else 999.dp)
    Row(
        modifier = modifier
            .clip(stripShape)
            .background(stripFill)
            .border(1.dp, stripBorder, stripShape)
            .padding(
                horizontal = if (isCompact) 12.dp else 16.dp,
                vertical = if (isCompact) 7.dp else 8.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(if (isCompact) 6.dp else 7.dp)
                .clip(CircleShape)
                .background(if (palette.isLight) palette.accent else ambientGlowColor.copy(alpha = 0.95f))
        )
        Text(
            text = previewText,
            fontSize = if (isCompact) 13.sp else 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
