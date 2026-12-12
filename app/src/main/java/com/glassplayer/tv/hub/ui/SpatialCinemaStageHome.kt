package com.glassplayer.tv.hub.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.data.tmdbImageUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.Locale

private enum class SpatialDeckKind(val label: String) {
    CONTINUE_WATCHING("Continue Watching"),
    MY_LIBRARY("My Library"),
    TRENDING_MOVIES("Trending Movies"),
    TRENDING_SHOWS("Trending Shows")
}

internal fun resolveMovieAmbientGlow(meta: MediaItemMeta?): Color {
    if (meta == null) return Color(0xFF1E293B)
    val genresLower = meta.genres.map { it.lowercase(Locale.US) }
    return when {
        genresLower.any { it.contains("sci") || it.contains("science") } -> Color(0xFF1E3A5F)
        genresLower.any { it.contains("action") || it.contains("adventure") || it.contains("western") || it.contains("war") } -> Color(0xFF4A3219)
        genresLower.any { it.contains("horror") || it.contains("thriller") || it.contains("crime") || it.contains("mystery") } -> Color(0xFF3D1622)
        genresLower.any { it.contains("animation") || it.contains("family") || it.contains("fantasy") } -> Color(0xFF2A2352)
        genresLower.any { it.contains("comedy") || it.contains("romance") || it.contains("music") } -> Color(0xFF382442)
        genresLower.any { it.contains("drama") || it.contains("history") || it.contains("documentary") } -> Color(0xFF1B3340)
        else -> {
            // Deterministic atmospheric fallback when genre tags are sparse
            val palette = listOf(
                Color(0xFF1E3A5F),
                Color(0xFF4A3219),
                Color(0xFF3D1622),
                Color(0xFF2A2352),
                Color(0xFF1E293B)
            )
            val hash = (meta.title.hashCode() and Int.MAX_VALUE) % palette.size
            palette[hash]
        }
    }
}

