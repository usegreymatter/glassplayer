package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.QualityRadarItem
import com.glassplayer.tv.hub.data.RdAccountInfo
import com.glassplayer.tv.hub.data.SetupReadiness
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.home.HomeRow
import com.glassplayer.tv.hub.home.HomeRowKind
import com.glassplayer.tv.hub.data.tmdbImageUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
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
    updateDownloadProgressFlow: StateFlow<Int?>? = null,
    tasteDnaTitle: String? = null,
    tasteDnaItems: List<MediaItemMeta> = emptyList(),
    listState: LazyListState = rememberLazyListState(),
    onNavigateSearch: () -> Unit,
    onNavigateCloud: () -> Unit = {},
    onNavigateSettings: () -> Unit, onFinishSetup: () -> Unit = onNavigateSettings,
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
    onRefresh: () -> Unit,
    onWarmHomeItem: ((MediaItemMeta) -> Unit)? = null,
    onLoadMoreTrending: ((String) -> Unit)? = null,
    onLoadSpatialDeck: ((deckKey: String, loadMore: Boolean) -> Unit)? = null,
    onOpenSpatialDeckGrid: ((title: String, items: List<MediaItemMeta>, deckKey: String) -> Unit)? = null,
    onMoreLikeThis: ((MediaItemMeta) -> Unit)? = null,
    onSpatialNavStateChanged: ((deckKey: String, carouselIndex: Int) -> Unit)? = null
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
    var focusedContinueWatchingMeta by remember { mutableStateOf<MediaItemMeta?>(null) }
    val latestOnWarmHomeItem by rememberUpdatedState(onWarmHomeItem)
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
    val wakeGate = remember { com.glassplayer.tv.hub.versions.ScreensaverWakeGate() }

    val trendingById = remember(state.trendingMovies, state.trendingShows) {
        buildMap<Int, MediaItemMeta>(state.trendingMovies.size + state.trendingShows.size) {
            state.trendingMovies.forEach { putIfAbsent(it.tmdbId, it) }
            state.trendingShows.forEach { putIfAbsent(it.tmdbId, it) }
        }
    }

    val screensaverItems = remember(watchlist, state.trendingMovies, state.trendingShows, trendingById) {
        val wlMeta = watchlist.mapNotNull { w -> trendingById[w.tmdbId] }
        (wlMeta + state.trendingMovies + state.trendingShows)
            .filter { !it.backdropPath.isNullOrBlank() }
            .distinctBy { it.tmdbId }
    }

    // lastInteractionMs changes on every D-pad press: read it via snapshotFlow, never as an effect key.
    LaunchedEffect(state.credentials.ambientScreensaverEnabled, screensaverItems.size, surprisePick, quickMenuItem) {
        if (!state.credentials.ambientScreensaverEnabled || screensaverItems.isEmpty() || surprisePick != null || quickMenuItem != null) {
            screensaverActive = false
            return@LaunchedEffect
        }
        // 2 minutes idle -> 4K Ambient Cinema Screensaver
        snapshotFlow { lastInteractionMs }.collectAfterQuiet(120_000L) { screensaverActive = true }
    }
    val readyRadarItems = remember(radarItems, state.providerMediaType) {
        radarItems.filter { it.isReady && matchesMediaFilter(it.mediaType, state.providerMediaType) }
    }
    // ONE pipeline: every rail below renders state.homeRows (HomeRowBuilder), filtered only by the Movies/TV chip.
    val homeRowsFiltered = remember(state.homeRows, state.providerMediaType) {
        val f = state.providerMediaType
        state.homeRows.map { r ->
            r.copy(
                entries = r.entries.filter { matchesMediaFilter(it.mediaType, f) },
                watchlist = r.watchlist.filter { matchesMediaFilter(it.mediaType, f) },
                metas = r.metas.filter { matchesMediaFilter(it.mediaType, f) }
            )
        }.filter { it.size > 0 }
    }
    val filteredContinueWatching = remember(homeRowsFiltered) {
        homeRowsFiltered.firstOrNull { it.kind == HomeRowKind.CONTINUE_WATCHING }?.entries.orEmpty()
    }
    val filteredWatchlist = remember(homeRowsFiltered) {
        homeRowsFiltered.firstOrNull { it.kind == HomeRowKind.MY_LIST }?.watchlist.orEmpty()
    }
    val railsBeforeList = remember(homeRowsFiltered) {
        homeRowsFiltered.takeIf { rows -> rows.any { it.kind == HomeRowKind.MY_LIST } }
            ?.takeWhile { it.kind != HomeRowKind.MY_LIST }.orEmpty().filter { it.metas.isNotEmpty() }
    }
    val railsAfterList = remember(homeRowsFiltered, railsBeforeList) {
        homeRowsFiltered.filter { it.metas.isNotEmpty() && it !in railsBeforeList }
    }
    val kidsViewer = activeProfile?.isKids == true
    fun LazyListScope.metaRows(rows: List<HomeRow>) = rows.forEach { row ->
        item(key = "home_row_${row.deckKey}") {
            RailSectionHeader(title = homeRowTitle(row, kidsViewer))
            MediaPosterRail(
                items = row.metas,
                onItemClick = onOpenDetails,
                // Same paginator as the spatial stage (requestRowPageIfNeeded); not a second copy of the logic.
                onItemFocused = { pendingHero = it; row.requestPageOnFocus(it, onLoadMoreTrending, onLoadSpatialDeck) },
                onItemLongClick = { openQuickMenu(it) }
            )
            Spacer(modifier = Modifier.height(22.dp))
        }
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
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(topNavFocus)
        }
    }

    // Restore focus cleanly to Top Nav when SurprisePickModal dismisses
    var hadSurpriseModal by remember { mutableStateOf(false) }
    LaunchedEffect(surprisePick != null) {
        if (surprisePick != null) {
            hadSurpriseModal = true
        } else if (hadSurpriseModal) {
            hadSurpriseModal = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(topNavFocus)
        }
    }

    // Restore focus cleanly to Top Nav when PosterQuickMenuModal dismisses
    var hadQuickMenu by remember { mutableStateOf(false) }
    LaunchedEffect(quickMenuItem != null) {
        if (quickMenuItem != null) {
            hadQuickMenu = true
        } else if (hadQuickMenu) {
            hadQuickMenu = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(topNavFocus)
        }
    }

    // Restore focus cleanly to Top Nav when AmbientScreensaverOverlay dismisses
    var hadScreensaver by remember { mutableStateOf(false) }
    LaunchedEffect(screensaverActive) {
        wakeGate.onScreensaverActive(screensaverActive)
        if (screensaverActive) {
            hadScreensaver = true
        } else if (hadScreensaver) {
            hadScreensaver = false
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(topNavFocus)
        }
    }

    // 130ms debounced Hero Spotlight on focus change
    val latestOnHeroDebouncedFocus by rememberUpdatedState(onHeroDebouncedFocus)
    LaunchedEffect(Unit) {
        snapshotFlow { pendingHero }.collectAfterQuiet(130L) { target ->
            if (target != null) latestOnHeroDebouncedFocus(target)
        }
    }

    // 800ms dwell speculative read-only warmup on focused Continue Watching card (0 RD writes)
    LaunchedEffect(isSpatialStage) {
        if (isSpatialStage) return@LaunchedEffect
        snapshotFlow { focusedContinueWatchingMeta }.collectLatest { meta ->
            if (meta == null) return@collectLatest
            delay(800L)
            latestOnWarmHomeItem?.invoke(meta)
        }
    }

    // Restore D-pad focus on Home entry (both at top and when returning to a scrolled Home screen)
    LaunchedEffect(isSpatialStage) {
        if (isSpatialStage) return@LaunchedEffect
        val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        val needsSetupNow = !SetupReadiness.isReady(state.credentials)
        com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(
            if (atTop && needsSetupNow) initialFocus else topNavFocus
        )
    }

    val isEmptyCatalog = state.trendingMovies.isEmpty() && state.trendingShows.isEmpty()

    val profileLabel = when {
        activeProfile == null -> stringResource(R.string.profile_default_family)
        activeProfile.isKids -> "${activeProfile.name} · ${stringResource(R.string.profile_kids_badge)}"
        else -> activeProfile.name
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
            .onPreviewKeyEvent { ev ->
                val down = ev.type == KeyEventType.KeyDown
                val ok = ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter
                if (down) lastInteractionMs = System.currentTimeMillis()
                // The key that wakes the screensaver never also clicks what is focused underneath.
                val swallow = wakeGate.swallowsWakeKey(down, screensaverActive, ok || isScreensaverSystemKey(ev.nativeKeyEvent.keyCode))
                if (swallow) screensaverActive = false
                swallow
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
                updateDownloadProgressFlow = updateDownloadProgressFlow,
                topNavFocus = topNavFocus,
                onNavigateSearch = onNavigateSearch,
                onVoiceClick = onVoiceClick,
                onOpenLibrary = onOpenLibrary,
                onNavigateSettings = onNavigateSettings, onFinishSetup = onFinishSetup,
                onNavigateProfiles = onNavigateProfiles,
                onInstallUpdate = onInstallUpdate,
                onRefresh = onRefresh,
                onFocusHero = { pendingHero = it },
                onOpenDetails = onOpenDetails,
                onResumeWatching = onResumeWatching,
                onOpenQuickMenu = openQuickMenu,
                onWarmHomeItem = onWarmHomeItem,
                onSurpriseMe = onSurpriseMe,
                onLoadMoreTrending = onLoadMoreTrending,
                onLoadSpatialDeck = onLoadSpatialDeck,
                onOpenSpatialDeckGrid = onOpenSpatialDeckGrid,
                onSpatialNavStateChanged = onSpatialNavStateChanged
            )
        } else {
        // Isolated Hero Backdrop & Scrims (state.heroMeta changes never recompose the LazyColumn)
        if (!kidsHidesHero(kidsViewer, homeRowsFiltered.isNotEmpty())) HeroBackdropLayer(
            state = state,
            listState = listState,
            canvasColor = canvasColor
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = if (isLeftRail) 68.dp else 0.dp)
        ) {
            FocusPivotScroll(listState) { LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = if (isLeftRail) 18.dp else 89.dp, bottom = 36.dp)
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
                                text = stringResource(R.string.home_update_available, availableUpdate!!.versionName),
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        HomeUpdateBannerActions(
                            updateDownloadProgress = updateDownloadProgress,
                            updateDownloadProgressFlow = updateDownloadProgressFlow,
                            successColor = successColor,
                            onInstallUpdate = onInstallUpdate,
                            onNavigateSettings = onNavigateSettings,
                            onDismissUpdateBanner = onDismissUpdateBanner
                        )
                    }
                }
            }
            if (showRdExpiryBanner) {
                item(key = "rd_expiry_banner") {
                    val info = rdAccountInfo!!
                    val warningText = if (!info.isPremium || info.daysRemaining <= 0) {
                        stringResource(R.string.home_rd_expired)
                    } else {
                        androidx.compose.ui.res.pluralStringResource(R.plurals.home_rd_expires_days, info.daysRemaining, info.daysRemaining)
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
                            label = stringResource(R.string.settings_title),
                            icon = Icons.Rounded.Settings,
                            accentBorder = warnColor.copy(alpha = 0.7f),
                            onClick = onNavigateSettings
                        )
                    }
                }
            }

            // 2. First-Run Setup Card until a debrid is connected (addon links and TMDB are optional: SetupReadiness)
            if (!SetupReadiness.isReady(state.credentials)) {
                item(key = "setup_card") {
                    SetupOnboardingCard(
                        hasRd = state.credentials.hasRdAuth,
                        hasAddon = state.credentials.scraperBaseUrls.isNotEmpty(),
                        onOpenSettings = onFinishSetup,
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
                            text = state.errorMessage ?: stringResource(R.string.home_offline_banner),
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (state.hasNetworkError) {
                            Spacer(modifier = Modifier.width(12.dp))
                            HubGlassPill(
                                label = stringResource(R.string.home_offline_retry),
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
                                text = stringResource(R.string.home_radar_ready_title),
                                color = palette.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            HubBadge(
                                text = stringResource(R.string.home_radar_ready_badge, readyRadarItems.size),
                                tint = successColor.copy(alpha = 0.16f),
                                borderTint = successColor.copy(alpha = 0.45f),
                                textColor = successColor
                            )
                        }
                        focusedRadarItem?.let { activeRadar ->
                            HubGlassPill(
                                label = stringResource(R.string.home_radar_clear),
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
                                posterUrl = item.posterUrl("w500"),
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
                    RailSectionHeader(title = stringResource(if (kidsViewer) R.string.home_row_keep_watching else R.string.home_row_continue_watching))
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
                                tmdbImageUrl(entry.backdropPath, "w780") ?: tmdbImageUrl(entry.posterPath, "w500")
                            }
                            val sub = remember(entry.season, entry.episode, entry.progressPercent) {
                                if (entry.season != null && entry.episode != null) {
                                    context.getString(R.string.home_cw_episode_progress, entry.season!!, entry.episode!!, entry.progressPercent.toInt())
                                } else {
                                    context.getString(R.string.home_cw_percent_watched, entry.progressPercent.toInt())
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
                                badge = newEpBadge ?: if (entry.mediaType.equals("tv", true)) stringResource(R.string.home_badge_tv) else null,
                                badgeTint = if (newEpBadge != null) Color(0xE61F2A12) else Color(0xCC0D1017),
                                badgeBorderTint = if (newEpBadge != null) HubTokens.AccentWarn.copy(alpha = 0.9f) else Color(0x66FFFFFF),
                                badgeTextColor = if (newEpBadge != null) HubTokens.AccentWarn else Color.White,
                                progressFraction = entry.progressPercent / 100f,
                                width = 236.dp,
                                height = 133.dp,
                                maxDecodeWidthPx = CONTINUE_WATCHING_MAX_DECODE_WIDTH_PX,
                                modifier = Modifier.onFocusChanged { focusState ->
                                    if (!focusState.isFocused &&
                                        focusedContinueWatchingMeta?.tmdbId == entryMeta.tmdbId &&
                                        focusedContinueWatchingMeta?.mediaType == entryMeta.mediaType
                                    ) {
                                        focusedContinueWatchingMeta = null
                                    }
                                },
                                onClick = { onResumeWatching(entry) },
                                onLongClick = { openQuickMenu(entryMeta) },
                                onFocused = {
                                    focusedContinueWatchingMeta = entryMeta
                                    pendingHero = entryMeta
                                    if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                                        coroutineScope.launch { listState.animateScrollToItem(0) }
                                    }
                                    prefetchBackdrop(
                                        context,
                                        tmdbImageUrl(filteredContinueWatching.getOrNull(index + 1)?.backdropPath, "w1280")
                                    )
                                    prefetchBackdrop(
                                        context,
                                        tmdbImageUrl(filteredContinueWatching.getOrNull(index - 1)?.backdropPath, "w1280")
                                    )
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 5b. Builder rails that rank above My List (new episodes, pick up again, because you watched)
            metaRows(railsBeforeList)

            // 6. My List Rail when non-empty (zero-dig access right below Continue Watching)
            if (filteredWatchlist.isNotEmpty()) {
                item(key = "my_list") {
                    RailSectionHeader(
                        title = stringResource(R.string.home_row_my_list),
                        trailing = if (!hasUsedLongPress) {
                            stringResource(R.string.home_list_saved_hint, filteredWatchlist.size)
                        } else {
                            stringResource(R.string.home_list_saved, filteredWatchlist.size)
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
                                posterUrl = item.posterUrl("w500"),
                                badge = newEpBadge ?: if (item.mediaType.equals("tv", true)) stringResource(R.string.home_badge_tv) else null,
                                badgeTint = if (newEpBadge != null) Color(0xE61F2A12) else Color(0xCC0D1017),
                                badgeBorderTint = if (newEpBadge != null) HubTokens.AccentWarn.copy(alpha = 0.9f) else Color(0x66FFFFFF),
                                badgeTextColor = if (newEpBadge != null) HubTokens.AccentWarn else Color.White,
                                onClick = { onOpenDetails(meta) },
                                onLongClick = { openQuickMenu(meta) },
                                onFocused = {
                                    pendingHero = meta
                                    val nextWl = filteredWatchlist.getOrNull(index + 1)
                                    val prevWl = filteredWatchlist.getOrNull(index - 1)
                                    val nextBackdrop = nextWl?.let { w -> trendingById[w.tmdbId]?.backdropUrl("w1280") }
                                    val prevBackdrop = prevWl?.let { w -> trendingById[w.tmdbId]?.backdropUrl("w1280") }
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
                        stringResource(R.string.home_dna_heading_named, it)
                    } ?: stringResource(R.string.home_dna_heading)
                    RailSectionHeader(
                        title = dnaHeading,
                        trailing = stringResource(R.string.home_dna_tag)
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

            // 8. Remaining builder rails: trending, genres, Arabic, because-you-watched ... (same order as the spatial decks)
            metaRows(railsAfterList)
            emptyHomeItem(emptyHomeState(kidsViewer, homeRowsFiltered.isNotEmpty(), state.isLoadingHome))

            // Quiet discoverability footer hint for TV remote long-press (auto-hides once learned)
            if (!hasUsedLongPress) {
                item(key = "long_press_hint_footer") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp, bottom = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        HubLongPressHint()
                    }
                }
            }
            } }

            // Pinned & Isolated Hero Spotlight (melts away on scroll; zero top-edge slicing or rail recomposition)
            if (!kidsHidesHero(kidsViewer, homeRowsFiltered.isNotEmpty())) PinnedHeroOverlay(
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
                        .padding(top = tvSafeVertical(14.dp), start = tvSafeHorizontal(24.dp), end = tvSafeHorizontal(24.dp)),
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
                            label = stringResource(R.string.home_nav_home),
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
                            modifier = Modifier.focusRequester(topNavFocus).reach("home")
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
                            label = stringResource(R.string.home_top_library),
                            borderless = true,
                            horizontalPadding = 14.dp,
                            verticalPadding = 7.dp,
                            onClick = onOpenLibrary, modifier = Modifier.reach("library")
                        )
                        HubGlassPill(
                            label = stringResource(R.string.home_top_search),
                            icon = Icons.Rounded.Search,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp,
                            onClick = onNavigateSearch, modifier = Modifier.reach("search")
                        )
                        HubGlassPill(
                            label = stringResource(R.string.home_nav_mic),
                            icon = Icons.Rounded.Mic,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp,
                            onClick = onVoiceClick, modifier = Modifier.reach("voice")
                        )
                        HubGlassPill(
                            label = stringResource(R.string.settings_title),
                            icon = Icons.Rounded.Settings,
                            borderless = true,
                            horizontalPadding = 12.dp,
                            verticalPadding = 7.dp,
                            onClick = onNavigateSettings, modifier = Modifier.reach("settings")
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
                            onClick = onNavigateProfiles, modifier = Modifier.widthIn(max = 220.dp).reach("profile")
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
                onMoreLikeThis = onMoreLikeThis?.let { handler ->
                    {
                        handler(activeMeta)
                        quickMenuItem = null
                    }
                },
                onDismiss = { quickMenuItem = null }
            )
        }

        // 4K Ambient Cinema Screensaver (2 min idle on Home)
        if (screensaverActive && screensaverItems.isNotEmpty()) {
            AmbientScreensaverOverlay(
                items = screensaverItems,
                // Above the top-nav bar (zIndex 3f) and the Spatial stage chrome so neither bleeds through.
                modifier = Modifier.zIndex(10f),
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
        com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(playNowFocus)
    }
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val backdropRequest = rememberOptimizedImageRequest(
        context = context,
        url = pick.backdropUrl("w1280") ?: pick.posterUrl("w500"),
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
                        text = stringResource(R.string.home_surprise_badge),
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
                    HubBadge(text = stringResource(if (pick.isTv) R.string.home_type_series else R.string.home_type_movie).uppercase())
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
                        label = stringResource(R.string.player_play_now),
                        icon = Icons.Rounded.PlayArrow,
                        selected = true,
                        accentBorder = palette.focusFill.copy(alpha = 0.85f),
                        onClick = onPlayNow,
                        modifier = Modifier.focusRequester(playNowFocus)
                    )
                    HubGlassPill(
                        label = stringResource(R.string.home_surprise_next),
                        icon = Icons.Rounded.Shuffle,
                        onClick = onNextPick
                    )
                    HubGlassPill(
                        label = stringResource(R.string.home_details),
                        icon = Icons.Rounded.Info,
                        onClick = onDetails
                    )
                    HubGlassPill(
                        label = stringResource(R.string.sheet_close),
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
        animationSpec = HubMotion.spec(),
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
                        startToEndGradient(androidx.compose.ui.platform.LocalLayoutDirection.current,
                            0f to canvasColor.copy(alpha = 0.96f),
                            0.68f to canvasColor.copy(alpha = 0.88f),
                            1f to Color.Transparent
                        )
                    } else {
                        startToEndGradient(androidx.compose.ui.platform.LocalLayoutDirection.current,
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
                label = stringResource(R.string.home_top_search),
                selected = false,
                expanded = railExpanded,
                onClick = onSearch, modifier = Modifier.reach("search")
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Mic,
                label = stringResource(R.string.home_top_voice),
                selected = false,
                expanded = railExpanded,
                onClick = onVoice, modifier = Modifier.reach("voice")
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Home,
                label = stringResource(R.string.home_nav_home),
                selected = activeMediaType == "all",
                expanded = railExpanded,
                onClick = onHome,
                modifier = Modifier.focusRequester(homeFocusRequester)
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Movie,
                label = stringResource(R.string.home_nav_movies),
                selected = activeMediaType == "movie",
                expanded = railExpanded,
                onClick = onMovies
            )
            HomeRailNavItem(
                icon = Icons.Rounded.Tv,
                label = stringResource(R.string.home_nav_tv_shows),
                selected = activeMediaType == "tv",
                expanded = railExpanded,
                onClick = onTv
            )
            HomeRailNavItem(
                icon = Icons.Rounded.VideoLibrary,
                label = stringResource(R.string.home_top_library),
                selected = false,
                expanded = railExpanded,
                onClick = onLibrary, modifier = Modifier.reach("library")
            )

            Spacer(modifier = Modifier.weight(1f))

            HomeRailNavItem(
                icon = Icons.Rounded.Settings,
                label = stringResource(R.string.settings_title),
                selected = false,
                expanded = railExpanded,
                onClick = onSettings, modifier = Modifier.reach("settings")
            )
            HomeRailNavItem(
                icon = if (isKidsProfile) Icons.Rounded.ChildCare else Icons.Rounded.Person,
                label = profileLabel,
                selected = false,
                expanded = railExpanded,
                onClick = onProfiles, modifier = Modifier.reach("profile")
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
    val heroBackdropUrl = hero?.backdropUrl("w1280")
    val context = LocalContext.current

    // Full-bleed Hero Backdrop (top ~60% with TopCenter framing + draw-phase scroll parallax)
    Crossfade(
        targetState = heroBackdropUrl,
        animationSpec = HubMotion.spec(),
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
        // Start-to-end 5-stop cubic vignette anchored to palette.canvas for title legibility
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.64f)
                .align(Alignment.TopCenter)
                .background(
                    startToEndGradient(androidx.compose.ui.platform.LocalLayoutDirection.current,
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
    val typeTag = stringResource(if (meta.isTv) R.string.home_type_series else R.string.home_type_movie)
    val rt = runtimeLabel(meta.runtimeMin)
    val metaLine = remember(meta.year, meta.rating, typeTag, rt, meta.genres) {
        buildList {
            meta.year?.let { add(it.toString()) }
            if (meta.rating > 0.1) add(String.format(Locale.US, "★ %.1f", meta.rating))
            add(typeTag)
            rt?.let { add(it) }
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
            logoUrl = null, reserveSlot = false, // text title: one start edge (stacked logo art has baked-in per-line alignment)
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
    val completedCount = if (hasRd) 1 else 0 // Real-Debrid is the only required step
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
                    text = stringResource(R.string.setup_card_title),
                    color = palette.textPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.setup_card_body),
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            }
            HubBadge(
                text = stringResource(R.string.home_setup_progress, completedCount),
                tint = badgeAccent.copy(alpha = 0.16f),
                borderTint = badgeAccent.copy(alpha = 0.45f),
                textColor = badgeAccent
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SetupStepRow(
                stepNumber = 1,
                title = stringResource(R.string.setup_card_rd_title),
                detail = stringResource(R.string.setup_card_rd_detail),
                completed = hasRd
            )
            SetupStepRow(
                stepNumber = 2,
                title = stringResource(R.string.setup_card_sources_title),
                detail = stringResource(R.string.setup_card_sources_detail),
                completed = hasAddon,
                optional = true
            )
        }

        Spacer(modifier = Modifier.height(2.dp))
        HubGlassPill(
            label = stringResource(R.string.setup_card_open),
            icon = Icons.Rounded.QrCode2,
            selected = true,
            onClick = onOpenSettings,
            modifier = Modifier.focusRequester(ctaFocusRequester).reach("finish_setup")
        )

        Text(
            text = stringResource(R.string.home_legal_disclaimer),
            color = palette.textMuted,
            fontSize = 11.sp,
            lineHeight = scaledLineHeight(11, 16),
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
                    contentDescription = stringResource(R.string.phone_done),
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
                posterUrl = item.posterUrl("w500"),
                badge = if (item.isTv) stringResource(R.string.home_badge_tv) else null,
                onClick = { onItemClick(item) },
                onLongClick = onItemLongClick?.let { cb -> { cb(item) } },
                onFocused = {
                    onItemFocused(item)
                    prefetchBackdrop(context, items.getOrNull(index + 1)?.backdropUrl("w1280"))
                    prefetchBackdrop(context, items.getOrNull(index - 1)?.backdropUrl("w1280"))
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

/**
 * Isolated leaf composable for APK download progress in the Home update banner so
 * download progress ticks never recompose [HubHomeScreen] or its [LazyColumn].
 */
@Composable
private fun HomeUpdateBannerActions(
    updateDownloadProgress: Int?,
    updateDownloadProgressFlow: StateFlow<Int?>?,
    successColor: Color,
    onInstallUpdate: (() -> Unit)?,
    onNavigateSettings: () -> Unit,
    onDismissUpdateBanner: () -> Unit
) {
    val progress = if (updateDownloadProgressFlow != null) {
        updateDownloadProgressFlow.collectAsState().value
    } else {
        updateDownloadProgress
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val isDownloading = progress != null
        HubGlassPill(
            label = if (isDownloading) {
                stringResource(R.string.home_update_downloading, progress ?: 0)
            } else {
                stringResource(R.string.home_update_now)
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
                label = stringResource(R.string.home_update_dismiss),
                icon = Icons.Rounded.Close,
                onClick = onDismissUpdateBanner
            )
        }
    }
}
