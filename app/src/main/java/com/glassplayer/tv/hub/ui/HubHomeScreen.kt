package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.QualityRadarItem
import com.glassplayer.tv.hub.data.RdAccountInfo
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.data.tmdbImageUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun HubHomeScreen(
    state: HubHomeUiState,
    watchlist: List<WatchlistItem>,
    radarItems: List<QualityRadarItem> = emptyList(),
    newEpisodeBadges: Map<Int, String> = emptyMap(),
    surprisePick: MediaItemMeta? = null,
    activeProfile: UserProfile? = null,
    rdAccountInfo: RdAccountInfo? = null,
    availableUpdate: AppUpdateInfo? = null,
    updateDismissed: Boolean = false,
    updateDownloadProgress: Int? = null,
    tasteDnaTitle: String? = null,
    tasteDnaItems: List<MediaItemMeta> = emptyList(),
    listState: LazyListState = rememberLazyListState(),
    onNavigateSearch: () -> Unit,
    onNavigateCloud: () -> Unit = {},
    onNavigateSettings: () -> Unit,
    onNavigateProfiles: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onDismissUpdateBanner: () -> Unit = {},
    onInstallUpdate: (() -> Unit)? = null,
    onVoiceClick: () -> Unit = {},
    onSurpriseMe: () -> Unit = {},
    onDismissSurprise: () -> Unit = {},
    onRemoveRadarItem: (Int, String) -> Unit = { _, _ -> },
    onHeroDebouncedFocus: (MediaItemMeta) -> Unit,
    onSelectProvider: (StreamingProvider) -> Unit,
    onSelectProviderMediaType: (String) -> Unit,
    onOpenProviderGrid: (StreamingProvider) -> Unit,
    onLoadMoreProviderPicks: () -> Unit = {},
    onSmartPlay: (MediaItemMeta) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit,
    onResumeWatching: (WatchProgressEntry) -> Unit,
    onDismissContinueWatching: (WatchProgressEntry) -> Unit,
    onToggleWatchlist: (MediaItemMeta) -> Unit = {},
    onRemoveContinueWatching: (MediaItemMeta) -> Unit = {},
    onMarkWatched: (MediaItemMeta) -> Unit = {},
    onRefresh: () -> Unit
) {
    val themeMode = LocalHubThemeMode.current
    val homeLayout = LocalHubHomeLayout.current
    val palette = hubThemePalette(themeMode)
    val canvasColor = palette.canvas
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val isLeftRail = homeLayout == HubHomeLayout.LEFT_RAIL
    val layoutMetrics = rememberHubLayoutMetrics()
    val isSpatialStage = homeLayout == HubHomeLayout.SPATIAL_STAGE && !layoutMetrics.isCompactPhone
    val horizontalInset = when {
        layoutMetrics.isCompactPhone -> layoutMetrics.horizontalPadding
        isLeftRail -> 32.dp
        else -> 48.dp
    }
    val context = LocalContext.current
    val playerPrefs = remember(context) { PlayerPrefs(context) }
    var hasUsedLongPress by remember(playerPrefs) { mutableStateOf(playerPrefs.hasUsedLongPress) }
    var pendingHero by remember { mutableStateOf<MediaItemMeta?>(null) }
    var quickMenuItem by remember { mutableStateOf<MediaItemMeta?>(null) }
    val openQuickMenu: (MediaItemMeta) -> Unit = { meta ->
        if (!hasUsedLongPress) {
            hasUsedLongPress = true
            playerPrefs.hasUsedLongPress = true
        }
        quickMenuItem = meta
    }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var screensaverActive by remember { mutableStateOf(false) }

    val screensaverItems = remember(watchlist, state.trendingMovies, state.trendingShows) {
        val wlMeta = watchlist.mapNotNull { w ->
            state.trendingMovies.firstOrNull { it.tmdbId == w.tmdbId }
                ?: state.trendingShows.firstOrNull { it.tmdbId == w.tmdbId }
        }
        (wlMeta + state.trendingMovies + state.trendingShows)
            .filter { !it.backdropPath.isNullOrBlank() }
            .distinctBy { it.tmdbId }
    }

    LaunchedEffect(lastInteractionMs, state.credentials.ambientScreensaverEnabled, screensaverItems.size, surprisePick, quickMenuItem) {
        if (!state.credentials.ambientScreensaverEnabled || screensaverItems.isEmpty() || surprisePick != null || quickMenuItem != null) {
            screensaverActive = false
            return@LaunchedEffect
        }
        delay(120_000L) // 2 minutes idle -> 4K Ambient Cinema Screensaver
        screensaverActive = true
    }
    val readyRadarItems = remember(radarItems, state.providerMediaType) {
        radarItems.filter { it.isReady && matchesMediaFilter(it.mediaType, state.providerMediaType) }
    }
    val filteredContinueWatching = remember(state.continueWatching, state.providerMediaType) {
        state.continueWatching.filter { matchesMediaFilter(it.mediaType, state.providerMediaType) }
    }
    val filteredWatchlist = remember(watchlist, state.providerMediaType) {
        watchlist.filter { matchesMediaFilter(it.mediaType, state.providerMediaType) }
    }
    val filteredTasteDna = remember(tasteDnaItems, state.providerMediaType) {
        tasteDnaItems.filter { matchesMediaFilter(it.mediaType, state.providerMediaType) }
    }
    var focusedRadarItem by remember(readyRadarItems) {
        mutableStateOf(readyRadarItems.firstOrNull())
    }
    val initialFocus = remember { FocusRequester() }
    val topNavFocus = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()

    // Standard TV couch ergonomics: Back when scrolled scrolls smoothly to top & focuses Top Bar
    BackHandler(
        enabled = !isSpatialStage &&
            surprisePick == null &&
            quickMenuItem == null &&
            (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
    ) {
        coroutineScope.launch {
            listState.animateScrollToItem(0)
            runCatching { topNavFocus.requestFocus() }
        }
    }

    // Restore focus cleanly to Top Nav when SurprisePickModal dismisses
    var hadSurpriseModal by remember { mutableStateOf(false) }
    LaunchedEffect(surprisePick != null) {
        if (surprisePick != null) {
            hadSurpriseModal = true
        } else if (hadSurpriseModal) {
            hadSurpriseModal = false
            runCatching { topNavFocus.requestFocus() }
        }
    }

    // Restore focus cleanly to Top Nav when PosterQuickMenuModal dismisses
    var hadQuickMenu by remember { mutableStateOf(false) }
    LaunchedEffect(quickMenuItem != null) {
        if (quickMenuItem != null) {
            hadQuickMenu = true
        } else if (hadQuickMenu) {
            hadQuickMenu = false
            runCatching { topNavFocus.requestFocus() }
        }
    }

    // Restore focus cleanly to Top Nav when AmbientScreensaverOverlay dismisses
    var hadScreensaver by remember { mutableStateOf(false) }
    LaunchedEffect(screensaverActive) {
        if (screensaverActive) {
            hadScreensaver = true
        } else if (hadScreensaver) {
            hadScreensaver = false
            runCatching { topNavFocus.requestFocus() }
        }
    }

    // 130ms debounced Hero Spotlight on focus change
    LaunchedEffect(pendingHero) {
        val target = pendingHero ?: return@LaunchedEffect
        delay(130)
        onHeroDebouncedFocus(target)
    }

    // Restore D-pad focus on Home entry (both at top and when returning to a scrolled Home screen)
    LaunchedEffect(isSpatialStage) {
        if (isSpatialStage) return@LaunchedEffect
        val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        val needsSetupNow = !state.credentials.hasRdAuth || state.credentials.scraperBaseUrls.isEmpty()
        runCatching {
            if (atTop && needsSetupNow) initialFocus.requestFocus() else topNavFocus.requestFocus()
        }
    }

    val showMoviesRail = state.providerMediaType != "tv"
    val showShowsRail = state.providerMediaType != "movie"

    val isEmptyCatalog = state.trendingMovies.isEmpty() && state.trendingShows.isEmpty()

    val profileLabel = when {
        activeProfile == null -> "Main"
        activeProfile.isKids -> "${activeProfile.name} · Kids"
        else -> activeProfile.name
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    lastInteractionMs = System.currentTimeMillis()
                }
                false
            }
    ) {
        if (isSpatialStage) {
            SpatialCinemaStageHome(
                state = state,
                watchlist = watchlist,
                newEpisodeBadges = newEpisodeBadges,
                activeProfile = activeProfile,
                profileLabel = profileLabel,
                availableUpdate = availableUpdate,
                updateDismissed = updateDismissed,
                updateDownloadProgress = updateDownloadProgress,
                hasUsedLongPress = hasUsedLongPress,
                topNavFocus = topNavFocus,
                onNavigateSearch = onNavigateSearch,
                onVoiceClick = onVoiceClick,
                onOpenLibrary = onOpenLibrary,
                onNavigateSettings = onNavigateSettings,
                onNavigateProfiles = onNavigateProfiles,
                onInstallUpdate = onInstallUpdate,
                onRefresh = onRefresh,
                onFocusHero = { pendingHero = it },
                onOpenDetails = onOpenDetails,
                onResumeWatching = onResumeWatching,
                onOpenQuickMenu = openQuickMenu
            )
        } else {
        // Isolated Hero Backdrop & Scrims (state.heroMeta changes never recompose the LazyColumn)
        HeroBackdropLayer(
            state = state,
            listState = listState,
            canvasColor = canvasColor
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = if (isLeftRail) 68.dp else 0.dp)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = if (isLeftRail) 18.dp else 76.dp, bottom = 36.dp)
            ) {
            // 1. Fixed-height transparent spacer reserving space for PinnedHeroOverlay (zero height jumps)
            item(key = "hero_spacer", contentType = "spacer") {
                Spacer(Modifier.height(if (isLeftRail) 172.dp else 188.dp))
            }

            // 1b. Subtle Dismissible Update Available Pill + RD Expiry Amber Banner
            val showUpdateBanner = availableUpdate != null && !updateDismissed
            val showRdExpiryBanner = rdAccountInfo != null && (!rdAccountInfo.isPremium || rdAccountInfo.daysRemaining <= 5)
            if (showUpdateBanner) {
                item(key = "update_available_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalInset, vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (palette.isLight) Color(0xECF0FDF4) else Color(0xCC111D2B))
                            .border(1.dp, successColor.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = successColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Update Available: v${availableUpdate!!.versionName}",
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val isDownloading = updateDownloadProgress != null
                            HubGlassPill(
                                label = if (isDownloading) {
                                    "Downloading ${updateDownloadProgress}%"
                                } else {
                                    "Update Now"
                                },
                                icon = Icons.Rounded.Download,
                                accentBorder = successColor.copy(alpha = 0.7f),
                                onClick = {
                                    if (!isDownloading) {
                                        onInstallUpdate?.invoke() ?: onNavigateSettings()
                                    }
                                }
                            )
                            if (!isDownloading) {
                                HubGlassPill(
                                    label = "Dismiss",
                                    icon = Icons.Rounded.Close,
                                    onClick = onDismissUpdateBanner
                                )
                            }
                        }
                    }
                }
            }
            if (showRdExpiryBanner) {
                item(key = "rd_expiry_banner") {
                    val info = rdAccountInfo!!
                    val warningText = if (!info.isPremium || info.daysRemaining <= 0) {
                        "Real-Debrid Premium expired · Renew your account to keep streaming in 4K."
                    } else {
                        "Real-Debrid expires in ${info.daysRemaining} day(s) · Renew soon to avoid interruptions."
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalInset, vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (palette.isLight) Color(0xECFFFBEB) else Color(0xCC261D0D))
                            .border(1.dp, warnColor.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = warnColor,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = warningText,
                                color = warnColor,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        HubGlassPill(
                            label = "Settings",
                            icon = Icons.Rounded.Settings,
                            accentBorder = warnColor.copy(alpha = 0.7f),
                            onClick = onNavigateSettings
                        )
                    }
                }
            }

            // 2. First-Run 2-Step Setup Card whenever RD or an Addon URL isn't configured yet (TMDB is optional)
            val needsSetup = !state.credentials.hasRdAuth ||
                state.credentials.scraperBaseUrls.isEmpty()
            if (needsSetup) {
                item(key = "setup_card") {
                    SetupOnboardingCard(
                        hasRd = state.credentials.hasRdAuth,
                        hasAddon = state.credentials.scraperBaseUrls.isNotEmpty(),
                        onOpenSettings = onNavigateSettings,
                        ctaFocusRequester = initialFocus
                    )
                }
            }

            // 4. Error / Offline Banner with clean Retry pill when network failed
            if (!state.errorMessage.isNullOrBlank() || (state.hasNetworkError && isEmptyCatalog)) {
                item(key = "home_error") {
                    val bannerBg = when {
                        palette.isLight && state.isOfflineCache -> Color(0xECFFFBEB)
                        palette.isLight -> Color(0xECFEF2F2)
                        state.isOfflineCache -> Color(0xCC181E2B)
                        else -> Color(0xCC241216)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalInset, vertical = 8.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(bannerBg)
                            .border(
                                1.dp,
                                if (state.isOfflineCache) warnColor.copy(alpha = 0.55f)
                                else dangerColor.copy(alpha = 0.6f),
                                RoundedCornerShape(14.dp)
                            )
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = state.errorMessage ?: "Unable to reach TMDB. Check your connection.",
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (state.hasNetworkError) {
                            Spacer(modifier = Modifier.width(12.dp))
                            HubGlassPill(
                                label = "Retry",
                                icon = Icons.Rounded.Refresh,
                                selected = isEmptyCatalog,
                                onClick = onRefresh
                            )
                        }
                    }
                }
            }

            // 4b. Quality Radar · Now Available! Rail
            if (readyRadarItems.isNotEmpty()) {
                item(key = "quality_radar_ready") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalInset, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Radar,
                                contentDescription = null,
                                tint = successColor,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Quality Radar · Now Available!",
                                color = palette.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            HubBadge(
                                text = "${readyRadarItems.size} READY",
                                tint = successColor.copy(alpha = 0.16f),
                                borderTint = successColor.copy(alpha = 0.45f),
                                textColor = successColor
                            )
                        }
                        focusedRadarItem?.let { activeRadar ->
                            HubGlassPill(
                                label = "Clear Radar",
                                icon = Icons.Rounded.Close,
                                accentBorder = dangerColor.copy(alpha = 0.45f),
                                onClick = { onRemoveRadarItem(activeRadar.tmdbId, activeRadar.mediaType) }
                            )
                        }
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = horizontalInset, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        itemsIndexed(
                            readyRadarItems,
                            key = { _, it -> "radar_${it.mediaType}_${it.tmdbId}" },
                            contentType = { _, _ -> "poster" }
                        ) { _, item ->
                            val meta = remember(item.tmdbId, item.mediaType, item.title, item.year, item.posterPath, item.imdbId) {
                                MediaItemMeta(
                                    tmdbId = item.tmdbId,
                                    imdbId = item.imdbId,
                                    mediaType = item.mediaType,
                                    title = item.title,
                                    year = item.year,
                                    posterPath = item.posterPath
                                )
                            }
                            HubPosterCard(
                                title = item.title,
                                subtitle = item.year?.toString().orEmpty(),
                                posterUrl = item.posterUrl("w342"),
                                badge = item.foundQualityBadge ?: item.targetQuality.label,
                                badgeTint = Color(0xE00E2418),
                                badgeBorderTint = HubTokens.AccentSuccess.copy(alpha = 0.85f),
                                badgeTextColor = HubTokens.AccentSuccess,
                                onClick = { onOpenDetails(meta) },
                                onLongClick = { openQuickMenu(meta) },
                                onFocused = {
                                    focusedRadarItem = item
                                    pendingHero = meta
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 5. Continue Watching Rail (with progress bars + TV remote long-press Quick Menu)
            if (filteredContinueWatching.isNotEmpty()) {
                item(key = "continue_watching") {
                    RailSectionHeader(
                        title = "Continue Watching",
                        trailing = if (!hasUsedLongPress) "Hold OK for options" else null
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = horizontalInset, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        itemsIndexed(
                            filteredContinueWatching,
                            key = { _, it -> it.storageKey },
                            contentType = { _, _ -> "poster" }
                        ) { index, entry ->
                            val cardArtworkUrl = remember(entry.backdropPath, entry.posterPath) {
                                tmdbImageUrl(entry.backdropPath, "w780") ?: tmdbImageUrl(entry.posterPath, "w342")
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
                            val entryMeta = remember(entry.tmdbId, entry.imdbId, entry.mediaType, entry.title, entry.posterPath, entry.backdropPath) {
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
                                onClick = { onResumeWatching(entry) },
                                onLongClick = { openQuickMenu(entryMeta) },
                                onFocused = {
                                    pendingHero = entryMeta
                                    if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                                        coroutineScope.launch { listState.animateScrollToItem(0) }
                                    }
                                    prefetchBackdrop(
                                        context,
                                        tmdbImageUrl(filteredContinueWatching.getOrNull(index + 1)?.backdropPath, "w780")
                                    )
                                    prefetchBackdrop(
                                        context,
                                        tmdbImageUrl(filteredContinueWatching.getOrNull(index - 1)?.backdropPath, "w780")
                                    )
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 6. My Library Rail when non-empty (zero-dig access right below Continue Watching)
            if (filteredWatchlist.isNotEmpty()) {
                item(key = "my_list") {
                    RailSectionHeader(
                        title = "My Library",
                        trailing = if (!hasUsedLongPress) {
                            "${filteredWatchlist.size} saved · Hold OK to remove"
                        } else {
                            "${filteredWatchlist.size} saved"
                        }
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = horizontalInset, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        itemsIndexed(
                            filteredWatchlist,
                            key = { _, it -> "${it.mediaType}_${it.tmdbId}" },
                            contentType = { _, _ -> "poster" }
                        ) { index, item ->
                            val meta = remember(item.tmdbId, item.mediaType, item.title, item.year, item.posterPath) {
                                MediaItemMeta(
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
                                posterUrl = item.posterUrl("w342"),
                                badge = newEpBadge ?: if (item.mediaType.equals("tv", true)) "TV" else null,
                                badgeTint = if (newEpBadge != null) Color(0xE61F2A12) else Color(0xCC0D1017),
                                badgeBorderTint = if (newEpBadge != null) HubTokens.AccentWarn.copy(alpha = 0.9f) else Color(0x66FFFFFF),
                                badgeTextColor = if (newEpBadge != null) HubTokens.AccentWarn else Color.White,
                                onClick = { onOpenDetails(meta) },
                                onLongClick = { openQuickMenu(meta) },
                                onFocused = {
                                    pendingHero = meta
                                    val nextWl = filteredWatchlist.getOrNull(index + 1)
                                    val prevWl = filteredWatchlist.getOrNull(index - 1)
                                    val nextBackdrop = nextWl?.let { w ->
                                        state.trendingMovies.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                            ?: state.trendingShows.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                    }
                                    val prevBackdrop = prevWl?.let { w ->
                                        state.trendingMovies.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                            ?: state.trendingShows.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                    }
                                    prefetchBackdrop(context, nextBackdrop)
                                    prefetchBackdrop(context, prevBackdrop)
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 7b. Private "Taste DNA" Recommendations ("For You Tonight")
            if (filteredTasteDna.isNotEmpty()) {
                item(key = "taste_dna_rail") {
                    val dnaHeading = tasteDnaTitle?.takeIf { it.isNotBlank() }?.let {
                        "For You Tonight · $it"
                    } ?: "For You Tonight"
                    RailSectionHeader(
                        title = dnaHeading,
                        trailing = "Taste DNA"
                    )
                    MediaPosterRail(
                        items = filteredTasteDna,
                        onItemClick = onOpenDetails,
                        onItemFocused = { pendingHero = it },
                        onItemLongClick = { openQuickMenu(it) }
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 8. Trending Movies Rail
            if (showMoviesRail && state.trendingMovies.isNotEmpty()) {
                item(key = "trending_movies") {
                    RailSectionHeader(
                        title = "Trending Movies",
                        trailing = if (!hasUsedLongPress && filteredContinueWatching.isEmpty() && filteredWatchlist.isEmpty()) "Hold OK on any title for options" else null
                    )
                    MediaPosterRail(
                        items = state.trendingMovies,
                        onItemClick = onOpenDetails,
                        onItemFocused = {
                            pendingHero = it
                            if (filteredContinueWatching.isEmpty() &&
                                filteredWatchlist.isEmpty() &&
                                readyRadarItems.isEmpty() &&
                                filteredTasteDna.isEmpty() &&
                                (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
                            ) {
                                coroutineScope.launch { listState.animateScrollToItem(0) }
                            }
                        },
                        onItemLongClick = { openQuickMenu(it) }
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 9. Trending Shows Rail
            if (showShowsRail && state.trendingShows.isNotEmpty()) {
                item(key = "trending_shows") {
                    RailSectionHeader(title = "Trending Shows")
                    MediaPosterRail(
                        items = state.trendingShows,
                        onItemClick = onOpenDetails,
                        onItemFocused = {
                            pendingHero = it
                            if (filteredContinueWatching.isEmpty() &&
                                filteredWatchlist.isEmpty() &&
                                readyRadarItems.isEmpty() &&
                                filteredTasteDna.isEmpty() &&
                                (!showMoviesRail || state.trendingMovies.isEmpty()) &&
                                (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
                            ) {
                                coroutineScope.launch { listState.animateScrollToItem(0) }
                            }
                        },
                        onItemLongClick = { openQuickMenu(it) }
                    )
                }
            }

            // Quiet discoverability footer hint for TV remote long-press (auto-hides once learned)
            if (!hasUsedLongPress) {
                item(key = "long_press_hint_footer") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp, bottom = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Hold OK on any title for options",
                            color = palette.textMuted.copy(alpha = 0.72f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
            }

            // Pinned & Isolated Hero Spotlight (melts away on scroll; zero top-edge slicing or rail recomposition)
            PinnedHeroOverlay(
                state = state,
                listState = listState,
                isLeftRail = isLeftRail,
                horizontalInset = horizontalInset,
                modifier = Modifier.align(Alignment.TopStart)
            )

            // Floating Apple TV+ Liquid Glass Top Navigation Pill (when Top Bar layout is active)
            if (!isLeftRail) {
                val pillSurface = if (palette.isLight) Color(0xD9FFFFFF) else Color(0xA813161E)
                val pillBorderBrush = if (palette.isLight) {
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.06f))
                    )
                } else {
                    Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.10f))
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(top = 14.dp, start = 24.dp, end = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .shadow(
                                elevation = 14.dp,
                                shape = RoundedCornerShape(999.dp),
                                ambientColor = Color.Black.copy(alpha = 0.45f),
                                spotColor = Color.Black.copy(alpha = 0.55f)
                            )
                            .clip(RoundedCornerShape(999.dp))
                            .background(pillSurface)
                            .border(1.dp, pillBorderBrush, RoundedCornerShape(999.dp))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        HubGlassPill(
                            label = "Home",
                            selected = state.providerMediaType == "all",
                            borderless = true,
                            horizontalPadding = 14.dp,
                            verticalPadding = 7.dp,
                            onClick = {
                                pendingHero = null
                                if (state.providerMediaType != "all") {
                                    onSelectProviderMediaType("all")
                                } else {
                                    onRefresh()
                                }
                                coroutineScope.launch { listState.animateScrollToItem(0) }
                            },
                            modifier = Modifier.focusRequester(topNavFocus)
                        )
                        HubMediaSegmentControl(
                            selectedType = state.providerMediaType,
                            onSelectType = { nextType ->
                                pendingHero = null
                                onSelectProviderMediaType(nextType)
                                coroutineScope.launch { listState.animateScrollToItem(0) }
                            }
                        )
                        HubGlassPill(
                            label = "Library",
                            borderless = true,
                            horizontalPadding = 14.dp,
                            verticalPadding = 7.dp,
                            onClick = onOpenLibrary
                        )
                        HubGlassPill(
                            label = "Search",
                            icon = Icons.Rounded.Search,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp,
                            onClick = onNavigateSearch
                        )
                        HubGlassPill(
                            label = "Mic",
                            icon = Icons.Rounded.Mic,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp,
                            onClick = onVoiceClick
                        )
                        HubGlassPill(
                            label = "Settings",
                            icon = Icons.Rounded.Settings,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp,
                            onClick = onNavigateSettings
                        )
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .width(1.dp)
                                .height(18.dp)
                                .background(palette.borderSubtle)
                        )
                        HubGlassPill(
                            label = profileLabel,
                            icon = if (activeProfile?.isKids == true) Icons.Rounded.ChildCare else Icons.Rounded.Person,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp,
                            onClick = onNavigateProfiles
                        )
                    }
                }
            }
        }

        // Collapsible Left Icon Rail overlaid on top of content (zero layout reflow on expand/collapse)
        if (isLeftRail) {
            HomeLeftIconRail(
                activeMediaType = state.providerMediaType,
                profileLabel = profileLabel,
                isKidsProfile = activeProfile?.isKids == true,
                homeFocusRequester = topNavFocus,
                onSearch = onNavigateSearch,
                onVoice = onVoiceClick,
                onHome = {
                    pendingHero = null
                    if (state.providerMediaType != "all") {
                        onSelectProviderMediaType("all")
                    } else {
                        onRefresh()
                    }
                    coroutineScope.launch { listState.animateScrollToItem(0) }
                },
                onMovies = {
                    pendingHero = null
                    onSelectProviderMediaType("movie")
                    coroutineScope.launch { listState.animateScrollToItem(0) }
                },
                onTv = {
                    pendingHero = null
                    onSelectProviderMediaType("tv")
                    coroutineScope.launch { listState.animateScrollToItem(0) }
                },
                onLibrary = onOpenLibrary,
                onSettings = onNavigateSettings,
                onProfiles = onNavigateProfiles,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .zIndex(3f)
            )
        }
        }

        // Surprise Me Pick Modal
        if (surprisePick != null) {
            SurprisePickModal(
                pick = surprisePick,
                onPlayNow = {
                    onDismissSurprise()
                    onSmartPlay(surprisePick)
                },
                onNextPick = onSurpriseMe,
                onDetails = {
                    onDismissSurprise()
                    onOpenDetails(surprisePick)
                },
                onClose = onDismissSurprise
            )
        }

        // Long-Press Quick Action Menu on any Home poster card
        quickMenuItem?.let { activeMeta ->
            val isInWl = watchlist.any {
                it.tmdbId == activeMeta.tmdbId && it.mediaType.equals(activeMeta.mediaType, ignoreCase = true)
            }
            val isInCw = state.continueWatching.any {
                it.tmdbId == activeMeta.tmdbId && it.mediaType.equals(activeMeta.mediaType, ignoreCase = true)
            }
            PosterQuickMenuModal(
                meta = activeMeta,
                isInWatchlist = isInWl,
                isInContinueWatching = isInCw,
                onPlay = { onSmartPlay(activeMeta) },
                onToggleWatchlist = { onToggleWatchlist(activeMeta) },
                onRemoveContinueWatching = if (isInCw) {
                    { onRemoveContinueWatching(activeMeta) }
                } else {
                    null
                },
                onMarkWatched = { onMarkWatched(activeMeta) },
                onOpenDetails = {
                    onOpenDetails(activeMeta)
                    quickMenuItem = null
                },
                onDismiss = { quickMenuItem = null }
            )
        }

        // 4K Ambient Cinema Screensaver (2 min idle on Home)
        if (screensaverActive && screensaverItems.isNotEmpty()) {
            AmbientScreensaverOverlay(
                items = screensaverItems,
                onOpenItem = onOpenDetails,
                onDismiss = {
                    screensaverActive = false
                    lastInteractionMs = System.currentTimeMillis()
                }
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SurprisePickModal(
    pick: MediaItemMeta,
    onPlayNow: () -> Unit,
    onNextPick: () -> Unit,
    onDetails: () -> Unit,
    onClose: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val playNowFocus = remember { FocusRequester() }
    LaunchedEffect(pick.tmdbId) {
        runCatching { playNowFocus.requestFocus() }
    }
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val backdropRequest = rememberOptimizedImageRequest(
        context = context,
        url = pick.backdropUrl("w780") ?: pick.posterUrl("w342"),
        widthDp = 680.dp,
        heightDp = 240.dp,
        highQuality = true
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.76f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface)
                .border(1.5.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(palette.canvas)
            ) {
                if (backdropRequest != null) {
                    AsyncImage(
                        model = backdropRequest,
                        contentDescription = pick.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to palette.surface.copy(alpha = 0.25f),
                                0.55f to Color.Transparent,
                                1.0f to palette.surface
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(16.dp)
                ) {
                    HubBadge(
                        text = "SURPRISE PICK",
                        tint = if (palette.isLight) Color(0xE6FFFBEB) else Color(0xD91F2414),
                        borderTint = warnColor.copy(alpha = 0.8f),
                        textColor = warnColor
                    )
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = pick.title,
                    color = palette.textPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pick.year?.let { HubBadge(text = it.toString()) }
                    if (pick.rating > 0.1) {
                        HubBadge(
                            text = String.format(Locale.US, "★ %.1f", pick.rating),
                            tint = warnColor.copy(alpha = 0.16f),
                            borderTint = warnColor.copy(alpha = 0.45f),
                            textColor = warnColor
                        )
                    }
                    HubBadge(text = if (pick.isTv) "TV SERIES" else "MOVIE")
                    pick.genres.take(2).forEach { g -> HubBadge(text = g) }
                }

                if (pick.overview.isNotBlank()) {
                    Text(
                        text = pick.overview,
                        color = palette.textSecondary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubGlassPill(
                        label = "Play Now",
                        icon = Icons.Rounded.PlayArrow,
                        selected = true,
                        accentBorder = palette.focusFill.copy(alpha = 0.85f),
                        onClick = onPlayNow,
                        modifier = Modifier.focusRequester(playNowFocus)
                    )
                    HubGlassPill(
                        label = "Next Pick",
                        icon = Icons.Rounded.Shuffle,
                        onClick = onNextPick
                    )
                    HubGlassPill(
                        label = "Details",
                        icon = Icons.Rounded.Info,
                        onClick = onDetails
                    )
                    HubGlassPill(
                        label = "Close",
                        icon = Icons.Rounded.Close,
                        onClick = onClose
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeLeftIconRail(
    activeMediaType: String,
    profileLabel: String,
    isKidsProfile: Boolean,
    homeFocusRequester: FocusRequester,
    onSearch: () -> Unit,
    onVoice: () -> Unit,
    onHome: () -> Unit,
    onMovies: () -> Unit,
    onTv: () -> Unit,
    onLibrary: () -> Unit,
    onSettings: () -> Unit,
    onProfiles: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val canvasColor = palette.canvas
    var railExpanded by remember { mutableStateOf(false) }
    val railWidth by animateDpAsState(
        targetValue = if (railExpanded) 196.dp else 68.dp,
        animationSpec = tween(180),
        label = "left_rail_width"
    )

    Box(
        modifier = modifier
            .fillMaxHeight()
            .onFocusChanged { state -> railExpanded = state.hasFocus }
    ) {
        Box(
            modifier = Modifier
                .width(if (railExpanded) 268.dp else 96.dp)
                .fillMaxHeight()
                .background(
                    if (railExpanded) {
                        Brush.horizontalGradient(
                            0f to canvasColor.copy(alpha = 0.96f),
                            0.68f to canvasColor.copy(alpha = 0.88f),
                            1f to Color.Transparent
                        )
                    } else {
                        Brush.horizontalGradient(
                            0f to canvasColor.copy(alpha = 0.88f),
                            0.52f to canvasColor.copy(alpha = 0.64f),
                            0.80f to canvasColor.copy(alpha = 0.24f),
                            1f to Color.Transparent
                        )
                    }
                )
        )
        Column(
            modifier = Modifier
                .width(railWidth)
                .fillMaxHeight()
                .padding(horizontal = 10.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = if (railExpanded) Alignment.Start else Alignment.CenterHorizontally
        ) {
            HomeRailNavItem(
                icon = Icons.Rounded.Search,
                label = "Search",
                selected = false,
                expanded = railExpanded,
                onClick = onSearch
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Mic,
                label = "Voice",
                selected = false,
                expanded = railExpanded,
                onClick = onVoice
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Home,
                label = "Home",
                selected = activeMediaType == "all",
                expanded = railExpanded,
                onClick = onHome,
                modifier = Modifier.focusRequester(homeFocusRequester)
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Movie,
                label = "Movies",
                selected = activeMediaType == "movie",
                expanded = railExpanded,
                onClick = onMovies
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Tv,
                label = "TV Shows",
                selected = activeMediaType == "tv",
                expanded = railExpanded,
                onClick = onTv
            )
            HomeRailNavItem(
                icon = Icons.Rounded.VideoLibrary,
                label = "Library",
                selected = false,
                expanded = railExpanded,
                onClick = onLibrary
            )

            Spacer(modifier = Modifier.weight(1f))

            HomeRailNavItem(
                icon = Icons.Rounded.Settings,
                label = "Settings",
                selected = false,
                expanded = railExpanded,
                onClick = onSettings
            )
            HomeRailNavItem(
                icon = if (isKidsProfile) Icons.Rounded.ChildCare else Icons.Rounded.Person,
                label = profileLabel,
                selected = false,
                expanded = railExpanded,
                onClick = onProfiles
            )
        }
    }
}

@Composable
private fun HomeRailNavItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }

    val bg = when {
        focused -> palette.focusFill
        selected -> palette.pillSelectedFill
        else -> Color.Transparent
    }
    val fg = when {
        focused -> palette.focusText
        selected -> palette.textPrimary
        else -> palette.textMuted
    }

    Row(
        modifier = modifier
            .then(if (expanded) Modifier.fillMaxWidth() else Modifier.size(44.dp))
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (expanded) 14.dp else 0.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (expanded) Arrangement.spacedBy(12.dp) else Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(20.dp)
        )
        if (expanded) {
            Text(
                text = label,
                color = fg,
                fontSize = 14.sp,
                fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun matchesMediaFilter(mediaType: String, filter: String): Boolean = when (filter.lowercase()) {
    "movie" -> !mediaType.equals("tv", ignoreCase = true)
    "tv" -> mediaType.equals("tv", ignoreCase = true)
    else -> true
}

private fun resolveHeroMeta(state: HubHomeUiState): MediaItemMeta? = when (state.providerMediaType.lowercase()) {
    "tv" ->
        state.heroMeta?.takeIf { it.isTv }
            ?: state.trendingShows.firstOrNull()
    "movie" ->
        state.heroMeta?.takeIf { !it.isTv }
            ?: state.trendingMovies.firstOrNull()
    else ->
        state.heroMeta
            ?: state.trendingMovies.firstOrNull()
            ?: state.trendingShows.firstOrNull()
}

@Composable
private fun BoxScope.HeroBackdropLayer(
    state: HubHomeUiState,
    listState: LazyListState,
    canvasColor: Color
) {
    val hero = resolveHeroMeta(state)
    val heroBackdropUrl = hero?.backdropUrl("w780")
    val context = LocalContext.current

    // Full-bleed Hero Backdrop (top ~60% with TopCenter framing + draw-phase scroll parallax)
    Crossfade(
        targetState = heroBackdropUrl,
        animationSpec = tween(200),
        label = "hero_backdrop",
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.60f)
            .align(Alignment.TopEnd)
            .graphicsLayer {
                val offset = if (listState.firstVisibleItemIndex == 0) {
                    listState.firstVisibleItemScrollOffset.toFloat()
                } else {
                    250f
                }
                translationY = -(offset * 0.28f).coerceAtMost(70f)
            }
    ) { backdropUrl ->
        val backdropRequest = rememberOptimizedImageRequest(
            context = context,
            url = backdropUrl,
            widthDp = 780.dp,
            heightDp = 440.dp,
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
    if (hero != null && heroBackdropUrl != null) {
        // Left-to-right 5-stop cubic vignette anchored to palette.canvas for title legibility
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.64f)
                .align(Alignment.TopCenter)
                .background(
                    Brush.horizontalGradient(
                        0.0f to canvasColor.copy(alpha = 1.0f),
                        0.22f to canvasColor.copy(alpha = 0.76f),
                        0.48f to canvasColor.copy(alpha = 0.38f),
                        0.74f to canvasColor.copy(alpha = 0.12f),
                        1.0f to canvasColor.copy(alpha = 0.0f)
                    )
                )
        )
        // Top 5-stop cubic scrim anchored to palette.canvas (clean in both OLED and Daylight Paper)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(104.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        0.0f to canvasColor.copy(alpha = 1.0f),
                        0.22f to canvasColor.copy(alpha = 0.76f),
                        0.48f to canvasColor.copy(alpha = 0.38f),
                        0.76f to canvasColor.copy(alpha = 0.12f),
                        1.0f to canvasColor.copy(alpha = 0.0f)
                    )
                )
        )
        // Bottom-up 5-stop cubic scrim blending hero seamlessly into the poster rails
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.64f)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        0.0f to canvasColor.copy(alpha = 0.0f),
                        0.36f to canvasColor.copy(alpha = 0.12f),
                        0.60f to canvasColor.copy(alpha = 0.38f),
                        0.82f to canvasColor.copy(alpha = 0.76f),
                        1.0f to canvasColor.copy(alpha = 1.0f)
                    )
                )
        )
    }
}

@Composable
private fun PinnedHeroOverlay(
    state: HubHomeUiState,
    listState: LazyListState,
    isLeftRail: Boolean,
    horizontalInset: Dp,
    modifier: Modifier = Modifier
) {
    val hero = resolveHeroMeta(state)
    val heroScrollAlpha by remember(listState) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex == 0) {
                (1f - listState.firstVisibleItemScrollOffset / 90f).coerceIn(0f, 1f)
            } else {
                0f
            }
        }
    }
    if (hero == null && !state.isLoadingHome) return

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                top = if (isLeftRail) 20.dp else 72.dp,
                start = horizontalInset,
                end = horizontalInset
            )
            .height(if (isLeftRail) 172.dp else 188.dp)
            .graphicsLayer { alpha = heroScrollAlpha },
        contentAlignment = Alignment.CenterStart
    ) {
        if (hero != null) {
            HeroSpotlightSection(meta = hero)
        } else if (state.isLoadingHome) {
            val palette = hubThemePalette(LocalHubThemeMode.current)
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.5.dp)
            }
        }
    }
}

@Composable
private fun HeroSpotlightSection(
    meta: MediaItemMeta
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val metaLine = remember(meta.year, meta.rating, meta.isTv, meta.runtimeMin, meta.genres) {
        buildList {
            meta.year?.let { add(it.toString()) }
            if (meta.rating > 0.1) add(String.format(Locale.US, "★ %.1f", meta.rating))
            add(if (meta.isTv) "TV Series" else "Movie")
            val rt = formatRuntimeMinutes(meta.runtimeMin)
            if (rt.isNotBlank()) add(rt)
            meta.genres.take(2).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
        }.joinToString("  ·  ")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 640.dp)
    ) {
        HubTitleLogoOrText(
            title = meta.title,
            logoUrl = if (meta.logoPath != null) meta.logoUrl("w300") else null,
            maxWidth = 360.dp,
            maxHeight = 72.dp,
            fallbackFontSize = 34.sp,
            fallbackLineHeight = 38.sp
        )
        if (metaLine.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = metaLine,
                color = palette.textMuted,
                fontSize = 13.sp,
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
                lineHeight = 19.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.58f)
            )
        }
    }
}

@Composable
private fun SetupOnboardingCard(
    hasRd: Boolean,
    hasAddon: Boolean,
    onOpenSettings: () -> Unit,
    ctaFocusRequester: FocusRequester
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val isLeftRail = LocalHubHomeLayout.current == HubHomeLayout.LEFT_RAIL
    val layoutMetrics = rememberHubLayoutMetrics()
    val horizontalInset = when {
        layoutMetrics.isCompactPhone -> layoutMetrics.horizontalPadding
        isLeftRail -> 32.dp
        else -> 48.dp
    }
    val completedCount = (if (hasRd) 1 else 0) + (if (hasAddon) 1 else 0)
    val badgeAccent = if (completedCount >= 1) successColor else warnColor
    Column(
        modifier = Modifier
            .padding(horizontal = horizontalInset, vertical = 14.dp)
            .fillMaxWidth(if (layoutMetrics.isCompactPhone) 1f else 0.78f)
            .clip(RoundedCornerShape(22.dp))
            .background(if (palette.isLight) palette.surface.copy(alpha = 0.94f) else HubTokens.GlassFill)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Quick TV Setup",
                    color = palette.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Posters & search work out of the box. Scan one QR code from your phone to start playing.",
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            }
            HubBadge(
                text = "$completedCount/2 complete",
                tint = badgeAccent.copy(alpha = 0.16f),
                borderTint = badgeAccent.copy(alpha = 0.45f),
                textColor = badgeAccent
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SetupStepRow(
                stepNumber = 1,
                title = "Connect Real-Debrid",
                detail = "Instant cached 4K HDR streaming & RD Cloud",
                completed = hasRd
            )
            SetupStepRow(
                stepNumber = 2,
                title = "Add an Addon Link via QR",
                detail = "Paste your Stremio-compatible addon link so GlassPlayer can find streams",
                completed = hasAddon
            )
        }

        Spacer(modifier = Modifier.height(2.dp))
        HubGlassPill(
            label = "Open Setup in Settings",
            icon = Icons.Rounded.QrCode2,
            selected = true,
            onClick = onOpenSettings,
            modifier = Modifier.focusRequester(ctaFocusRequester)
        )

        Text(
            text = "GlassPlayer is a clean media player and does not host or provide content. Users are solely responsible for the cloud accounts and third-party addons they connect.",
            color = palette.textMuted,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            maxLines = 2
        )
    }
}

@Composable
private fun SetupStepRow(
    stepNumber: Int,
    title: String,
    detail: String,
    completed: Boolean,
    optional: Boolean = false
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(
                    when {
                        completed -> successColor.copy(alpha = 0.16f)
                        optional -> palette.pillSelectedFill
                        else -> warnColor.copy(alpha = 0.16f)
                    }
                )
                .border(
                    1.dp,
                    when {
                        completed -> successColor.copy(alpha = 0.7f)
                        optional -> palette.borderSubtle
                        else -> warnColor.copy(alpha = 0.7f)
                    },
                    RoundedCornerShape(999.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (completed) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Done",
                    tint = successColor,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                Text(
                    text = stepNumber.toString(),
                    color = if (optional) palette.textSecondary else warnColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Column {
            Text(
                text = title,
                color = if (completed) successColor else palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = detail,
                color = palette.textMuted,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun RailSectionHeader(title: String, trailing: String? = null) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val isLeftRail = LocalHubHomeLayout.current == HubHomeLayout.LEFT_RAIL
    val layoutMetrics = rememberHubLayoutMetrics()
    val horizontalInset = when {
        layoutMetrics.isCompactPhone -> layoutMetrics.horizontalPadding
        isLeftRail -> 32.dp
        else -> 48.dp
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalInset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!trailing.isNullOrBlank()) {
            Text(text = trailing, color = palette.textMuted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun MediaPosterRail(
    items: List<MediaItemMeta>,
    onItemClick: (MediaItemMeta) -> Unit,
    onItemFocused: (MediaItemMeta) -> Unit,
    onItemLongClick: ((MediaItemMeta) -> Unit)? = null,
    isLoadingMore: Boolean = false,
    hasMore: Boolean = false,
    onLoadMore: (() -> Unit)? = null
) {
    val rowState = rememberLazyListState()
    if (onLoadMore != null && hasMore) {
        val shouldLoadMore by remember(items.size, hasMore, isLoadingMore) {
            derivedStateOf {
                if (!hasMore || isLoadingMore || items.isEmpty()) return@derivedStateOf false
                val lastVisible = rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= (items.size - 4).coerceAtLeast(0)
            }
        }
        LaunchedEffect(shouldLoadMore) {
            if (shouldLoadMore) onLoadMore()
        }
    }

    val context = LocalContext.current
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val isLeftRail = LocalHubHomeLayout.current == HubHomeLayout.LEFT_RAIL
    val layoutMetrics = rememberHubLayoutMetrics()
    val horizontalInset = when {
        layoutMetrics.isCompactPhone -> layoutMetrics.horizontalPadding
        isLeftRail -> 32.dp
        else -> 48.dp
    }
    LazyRow(
        state = rowState,
        contentPadding = PaddingValues(horizontal = horizontalInset, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(layoutMetrics.gridGap),
        verticalAlignment = Alignment.Top
    ) {
        itemsIndexed(
            items,
            key = { _, it -> "${it.mediaType}_${it.tmdbId}" },
            contentType = { _, _ -> "poster" }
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
                posterUrl = item.posterUrl("w342"),
                badge = if (item.isTv) "TV" else null,
                onClick = { onItemClick(item) },
                onLongClick = onItemLongClick?.let { cb -> { cb(item) } },
                onFocused = {
                    onItemFocused(item)
                    prefetchBackdrop(context, items.getOrNull(index + 1)?.backdropUrl("w780"))
                    prefetchBackdrop(context, items.getOrNull(index - 1)?.backdropUrl("w780"))
                }
            )
        }
        if (isLoadingMore) {
            item(key = "rail_loading_more") {
                Box(
                    modifier = Modifier
                        .width(64.dp)
                        .height(212.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        color = palette.textSecondary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

private enum class SpatialDeckKind(val label: String) {
    CONTINUE_WATCHING("Continue Watching"),
    MY_LIBRARY("My Library"),
    TRENDING_MOVIES("Trending Movies"),
    TRENDING_SHOWS("Trending Shows")
}

private fun resolveMovieAmbientGlow(meta: MediaItemMeta?): Color {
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
private fun BoxScope.SpatialCinemaStageHome(
    state: HubHomeUiState,
    watchlist: List<WatchlistItem>,
    newEpisodeBadges: Map<Int, String>,
    activeProfile: UserProfile?,
    profileLabel: String,
    availableUpdate: AppUpdateInfo?,
    updateDismissed: Boolean,
    updateDownloadProgress: Int?,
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
    onOpenQuickMenu: (MediaItemMeta) -> Unit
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
    LaunchedEffect(availableDecks) {
        if (availableDecks.isNotEmpty() && activeDeck !in availableDecks) {
            activeDeck = availableDecks.first()
        }
    }

    val activeDeckIndex = availableDecks.indexOf(activeDeck).coerceAtLeast(0)
    val carouselState = rememberLazyListState()
    val firstCardFocus = remember { FocusRequester() }
    var focusCarouselNonce by remember { mutableIntStateOf(0) }

    // Resolve the first item of any deck so switching decks immediately previews its backdrop
    fun firstMetaForDeck(deck: SpatialDeckKind): MediaItemMeta? = when (deck) {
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
            state.trendingMovies.firstOrNull { it.tmdbId == item.tmdbId }
                ?: state.trendingShows.firstOrNull { it.tmdbId == item.tmdbId }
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

    val heroMeta = state.heroMeta
        ?: firstMetaForDeck(activeDeck)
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
        if (nextDeck == activeDeck) {
            if (moveFocusToCarousel) {
                focusCarouselNonce++
            }
            return
        }
        activeDeck = nextDeck
        firstMetaForDeck(nextDeck)?.let(onFocusHero)
        coroutineScope.launch {
            carouselState.scrollToItem(0)
            if (moveFocusToCarousel) {
                focusCarouselNonce++
            }
        }
    }

    // Request initial focus on the first carousel card (or top capsule if catalog is empty)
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
                val isDownloading = updateDownloadProgress != null
                HubGlassPill(
                    label = if (isDownloading) {
                        "Updating ${updateDownloadProgress}%"
                    } else {
                        "Update v${availableUpdate!!.versionName}"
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
            }
        }

        // Visible Deck Tabs directly above the single bottom carousel
        if (availableDecks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 44.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    availableDecks.forEach { deck ->
                        SpatialDeckTab(
                            label = deck.label,
                            selected = deck == activeDeck,
                            onClick = { switchDeck(deck, moveFocusToCarousel = true) }
                        )
                    }
                }
                if (!hasUsedLongPress) {
                    Text(
                        text = "Hold OK for options",
                        color = palette.textMuted.copy(alpha = 0.72f),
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
                                if (activeDeckIndex < availableDecks.lastIndex) {
                                    switchDeck(availableDecks[activeDeckIndex + 1], moveFocusToCarousel = true)
                                    true
                                } else {
                                    false
                                }
                            }
                            Key.DirectionUp -> {
                                if (activeDeckIndex > 0) {
                                    switchDeck(availableDecks[activeDeckIndex - 1], moveFocusToCarousel = true)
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
                    when (activeDeck) {
                        SpatialDeckKind.CONTINUE_WATCHING -> {
                            itemsIndexed(
                                state.continueWatching,
                                key = { _, it -> "spatial_cw_${it.storageKey}" },
                                contentType = { _, _ -> "spatial_cw_card" }
                            ) { index, entry ->
                                val cardArtworkUrl = remember(entry.backdropPath, entry.posterPath) {
                                    tmdbImageUrl(entry.backdropPath, "w780")
                                        ?: tmdbImageUrl(entry.posterPath, "w342")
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
                                    modifier = if (index == 0) Modifier.focusRequester(firstCardFocus) else Modifier,
                                    onClick = { onResumeWatching(entry) },
                                    onLongClick = { onOpenQuickMenu(entryMeta) },
                                    onFocused = {
                                        onFocusHero(entryMeta)
                                        prefetchBackdrop(
                                            context,
                                            tmdbImageUrl(state.continueWatching.getOrNull(index + 1)?.backdropPath, "w780")
                                        )
                                        prefetchBackdrop(
                                            context,
                                            tmdbImageUrl(state.continueWatching.getOrNull(index - 1)?.backdropPath, "w780")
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
                                    state.trendingMovies,
                                    state.trendingShows
                                ) {
                                    state.trendingMovies.firstOrNull { it.tmdbId == item.tmdbId }
                                        ?: state.trendingShows.firstOrNull { it.tmdbId == item.tmdbId }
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
                                    posterUrl = item.posterUrl("w342"),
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
                                        val nextBackdrop = nextWl?.let { w ->
                                            state.trendingMovies.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                                ?: state.trendingShows.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                        }
                                        val prevBackdrop = prevWl?.let { w ->
                                            state.trendingMovies.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                                ?: state.trendingShows.firstOrNull { it.tmdbId == w.tmdbId }?.backdropUrl("w780")
                                        }
                                        prefetchBackdrop(context, nextBackdrop)
                                        prefetchBackdrop(context, prevBackdrop)
                                    }
                                )
                            }
                        }

                        SpatialDeckKind.TRENDING_MOVIES, SpatialDeckKind.TRENDING_SHOWS -> {
                            val items = if (activeDeck == SpatialDeckKind.TRENDING_MOVIES) {
                                state.trendingMovies
                            } else {
                                state.trendingShows
                            }
                            itemsIndexed(
                                items,
                                key = { _, it -> "spatial_${activeDeck.name}_${it.mediaType}_${it.tmdbId}" },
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
                                    posterUrl = item.posterUrl("w342"),
                                    badge = if (item.isTv) "TV" else null,
                                    width = 136.dp,
                                    height = 204.dp,
                                    modifier = if (index == 0) Modifier.focusRequester(firstCardFocus) else Modifier,
                                    onClick = { onOpenDetails(item) },
                                    onLongClick = { onOpenQuickMenu(item) },
                                    onFocused = {
                                        onFocusHero(item)
                                        prefetchBackdrop(context, items.getOrNull(index + 1)?.backdropUrl("w780"))
                                        prefetchBackdrop(context, items.getOrNull(index - 1)?.backdropUrl("w780"))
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
    val heroBackdropUrl = hero?.backdropUrl("w780")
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
    val glowAlpha = if (isLight) 0.12f else 0.18f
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

    // Bottom-up 5-stop cubic scrim anchoring the Deck Tabs & Bottom Carousel cleanly
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.34f to canvasColor.copy(alpha = if (isLight) 0.18f else 0.12f),
                    0.56f to canvasColor.copy(alpha = if (isLight) 0.58f else 0.48f),
                    0.78f to canvasColor.copy(alpha = if (isLight) 0.88f else 0.84f),
                    1.0f to canvasColor.copy(alpha = 0.98f)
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
            maxWidth = 400.dp,
            maxHeight = 76.dp,
            fallbackFontSize = 36.sp,
            fallbackLineHeight = 40.sp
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
        else -> palette.textPrimary.copy(alpha = 0.45f)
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