@Composable
internal fun BoxScope.SpatialCinemaStageHome(
    state: HubHomeUiState,
    watchlist: List<WatchlistItem>,
    newEpisodeBadges: Map<Int, String>,
    activeProfile: UserProfile?,
    profileLabel: String,
    availableUpdate: AppUpdateInfo?,
    updateDismissed: Boolean,
    updateDownloadProgress: Int?,
    updateDownloadProgressFlow: StateFlow<Int?>? = null,
    hasUsedLongPress: Boolean,
    topNavFocus: FocusRequester,
    onNavigateSearch: () -> Unit,
    onVoiceClick: () -> Unit,
    onOpenLibrary: () -> Unit,
    onNavigateSettings: () -> Unit,
    onNavigateProfiles: () -> Unit,
    onInstallUpdate: (() -> Unit)?,
    onRefresh: () -> Unit,
    onFocusHero: (MediaItemMeta) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit,
    onResumeWatching: (WatchProgressEntry) -> Unit,
    onOpenQuickMenu: (MediaItemMeta) -> Unit,
    onWarmHomeItem: ((MediaItemMeta) -> Unit)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val canvasColor = palette.canvas
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val availableDecks = remember(
        state.continueWatching,
        watchlist,
        state.trendingMovies,
        state.trendingShows
    ) {
        buildList {
            if (state.continueWatching.isNotEmpty()) add(SpatialDeckKind.CONTINUE_WATCHING)
            if (watchlist.isNotEmpty()) add(SpatialDeckKind.MY_LIBRARY)
            if (state.trendingMovies.isNotEmpty()) add(SpatialDeckKind.TRENDING_MOVIES)
            if (state.trendingShows.isNotEmpty()) add(SpatialDeckKind.TRENDING_SHOWS)
        }
    }

    var activeDeck by remember { mutableStateOf(availableDecks.firstOrNull() ?: SpatialDeckKind.TRENDING_MOVIES) }
    val resolvedActiveDeck = availableDecks.firstOrNull { it == activeDeck } ?: availableDecks.firstOrNull()

    val activeDeckIndex = resolvedActiveDeck?.let { availableDecks.indexOf(it) }?.coerceAtLeast(0) ?: 0
    val carouselState = rememberLazyListState()
    val firstCardFocus = remember { FocusRequester() }
    var focusCarouselNonce by remember { mutableIntStateOf(0) }
    var focusedContinueWatchingMeta by remember { mutableStateOf<MediaItemMeta?>(null) }
    val latestOnWarmHomeItem by rememberUpdatedState(onWarmHomeItem)

    // 800ms dwell speculative read-only warmup on focused Continue Watching card (0 RD writes)
    LaunchedEffect(focusedContinueWatchingMeta, resolvedActiveDeck) {
        if (resolvedActiveDeck != SpatialDeckKind.CONTINUE_WATCHING) return@LaunchedEffect
        val meta = focusedContinueWatchingMeta ?: return@LaunchedEffect
        delay(800L)
        latestOnWarmHomeItem?.invoke(meta)
    }

    val trendingById = remember(state.trendingMovies, state.trendingShows) {
        buildMap<Int, MediaItemMeta>(state.trendingMovies.size + state.trendingShows.size) {
            state.trendingMovies.forEach { putIfAbsent(it.tmdbId, it) }
            state.trendingShows.forEach { putIfAbsent(it.tmdbId, it) }
        }
    }

    // Resolve the first item of any deck so switching decks immediately previews its backdrop
    fun firstMetaForDeck(deck: SpatialDeckKind?): MediaItemMeta? = when (deck) {
        null -> null
        SpatialDeckKind.CONTINUE_WATCHING -> state.continueWatching.firstOrNull()?.let { entry ->
            MediaItemMeta(
                tmdbId = entry.tmdbId,
                imdbId = entry.imdbId,
                mediaType = entry.mediaType,
                title = entry.title,
                posterPath = entry.posterPath,
                backdropPath = entry.backdropPath
            )
        }
        SpatialDeckKind.MY_LIBRARY -> watchlist.firstOrNull()?.let { item ->
            trendingById[item.tmdbId]
                ?: MediaItemMeta(
                    tmdbId = item.tmdbId,
                    mediaType = item.mediaType,
                    title = item.title,
                    year = item.year?.toIntOrNull(),
                    posterPath = item.posterPath
                )
        }
        SpatialDeckKind.TRENDING_MOVIES -> state.trendingMovies.firstOrNull()
        SpatialDeckKind.TRENDING_SHOWS -> state.trendingShows.firstOrNull()
    }

    LaunchedEffect(availableDecks) {
        val fallbackDeck = availableDecks.firstOrNull()
        if (fallbackDeck != null && activeDeck !in availableDecks) {
            activeDeck = fallbackDeck
            carouselState.scrollToItem(0)
            firstMetaForDeck(fallbackDeck)?.let(onFocusHero)
            focusCarouselNonce++
        }
    }

    val heroMeta = state.heroMeta
        ?: firstMetaForDeck(resolvedActiveDeck)
        ?: state.trendingMovies.firstOrNull()
        ?: state.trendingShows.firstOrNull()

    val targetGlowColor = remember(heroMeta?.tmdbId, heroMeta?.genres, heroMeta?.title) {
        resolveMovieAmbientGlow(heroMeta)
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = targetGlowColor,
        animationSpec = tween(450),
        label = "spatial_ambient_glow"
    )

    fun switchDeck(nextDeck: SpatialDeckKind, moveFocusToCarousel: Boolean) {
        if (nextDeck !in availableDecks) return
        if (nextDeck == resolvedActiveDeck) {
            if (moveFocusToCarousel) {
                focusCarouselNonce++
            }
            return
        }
        activeDeck = nextDeck
        if (nextDeck != SpatialDeckKind.CONTINUE_WATCHING) {
            focusedContinueWatchingMeta = null
        }
        firstMetaForDeck(nextDeck)?.let(onFocusHero)
        coroutineScope.launch {
            carouselState.scrollToItem(0)
            if (moveFocusToCarousel) {
                focusCarouselNonce++
            }
        }
    }

    // Request initial focus on the first carousel card (or top capsule while decks are loading/empty)
    LaunchedEffect(availableDecks.isNotEmpty(), focusCarouselNonce) {
        if (availableDecks.isNotEmpty()) {
            delay(40)
            runCatching { firstCardFocus.requestFocus() }
        } else {
            runCatching { topNavFocus.requestFocus() }
        }
    }

    // 1. 100% Full-Bleed Living 4K Backdrop + Movie-Matched Ambient Color Glow
    SpatialStageBackdropLayer(
        hero = heroMeta,
        ambientGlowColor = ambientGlowColor,
        canvasColor = canvasColor,
        isLight = palette.isLight
    )

    // 2. Quiet Top-Start Status Pill (Setup / Update / Offline Retry — only shown when actionable)
    val needsSetup = !state.credentials.hasRdAuth || state.credentials.scraperBaseUrls.isEmpty()
    val showUpdateBanner = availableUpdate != null && !updateDismissed
    val isEmptyCatalog = state.trendingMovies.isEmpty() && state.trendingShows.isEmpty()
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn

    if (needsSetup || showUpdateBanner || (state.hasNetworkError && isEmptyCatalog)) {
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 24.dp, start = 44.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (needsSetup) {
                HubGlassPill(
                    label = "Finish TV Setup",
                    icon = Icons.Rounded.QrCode2,
                    accentBorder = warnColor.copy(alpha = 0.7f),
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    onClick = onNavigateSettings
                )
            }
            if (showUpdateBanner) {
                SpatialUpdateProgressPill(
                    versionName = availableUpdate!!.versionName,
                    updateDownloadProgress = updateDownloadProgress,
                    updateDownloadProgressFlow = updateDownloadProgressFlow,
                    successColor = successColor,
                    onInstallUpdate = onInstallUpdate,
                    onNavigateSettings = onNavigateSettings
                )
            }
            if (state.hasNetworkError && isEmptyCatalog) {
                HubGlassPill(
                    label = "Retry",
                    icon = Icons.Rounded.Refresh,
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    onClick = onRefresh
                )
            }
        }
    }

    // 3. Top-Right Micro-Glass Capsule with Smooth Focus-Expanding 1-Word Labels
    SpatialTopRightCapsule(
        profileLabel = profileLabel,
        isKidsProfile = activeProfile?.isKids == true,
        searchFocusRequester = topNavFocus,
        onSearch = onNavigateSearch,
        onVoice = onVoiceClick,
        onLibrary = onOpenLibrary,
        onSettings = onNavigateSettings,
        onProfiles = onNavigateProfiles,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = 24.dp, end = 40.dp)
            .zIndex(3f)
    )

    // 4. Lower Stage: Pinned Lower-Left Hero Info + Visible Deck Tabs + Single Depth-of-Field Carousel
    Column(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .padding(bottom = 18.dp)
    ) {
        // Pinned Lower-Left Hero Info (ZERO action buttons)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 44.dp)
                .padding(bottom = 14.dp),
            contentAlignment = Alignment.BottomStart
        ) {
            if (heroMeta != null) {
                SpatialHeroInfo(meta = heroMeta)
            } else if (state.isLoadingHome) {
                CircularProgressIndicator(
                    color = palette.textPrimary,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp)
                )
            } else if (!state.errorMessage.isNullOrBlank()) {
                Text(
                    text = state.errorMessage,
                    color = palette.textSecondary,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 560.dp)
                )
            }
        }

        // Visible Deck Tabs directly above the single bottom carousel
        if (availableDecks.isNotEmpty() && resolvedActiveDeck != null) {
            val dockFill = if (palette.isLight) Color(0xCCFFFFFF) else Color(0x8C10141D)
            val dockBorder = if (palette.isLight) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.16f)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 44.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(dockFill)
                        .border(1.dp, dockBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    availableDecks.forEach { deck ->
                        SpatialDeckTab(
                            label = deck.label,
                            selected = deck == resolvedActiveDeck,
                            onClick = { switchDeck(deck, moveFocusToCarousel = true) }
                        )
                    }
                }
                if (!hasUsedLongPress) {
                    Text(
                        text = "Hold OK for options",
                        color = palette.textMuted.copy(alpha = if (palette.isLight) 0.90f else 0.72f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Single Floating Depth-of-Field Bottom Carousel (fixed height prevents Hero vertical jitter)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(248.dp)
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type != KeyEventType.KeyDown || availableDecks.size <= 1) {
                            return@onPreviewKeyEvent false
                        }
                        when (keyEvent.key) {
                            Key.DirectionDown -> {
                                val nextDeck = availableDecks.getOrNull(activeDeckIndex + 1)
                                if (nextDeck != null) {
                                    switchDeck(nextDeck, moveFocusToCarousel = true)
                                    true
                                } else {
                                    false
                                }
                            }
                            Key.DirectionUp -> {
                                val prevDeck = availableDecks.getOrNull(activeDeckIndex - 1)
                                if (prevDeck != null) {
                                    switchDeck(prevDeck, moveFocusToCarousel = true)
                                    true
                                } else {
                                    // At deck 0, let Up move naturally to the Deck Tabs / Top-Right Capsule
                                    false
                                }
                            }
                            else -> false
                        }
                    },
                contentAlignment = Alignment.BottomStart
            ) {
                LazyRow(
                    state = carouselState,
                    contentPadding = PaddingValues(horizontal = 44.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    when (resolvedActiveDeck) {
                        SpatialDeckKind.CONTINUE_WATCHING -> {
                            itemsIndexed(
                                state.continueWatching,
                                key = { _, it -> "spatial_cw_${it.storageKey}" },
                                contentType = { _, _ -> "spatial_cw_card" }
                            ) { index, entry ->
                                val cardArtworkUrl = remember(entry.backdropPath, entry.posterPath) {
                                    tmdbImageUrl(entry.backdropPath, "w1280")
                                        ?: tmdbImageUrl(entry.posterPath, "w500")
                                }
                                val sub = remember(entry.season, entry.episode, entry.progressPercent) {
                                    if (entry.season != null && entry.episode != null) {
                                        "S${entry.season}E${entry.episode} · ${entry.progressPercent.toInt()}%"
                                    } else {
                                        "${entry.progressPercent.toInt()}% watched"
                                    }
                                }
                                val newEpBadge = if (entry.mediaType.equals("tv", true)) {
                                    newEpisodeBadges[entry.tmdbId]
                                } else null
                                val entryMeta = remember(
                                    entry.tmdbId,
                                    entry.imdbId,
                                    entry.mediaType,
                                    entry.title,
                                    entry.posterPath,
                                    entry.backdropPath
                                ) {
                                    MediaItemMeta(
                                        tmdbId = entry.tmdbId,
                                        imdbId = entry.imdbId,
                                        mediaType = entry.mediaType,
                                        title = entry.title,
                                        posterPath = entry.posterPath,
                                        backdropPath = entry.backdropPath
                                    )
                                }
                                HubPosterCard(
                                    title = entry.title,
                                    subtitle = sub,
                                    posterUrl = cardArtworkUrl,
                                    badge = newEpBadge ?: if (entry.mediaType.equals("tv", true)) "TV" else null,
                                    badgeTint = if (newEpBadge != null) Color(0xE61F2A12) else Color(0xCC0D1017),
                                    badgeBorderTint = if (newEpBadge != null) HubTokens.AccentWarn.copy(alpha = 0.9f) else Color(0x66FFFFFF),
                                    badgeTextColor = if (newEpBadge != null) HubTokens.AccentWarn else Color.White,
                                    progressFraction = entry.progressPercent / 100f,
                                    width = 236.dp,
                                    height = 133.dp,
                                    modifier = (if (index == 0) Modifier.focusRequester(firstCardFocus) else Modifier)
                                        .onFocusChanged { focusState ->
                                            if (!focusState.isFocused &&
                                                focusedContinueWatchingMeta?.tmdbId == entryMeta.tmdbId &&
                                                focusedContinueWatchingMeta?.mediaType == entryMeta.mediaType
                                            ) {
                                                focusedContinueWatchingMeta = null
                                            }
                                        },
                                    onClick = { onResumeWatching(entry) },
                                    onLongClick = { onOpenQuickMenu(entryMeta) },
                                    onFocused = {
                                        focusedContinueWatchingMeta = entryMeta
                                        onFocusHero(entryMeta)
                                        prefetchBackdrop(
                                            context,
                                            tmdbImageUrl(state.continueWatching.getOrNull(index + 1)?.backdropPath, "w1280")
                                        )
                                        prefetchBackdrop(
                                            context,
                                            tmdbImageUrl(state.continueWatching.getOrNull(index - 1)?.backdropPath, "w1280")
                                        )
                                    }
                                )
                            }
                        }

                        SpatialDeckKind.MY_LIBRARY -> {
                            itemsIndexed(
                                watchlist,
                                key = { _, it -> "spatial_wl_${it.mediaType}_${it.tmdbId}" },
                                contentType = { _, _ -> "spatial_poster" }
                            ) { index, item ->
                                val resolvedMeta = remember(
                                    item.tmdbId,
                                    item.mediaType,
                                    item.title,
                                    item.year,
                                    item.posterPath,
                                    trendingById
                                ) {
                                    trendingById[item.tmdbId]
                                        ?: MediaItemMeta(
                                            tmdbId = item.tmdbId,
                                            mediaType = item.mediaType,
                                            title = item.title,
                                            year = item.year?.toIntOrNull(),
                                            posterPath = item.posterPath
                                        )
                                }
                                val newEpBadge = if (item.mediaType.equals("tv", true)) {
                                    newEpisodeBadges[item.tmdbId]
                                } else null
                                HubPosterCard(
                                    title = item.title,
                                    subtitle = item.year.orEmpty(),
                                    posterUrl = item.posterUrl("w500"),
                                    badge = newEpBadge ?: if (item.mediaType.equals("tv", true)) "TV" else null,
                                    badgeTint = if (newEpBadge != null) Color(0xE61F2A12) else Color(0xCC0D1017),
                                    badgeBorderTint = if (newEpBadge != null) HubTokens.AccentWarn.copy(alpha = 0.9f) else Color(0x66FFFFFF),
                                    badgeTextColor = if (newEpBadge != null) HubTokens.AccentWarn else Color.White,
                                    width = 136.dp,
                                    height = 204.dp,
                                    modifier = if (index == 0) Modifier.focusRequester(firstCardFocus) else Modifier,
                                    onClick = { onOpenDetails(resolvedMeta) },
                                    onLongClick = { onOpenQuickMenu(resolvedMeta) },
                                    onFocused = {
                                        onFocusHero(resolvedMeta)
                                        val nextWl = watchlist.getOrNull(index + 1)
                                        val prevWl = watchlist.getOrNull(index - 1)
                                        val nextBackdrop = nextWl?.let { w -> trendingById[w.tmdbId]?.backdropUrl("w1280") }
                                        val prevBackdrop = prevWl?.let { w -> trendingById[w.tmdbId]?.backdropUrl("w1280") }
                                        prefetchBackdrop(context, nextBackdrop)
                                        prefetchBackdrop(context, prevBackdrop)
                                    }
                                )
                            }
                        }

                        SpatialDeckKind.TRENDING_MOVIES, SpatialDeckKind.TRENDING_SHOWS -> {
                            val items = if (resolvedActiveDeck == SpatialDeckKind.TRENDING_MOVIES) {
                                state.trendingMovies
                            } else {
                                state.trendingShows
                            }
                            itemsIndexed(
                                items,
                                key = { _, it -> "spatial_${resolvedActiveDeck.name}_${it.mediaType}_${it.tmdbId}" },
                                contentType = { _, _ -> "spatial_poster" }
                            ) { index, item ->
                                val sub = remember(item.year, item.rating) {
                                    listOfNotNull(
                                        item.year?.toString(),
                                        if (item.rating > 0.1) String.format(Locale.US, "★ %.1f", item.rating) else null
                                    ).joinToString(" · ")
                                }
                                HubPosterCard(
                                    title = item.title,
                                    subtitle = sub,
                                    posterUrl = item.posterUrl("w500"),
                                    badge = if (item.isTv) "TV" else null,
                                    width = 136.dp,
                                    height = 204.dp,
                                    modifier = if (index == 0) Modifier.focusRequester(firstCardFocus) else Modifier,
                                    onClick = { onOpenDetails(item) },
                                    onLongClick = { onOpenQuickMenu(item) },
                                    onFocused = {
                                        onFocusHero(item)
                                        prefetchBackdrop(context, items.getOrNull(index + 1)?.backdropUrl("w1280"))
                                        prefetchBackdrop(context, items.getOrNull(index - 1)?.backdropUrl("w1280"))
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.SpatialStageBackdropLayer(
    hero: MediaItemMeta?,
    ambientGlowColor: Color,
    canvasColor: Color,
    isLight: Boolean
) {
    val heroBackdropUrl = hero?.backdropUrl("w1280")
    val context = LocalContext.current

    // 100% Full-Bleed Living Backdrop with 200ms crossfade & capped w780 RGB_565 decode
    Crossfade(
        targetState = heroBackdropUrl,
        animationSpec = tween(200),
        label = "spatial_hero_backdrop",
        modifier = Modifier.fillMaxSize()
    ) { backdropUrl ->
        val backdropRequest = rememberOptimizedImageRequest(
            context = context,
            url = backdropUrl,
            widthDp = 960.dp,
            heightDp = 540.dp,
            highQuality = true,
            crossfadeMs = 0
        )
        if (backdropRequest != null) {
            AsyncImage(
                model = backdropRequest,
                contentDescription = hero?.title,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    // Movie-Matched Ambient Color Glow behind the Hero (0ms GPU radial gradient, zero Modifier.blur())
    val glowAlpha = if (isLight) 0.14f else 0.24f
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val radius = maxOf(size.width, size.height) * 0.72f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ambientGlowColor.copy(alpha = glowAlpha),
                            ambientGlowColor.copy(alpha = glowAlpha * 0.42f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.24f, size.height * 0.56f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
    )

    // Left-to-right 5-stop cubic vignette for crisp Hero legibility
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.horizontalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.92f else 0.88f),
                    0.24f to canvasColor.copy(alpha = if (isLight) 0.68f else 0.58f),
                    0.50f to canvasColor.copy(alpha = if (isLight) 0.34f else 0.24f),
                    0.76f to canvasColor.copy(alpha = 0.06f),
                    1.0f to Color.Transparent
                )
            )
    )

    // Bottom-up 5-stop cubic scrim anchoring the Deck Tabs & Bottom Carousel cleanly while letting top 65% breathe
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.42f to canvasColor.copy(alpha = if (isLight) 0.14f else 0.08f),
                    0.62f to canvasColor.copy(alpha = if (isLight) 0.52f else 0.44f),
                    0.82f to canvasColor.copy(alpha = if (isLight) 0.86f else 0.82f),
                    1.0f to canvasColor.copy(alpha = 0.96f)
                )
            )
    )

    // Subtle top scrim for Top-Right Capsule contrast on bright backdrops
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .align(Alignment.TopCenter)
            .background(
                Brush.verticalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.62f else 0.46f),
                    0.55f to canvasColor.copy(alpha = if (isLight) 0.20f else 0.14f),
                    1.0f to Color.Transparent
                )
            )
    )
}

@Composable
private fun SpatialTopRightCapsule(
    profileLabel: String,
    isKidsProfile: Boolean,
    searchFocusRequester: FocusRequester,
    onSearch: () -> Unit,
    onVoice: () -> Unit,
    onLibrary: () -> Unit,
    onSettings: () -> Unit,
    onProfiles: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val capsuleFill = if (palette.isLight) Color(0xD9FFFFFF) else Color(0xB312151E)
    val capsuleBorder = if (palette.isLight) {
        Brush.verticalGradient(
            listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.06f))
        )
    } else {
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f))
        )
    }

    Row(
        modifier = modifier
            .shadow(
                elevation = 12.dp,
                shape = RoundedCornerShape(999.dp),
                ambientColor = Color.Black.copy(alpha = 0.40f),
                spotColor = Color.Black.copy(alpha = 0.50f)
            )
            .clip(RoundedCornerShape(999.dp))
            .background(capsuleFill)
            .border(1.dp, capsuleBorder, RoundedCornerShape(999.dp))
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.Search,
            label = "Search",
            onClick = onSearch,
            modifier = Modifier.focusRequester(searchFocusRequester)
        )
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.Mic,
            label = "Voice",
            onClick = onVoice
        )
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.VideoLibrary,
            label = "Library",
            onClick = onLibrary
        )
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.Settings,
            label = "Settings",
            onClick = onSettings
        )
        Box(
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .width(1.dp)
                .height(16.dp)
                .background(palette.borderSubtle)
        )
        SpatialCapsuleIconButton(
            icon = if (isKidsProfile) Icons.Rounded.ChildCare else Icons.Rounded.Person,
            label = profileLabel,
            onClick = onProfiles
        )
    }
}

