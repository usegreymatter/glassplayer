package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.QualityRadarItem
import com.glassplayer.tv.hub.data.RdAccountInfo
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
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
    tasteDnaTitle: String? = null,
    tasteDnaItems: List<MediaItemMeta> = emptyList(),
    listState: LazyListState = rememberLazyListState(),
    onNavigateSearch: () -> Unit,
    onNavigateCloud: () -> Unit = {},
    onNavigateSettings: () -> Unit,
    onNavigateProfiles: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onDismissUpdateBanner: () -> Unit = {},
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
    val canvasColor = hubCanvasColor(themeMode)
    var pendingHero by remember { mutableStateOf<MediaItemMeta?>(null) }
    var quickMenuItem by remember { mutableStateOf<MediaItemMeta?>(null) }
    var focusedContinueEntry by remember(state.continueWatching) {
        mutableStateOf(state.continueWatching.firstOrNull())
    }
    val readyRadarItems = remember(radarItems) { radarItems.filter { it.isReady } }
    var focusedRadarItem by remember(readyRadarItems) {
        mutableStateOf(readyRadarItems.firstOrNull())
    }
    val initialFocus = remember { FocusRequester() }
    val topNavFocus = remember { FocusRequester() }
    val surprisePillFocus = remember { FocusRequester() }
    val coroutineScope = rememberCoroutineScope()

    // Standard TV couch ergonomics: Back when scrolled scrolls smoothly to top & focuses Top Bar
    BackHandler(enabled = surprisePick == null && quickMenuItem == null && listState.firstVisibleItemIndex > 0) {
        coroutineScope.launch {
            listState.animateScrollToItem(0)
            runCatching { topNavFocus.requestFocus() }
        }
    }

    // Restore focus cleanly to Surprise Me pill when SurprisePickModal dismisses
    var hadSurpriseModal by remember { mutableStateOf(false) }
    LaunchedEffect(surprisePick != null) {
        if (surprisePick != null) {
            hadSurpriseModal = true
        } else if (hadSurpriseModal) {
            hadSurpriseModal = false
            runCatching { surprisePillFocus.requestFocus() }
        }
    }

    // 350ms debounced Hero Spotlight on focus change
    LaunchedEffect(pendingHero) {
        val target = pendingHero ?: return@LaunchedEffect
        delay(350)
        onHeroDebouncedFocus(target)
    }

    // Only auto-focus top element on fresh Home entry at scroll position 0 (preserves scroll/focus on Back from Detail)
    LaunchedEffect(Unit) {
        if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
            val needsSetupNow = !state.credentials.hasTmdbKey || !state.credentials.hasRdAuth
            runCatching {
                if (needsSetupNow) initialFocus.requestFocus() else topNavFocus.requestFocus()
            }
        }
    }

    val showMoviesRail = state.providerMediaType != "tv"
    val showShowsRail = state.providerMediaType != "movie"

    val hero = when {
        state.providerMediaType == "tv" ->
            state.heroMeta?.takeIf { it.isTv }
                ?: state.providerPicks.firstOrNull()
                ?: state.trendingShows.firstOrNull()
                ?: state.trendingMovies.firstOrNull()
        state.providerMediaType == "movie" ->
            state.heroMeta?.takeIf { !it.isTv }
                ?: state.providerPicks.firstOrNull()
                ?: state.trendingMovies.firstOrNull()
                ?: state.trendingShows.firstOrNull()
        else ->
            state.heroMeta
                ?: state.providerPicks.firstOrNull()
                ?: state.trendingMovies.firstOrNull()
                ?: state.trendingShows.firstOrNull()
    }

    val isEmptyCatalog = state.trendingMovies.isEmpty() && state.trendingShows.isEmpty()

    val context = LocalContext.current
    val heroBackdropRequest = rememberOptimizedImageRequest(
        context = context,
        url = hero?.backdropUrl("w1280"),
        widthDp = 960.dp,
        heightDp = 380.dp,
        highQuality = true
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
    ) {
        // Full-bleed Hero Backdrop (top ~62% with smooth theme-matched scrims)
        if (hero != null && heroBackdropRequest != null) {
            AsyncImage(
                model = heroBackdropRequest,
                contentDescription = hero.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.62f)
                    .align(Alignment.TopCenter)
            )
            // Left-to-right scrim for title legibility
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.64f)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.horizontalGradient(
                            0.0f to canvasColor.copy(alpha = 0.94f),
                            0.45f to canvasColor.copy(alpha = 0.68f),
                            1.0f to Color.Transparent
                        )
                    )
            )
            // Bottom-up scrim blending hero into the poster rails
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.64f)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color.Black.copy(alpha = 0.45f),
                            0.55f to Color.Transparent,
                            0.85f to canvasColor.copy(alpha = 0.88f),
                            1.0f to canvasColor
                        )
                    )
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Fixed Ultra-Minimalist Top Navigation Bar (5 crisp pills: Home, Library, Search | Settings, Profile)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0.0f to canvasColor.copy(alpha = 0.92f),
                            0.72f to canvasColor.copy(alpha = 0.62f),
                            1.0f to Color.Transparent
                        )
                    )
                    .padding(horizontal = 36.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "GlassPlayer",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(end = 6.dp)
                    )
                    HubGlassPill(
                        label = "Home",
                        icon = Icons.Rounded.Home,
                        selected = true,
                        horizontalPadding = 12.dp,
                        verticalPadding = 8.dp,
                        onClick = onRefresh,
                        modifier = Modifier.focusRequester(topNavFocus)
                    )
                    HubGlassPill(
                        label = "Library",
                        icon = Icons.Rounded.VideoLibrary,
                        horizontalPadding = 12.dp,
                        verticalPadding = 8.dp,
                        onClick = onOpenLibrary
                    )
                    HubGlassPill(
                        label = "Search",
                        icon = Icons.Rounded.Search,
                        horizontalPadding = 12.dp,
                        verticalPadding = 8.dp,
                        onClick = onNavigateSearch
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubGlassPill(
                        label = "Settings",
                        icon = Icons.Rounded.Settings,
                        horizontalPadding = 12.dp,
                        verticalPadding = 8.dp,
                        onClick = onNavigateSettings
                    )
                    val profileLabel = when {
                        activeProfile == null -> "Main"
                        activeProfile.isKids -> "${activeProfile.name} · Kids"
                        else -> activeProfile.name
                    }
                    HubGlassPill(
                        label = profileLabel,
                        icon = if (activeProfile?.isKids == true) Icons.Rounded.ChildCare else Icons.Rounded.Person,
                        accentBorder = activeProfile?.let { Color(it.avatarColorHex).copy(alpha = 0.75f) },
                        horizontalPadding = 12.dp,
                        verticalPadding = 8.dp,
                        onClick = onNavigateProfiles
                    )
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 44.dp)
            ) {

            // 1b. Subtle Dismissible Update Available Pill + RD Expiry Amber Banner
            val showUpdateBanner = availableUpdate != null && !updateDismissed
            val showRdExpiryBanner = rdAccountInfo != null && (!rdAccountInfo.isPremium || rdAccountInfo.daysRemaining <= 5)
            if (showUpdateBanner) {
                item(key = "update_available_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 48.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xCC111D2B))
                            .border(1.dp, HubTokens.AccentSuccess.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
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
                                tint = HubTokens.AccentSuccess,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Update Available: v${availableUpdate!!.versionName}",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HubGlassPill(
                                label = "Install in Settings",
                                icon = Icons.Rounded.Download,
                                accentBorder = HubTokens.AccentSuccess.copy(alpha = 0.7f),
                                onClick = onNavigateSettings
                            )
                            HubGlassPill(
                                label = "Dismiss",
                                icon = Icons.Rounded.Close,
                                onClick = onDismissUpdateBanner
                            )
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
                            .padding(horizontal = 48.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xCC261D0D))
                            .border(1.dp, HubTokens.AccentWarn.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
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
                                tint = HubTokens.AccentWarn,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = warningText,
                                color = HubTokens.AccentWarn,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        HubGlassPill(
                            label = "Settings",
                            icon = Icons.Rounded.Settings,
                            accentBorder = HubTokens.AccentWarn.copy(alpha = 0.7f),
                            onClick = onNavigateSettings
                        )
                    }
                }
            }

            // 2. First-Run 3-Step Setup Card whenever TMDB or Real-Debrid isn't set up yet
            val needsSetup = !state.credentials.hasTmdbKey || !state.credentials.hasRdAuth
            if (needsSetup) {
                item(key = "setup_card") {
                    SetupOnboardingCard(
                        hasRd = state.credentials.hasRdAuth,
                        hasTmdb = state.credentials.hasTmdbKey,
                        hasOptionalVoiceOrSubs = state.credentials.hasOpenAiKey || state.credentials.hasSubdlKey,
                        onOpenSettings = onNavigateSettings,
                        ctaFocusRequester = initialFocus
                    )
                }
            }

            // 2b. Hero Spotlight (when TMDB catalog is available)
            if (state.credentials.hasTmdbKey) {
                item(key = "hero") {
                    if (hero != null) {
                        HeroSpotlightSection(
                            meta = hero,
                            onPlay = { onSmartPlay(hero) },
                            onDetails = { onOpenDetails(hero) }
                        )
                    } else if (state.isLoadingHome) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(220.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                        }
                    }
                }
            }

            // 3. Inline Movies/TV Toggle + Streaming Provider Filter Strip (single compact row)
            if (state.credentials.hasTmdbKey) {
                item(key = "provider_strip") {
                    LazyRow(
                        modifier = Modifier.padding(top = 10.dp, bottom = 18.dp),
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item(key = "toggle_all_media") {
                            HubGlassPill(
                                label = "All",
                                selected = state.providerMediaType == "all",
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                onClick = {
                                    pendingHero = null
                                    onSelectProviderMediaType("all")
                                }
                            )
                        }
                        item(key = "toggle_movie") {
                            HubGlassPill(
                                label = "Movies",
                                selected = state.providerMediaType == "movie",
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                onClick = {
                                    pendingHero = null
                                    onSelectProviderMediaType("movie")
                                }
                            )
                        }
                        item(key = "toggle_tv") {
                            HubGlassPill(
                                label = "TV",
                                selected = state.providerMediaType == "tv",
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                onClick = {
                                    pendingHero = null
                                    onSelectProviderMediaType("tv")
                                }
                            )
                        }
                        item(key = "provider_divider") {
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .width(1.dp)
                                    .height(22.dp)
                                    .background(HubTokens.GlassBorder)
                            )
                        }
                        items(StreamingProvider.selectableProviders, key = { it.name }) { provider ->
                            HubGlassPill(
                                label = provider.displayName,
                                selected = state.selectedProvider == provider,
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                onClick = { onSelectProvider(provider) }
                            )
                        }
                        if (state.selectedProvider != StreamingProvider.ALL && state.providerPicks.isNotEmpty()) {
                            item(key = "browse_all_provider") {
                                HubGlassPill(
                                    label = "Browse All ${state.selectedProvider.displayName}",
                                    icon = Icons.Rounded.GridView,
                                    horizontalPadding = 14.dp,
                                    verticalPadding = 8.dp,
                                    onClick = { onOpenProviderGrid(state.selectedProvider) }
                                )
                            }
                        }
                        item(key = "surprise_divider") {
                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .width(1.dp)
                                    .height(22.dp)
                                    .background(HubTokens.GlassBorder)
                            )
                        }
                        item(key = "surprise_me") {
                            HubGlassPill(
                                label = "Surprise",
                                icon = Icons.Rounded.Shuffle,
                                accentBorder = HubTokens.AccentWarn.copy(alpha = 0.55f),
                                horizontalPadding = 14.dp,
                                verticalPadding = 8.dp,
                                onClick = onSurpriseMe,
                                modifier = Modifier.focusRequester(surprisePillFocus)
                            )
                        }
                    }
                }
            }

            // 4. Error / Offline Banner with clean Retry pill when network failed
            if (!state.errorMessage.isNullOrBlank() || (state.hasNetworkError && isEmptyCatalog)) {
                item(key = "home_error") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 48.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (state.isOfflineCache) Color(0xCC181E2B) else Color(0xCC241216))
                            .border(
                                1.dp,
                                if (state.isOfflineCache) HubTokens.AccentWarn.copy(alpha = 0.55f)
                                else HubTokens.AccentDanger.copy(alpha = 0.6f),
                                RoundedCornerShape(14.dp)
                            )
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = state.errorMessage ?: "Unable to reach TMDB. Check your connection.",
                            color = Color.White,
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
                            .padding(horizontal = 48.dp, vertical = 8.dp),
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
                                tint = HubTokens.AccentSuccess,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Quality Radar · Now Available!",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            HubBadge(
                                text = "${readyRadarItems.size} READY",
                                tint = Color(0x337CE8A8),
                                borderTint = Color(0x777CE8A8),
                                textColor = HubTokens.AccentSuccess
                            )
                        }
                        focusedRadarItem?.let { activeRadar ->
                            HubGlassPill(
                                label = "Clear Radar",
                                icon = Icons.Rounded.Close,
                                accentBorder = HubTokens.AccentDanger.copy(alpha = 0.45f),
                                onClick = { onRemoveRadarItem(activeRadar.tmdbId, activeRadar.mediaType) }
                            )
                        }
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        items(readyRadarItems, key = { "radar_${it.mediaType}_${it.tmdbId}" }) { item ->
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
                                onLongClick = { quickMenuItem = meta },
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

            // 5. Continue Watching Rail (with progress bars + quick Details / Dismiss actions)
            if (state.continueWatching.isNotEmpty()) {
                item(key = "continue_watching") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 48.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Continue Watching",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        focusedContinueEntry?.let { activeEntry ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HubGlassPill(
                                    label = "Details",
                                    icon = Icons.Rounded.Info,
                                    onClick = {
                                        onOpenDetails(
                                            MediaItemMeta(
                                                tmdbId = activeEntry.tmdbId,
                                                imdbId = activeEntry.imdbId,
                                                mediaType = activeEntry.mediaType,
                                                title = activeEntry.title,
                                                posterPath = activeEntry.posterPath,
                                                backdropPath = activeEntry.backdropPath
                                            )
                                        )
                                    }
                                )
                                HubGlassPill(
                                    label = "Dismiss",
                                    icon = Icons.Rounded.Close,
                                    accentBorder = HubTokens.AccentDanger.copy(alpha = 0.45f),
                                    onClick = { onDismissContinueWatching(activeEntry) }
                                )
                            }
                        }
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        items(state.continueWatching, key = { it.storageKey }) { entry ->
                            val posterUrl = remember(entry.posterPath) {
                                com.glassplayer.tv.hub.data.tmdbImageUrl(entry.posterPath, "w342")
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
                                posterUrl = posterUrl,
                                badge = newEpBadge ?: if (entry.mediaType.equals("tv", true)) "TV" else null,
                                badgeTint = if (newEpBadge != null) Color(0xE61F2A12) else Color(0xCC0D1017),
                                badgeBorderTint = if (newEpBadge != null) HubTokens.AccentWarn.copy(alpha = 0.9f) else Color(0x66FFFFFF),
                                badgeTextColor = if (newEpBadge != null) HubTokens.AccentWarn else Color.White,
                                progressFraction = entry.progressPercent / 100f,
                                onClick = { onResumeWatching(entry) },
                                onLongClick = { quickMenuItem = entryMeta },
                                onFocused = {
                                    focusedContinueEntry = entry
                                    pendingHero = entryMeta
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 6. My List (Watchlist) Rail when non-empty
            if (watchlist.isNotEmpty()) {
                item(key = "my_list") {
                    RailSectionHeader(
                        title = "My List",
                        trailing = "${watchlist.size} saved"
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        items(watchlist, key = { "${it.mediaType}_${it.tmdbId}" }) { item ->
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
                                onLongClick = { quickMenuItem = meta },
                                onFocused = { pendingHero = meta }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 7. Provider Picks Rail (when a specific provider is selected)
            if (state.credentials.hasTmdbKey && state.selectedProvider != StreamingProvider.ALL) {
                val typeLabel = when (state.providerMediaType) {
                    "tv" -> "TV Shows"
                    "movie" -> "Movies"
                    else -> "Top Picks"
                }
                val emptyNoun = when (state.providerMediaType) {
                    "tv" -> "TV Shows"
                    "movie" -> "Movies"
                    else -> "titles"
                }
                item(key = "provider_picks") {
                    RailSectionHeader(
                        title = "${state.selectedProvider.displayName} $typeLabel",
                        trailing = if (state.isLoadingProvider) "Loading..." else null
                    )
                    if (state.providerPicks.isEmpty() && !state.isLoadingProvider) {
                        Text(
                            text = "No $emptyNoun found for ${state.selectedProvider.displayName} in region ${state.credentials.watchRegion}.",
                            color = HubTokens.TextMuted,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 48.dp, vertical = 8.dp)
                        )
                    } else {
                        MediaPosterRail(
                            items = state.providerPicks,
                            onItemClick = onOpenDetails,
                            onItemFocused = { pendingHero = it },
                            onItemLongClick = { quickMenuItem = it },
                            isLoadingMore = state.isLoadingMoreProvider,
                            hasMore = state.providerHasMore,
                            onLoadMore = onLoadMoreProviderPicks
                        )
                    }
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 7b. Private "Taste DNA" Recommendations ("For You Tonight")
            if (tasteDnaItems.isNotEmpty()) {
                item(key = "taste_dna_rail") {
                    val dnaHeading = tasteDnaTitle?.takeIf { it.isNotBlank() }?.let {
                        "For You Tonight · $it"
                    } ?: "For You Tonight"
                    RailSectionHeader(
                        title = dnaHeading,
                        trailing = "Taste DNA"
                    )
                    MediaPosterRail(
                        items = tasteDnaItems,
                        onItemClick = onOpenDetails,
                        onItemFocused = { pendingHero = it },
                        onItemLongClick = { quickMenuItem = it }
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                }
            }

            // 8. Trending Movies Rail
            if (showMoviesRail && state.trendingMovies.isNotEmpty()) {
                item(key = "trending_movies") {
                    RailSectionHeader(title = "Trending Movies")
                    MediaPosterRail(
                        items = state.trendingMovies,
                        onItemClick = onOpenDetails,
                        onItemFocused = { pendingHero = it },
                        onItemLongClick = { quickMenuItem = it }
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
                        onItemFocused = { pendingHero = it },
                        onItemLongClick = { quickMenuItem = it }
                    )
                }
            }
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
                onDismiss = { quickMenuItem = null }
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
    val playNowFocus = remember { FocusRequester() }
    LaunchedEffect(pick.tmdbId) {
        runCatching { playNowFocus.requestFocus() }
    }
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val backdropRequest = rememberOptimizedImageRequest(
        context = context,
        url = pick.backdropUrl("w1280") ?: pick.posterUrl("w342"),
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
                .background(Color(0xF210141E))
                .border(1.5.dp, Color(0x88FFFFFF), RoundedCornerShape(22.dp))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(HubTokens.BgSurface)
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
                                0.0f to Color.Black.copy(alpha = 0.35f),
                                0.55f to Color.Transparent,
                                1.0f to Color(0xF210141E)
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
                        tint = Color(0xD91F2414),
                        borderTint = HubTokens.AccentWarn.copy(alpha = 0.8f),
                        textColor = HubTokens.AccentWarn
                    )
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 26.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = pick.title,
                    color = Color.White,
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
                            tint = Color(0x33FFCF7D),
                            borderTint = Color(0x66FFCF7D),
                            textColor = HubTokens.AccentWarn
                        )
                    }
                    HubBadge(text = if (pick.isTv) "TV SERIES" else "MOVIE")
                    pick.genres.take(2).forEach { g -> HubBadge(text = g) }
                }

                if (pick.overview.isNotBlank()) {
                    Text(
                        text = pick.overview,
                        color = HubTokens.TextSecondary,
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
                        accentBorder = Color(0xDDFFFFFF),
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
private fun HeroSpotlightSection(
    meta: MediaItemMeta,
    onPlay: () -> Unit,
    onDetails: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 48.dp, vertical = 20.dp)
            .widthIn(max = 640.dp)
    ) {
        Text(
            text = meta.title,
            color = Color.White,
            fontSize = 36.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 40.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            meta.year?.let { HubBadge(text = it.toString()) }
            if (meta.rating > 0.1) {
                HubBadge(
                    text = String.format(Locale.US, "★ %.1f", meta.rating),
                    tint = Color(0x33FFCF7D),
                    borderTint = Color(0x66FFCF7D),
                    textColor = HubTokens.AccentWarn
                )
            }
            HubBadge(text = if (meta.isTv) "TV SERIES" else "MOVIE")
            val rt = formatRuntimeMinutes(meta.runtimeMin)
            if (rt.isNotBlank()) HubBadge(text = rt)
            meta.genres.take(2).forEach { genre -> HubBadge(text = genre) }
        }
        if (meta.overview.isNotBlank()) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = meta.overview,
                color = HubTokens.TextSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(0.62f)
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            HubGlassPill(
                label = "Play",
                icon = Icons.Rounded.PlayArrow,
                selected = true,
                accentBorder = Color(0xCCFFFFFF),
                onClick = onPlay
            )
            HubGlassPill(
                label = "Details",
                icon = Icons.Rounded.Info,
                onClick = onDetails
            )
        }
    }
}

@Composable
private fun SetupOnboardingCard(
    hasRd: Boolean,
    hasTmdb: Boolean,
    hasOptionalVoiceOrSubs: Boolean,
    onOpenSettings: () -> Unit,
    ctaFocusRequester: FocusRequester
) {
    val completedCount = (if (hasRd) 1 else 0) + (if (hasTmdb) 1 else 0) + (if (hasOptionalVoiceOrSubs) 1 else 0)
    Column(
        modifier = Modifier
            .padding(horizontal = 48.dp, vertical = 14.dp)
            .fillMaxWidth(0.78f)
            .clip(RoundedCornerShape(22.dp))
            .background(HubTokens.GlassFill)
            .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(22.dp))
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
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Scan a single QR code from your phone in Settings — zero remote typing.",
                    color = HubTokens.TextSecondary,
                    fontSize = 13.sp
                )
            }
            HubBadge(
                text = "$completedCount/3 complete",
                tint = if (completedCount >= 2) Color(0x337CE8A8) else Color(0x33FFCF7D),
                borderTint = if (completedCount >= 2) Color(0x667CE8A8) else Color(0x66FFCF7D),
                textColor = if (completedCount >= 2) HubTokens.AccentSuccess else HubTokens.AccentWarn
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
                title = "Add TMDB Key & Addon URL via QR",
                detail = "Posters, catalogs & optional Addon URL in Phone LAN Config",
                completed = hasTmdb
            )
            SetupStepRow(
                stepNumber = 3,
                title = "Optional Voice AI & Subtitles",
                detail = "OpenAI Voice Search, Scene Jump & SubDL auto-subs",
                completed = hasOptionalVoiceOrSubs,
                optional = true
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
            color = HubTokens.TextMuted,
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
                        completed -> Color(0x337CE8A8)
                        optional -> Color(0x22FFFFFF)
                        else -> Color(0x33FFCF7D)
                    }
                )
                .border(
                    1.dp,
                    when {
                        completed -> HubTokens.AccentSuccess.copy(alpha = 0.7f)
                        optional -> HubTokens.GlassBorder
                        else -> HubTokens.AccentWarn.copy(alpha = 0.7f)
                    },
                    RoundedCornerShape(999.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (completed) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Done",
                    tint = HubTokens.AccentSuccess,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                Text(
                    text = stepNumber.toString(),
                    color = if (optional) HubTokens.TextSecondary else HubTokens.AccentWarn,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        Column {
            Text(
                text = title,
                color = if (completed) HubTokens.AccentSuccess else Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = detail,
                color = HubTokens.TextMuted,
                fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun RailSectionHeader(title: String, trailing: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 48.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!trailing.isNullOrBlank()) {
            Text(text = trailing, color = HubTokens.TextMuted, fontSize = 13.sp)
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

    LazyRow(
        state = rowState,
        contentPadding = PaddingValues(horizontal = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.Top
    ) {
        items(items, key = { "${it.mediaType}_${it.tmdbId}" }) { item ->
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
                onFocused = { onItemFocused(item) }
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
                        color = HubTokens.TextSecondary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