@Composable
private fun SpatialCapsuleIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }

    val bg = if (focused) palette.focusFill else Color.Transparent
    val fg = if (focused) palette.focusText else palette.textSecondary

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (focused) 12.dp else 9.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(18.dp)
        )
        AnimatedVisibility(
            visible = focused,
            enter = fadeIn(tween(140)) + expandHorizontally(tween(160)),
            exit = fadeOut(tween(100)) + shrinkHorizontally(tween(140))
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

@Composable
private fun SpatialHeroInfo(
    meta: MediaItemMeta
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val metaLine = remember(meta.year, meta.genres, meta.rating, meta.isTv) {
        buildList {
            meta.year?.let { add(it.toString()) }
            val primaryTag = meta.genres.firstOrNull() ?: if (meta.isTv) "TV Series" else "Movie"
            add(primaryTag)
            if (meta.rating > 0.1) add(String.format(Locale.US, "★ %.1f", meta.rating))
        }.joinToString(" · ")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 620.dp)
    ) {
        HubTitleLogoOrText(
            title = meta.title,
            logoUrl = if (meta.logoPath != null) meta.logoUrl("w300") else null,
            maxWidth = 440.dp,
            maxHeight = 88.dp,
            fallbackFontSize = 44.sp,
            fallbackLineHeight = 48.sp
        )
        if (metaLine.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = metaLine,
                color = palette.textMuted,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (meta.overview.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = meta.overview,
                color = palette.textSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.52f)
            )
        }
    }
}

@Composable
private fun SpatialDeckTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }

    val textColor = when {
        focused -> palette.focusText
        selected -> palette.textPrimary
        palette.isLight -> palette.textSecondary.copy(alpha = 0.85f)
        else -> palette.textPrimary.copy(alpha = 0.50f)
    }
    val bgColor = if (focused) palette.focusFill else Color.Transparent

    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (focused) 12.dp else 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 14.sp,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (selected && !focused) {
            Spacer(modifier = Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .width(20.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(palette.textPrimary)
            )
        }
    }
}

/**
 * Isolated leaf composable for APK download progress in the Spatial Stage update pill so
 * download progress ticks never recompose [SpatialCinemaStageHome].
 */
@Composable
private fun SpatialUpdateProgressPill(
    versionName: String,
    updateDownloadProgress: Int?,
    updateDownloadProgressFlow: StateFlow<Int?>?,
    successColor: Color,
    onInstallUpdate: (() -> Unit)?,
    onNavigateSettings: () -> Unit
) {
    val progress = if (updateDownloadProgressFlow != null) {
        updateDownloadProgressFlow.collectAsState().value
    } else {
        updateDownloadProgress
    }
    val isDownloading = progress != null
    HubGlassPill(
        label = if (isDownloading) {
            "Updating ${progress}%"
        } else {
            "Update v$versionName"
        },
        icon = Icons.Rounded.SystemUpdate,
        accentBorder = successColor.copy(alpha = 0.7f),
        horizontalPadding = 14.dp,
        verticalPadding = 8.dp,
        onClick = {
            if (!isDownloading) {
                onInstallUpdate?.invoke() ?: onNavigateSettings()
            }
        }
    )
}
