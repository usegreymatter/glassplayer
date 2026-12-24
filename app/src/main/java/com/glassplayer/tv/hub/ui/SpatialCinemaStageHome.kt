package com.glassplayer.tv.hub.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.AppUpdateInfo
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.SetupReadiness
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.focus.FocusIntentOwner
import com.glassplayer.tv.hub.focus.HomeEntryFocusPolicy
import com.glassplayer.tv.hub.focus.HomeFocusPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

internal enum class SpatialDeckKind(
    val label: String,
    val deckKey: String,
    val isLazyRemote: Boolean = false
) {
    CONTINUE_WATCHING("Continue Watching", "continue_watching"),
    MY_LIBRARY("My Library", "my_library"),
    FOR_YOU("For You", "for_you", isLazyRemote = true),
    TRENDING_MOVIES("Trending Movies", "trending_movies"),
    TRENDING_SHOWS("Trending Shows", "trending_shows"),
    NEW_EPISODES("New episodes", "new_episodes"), ARABIC_PICKS("Arabic picks", "arabic_picks"),
    BYW_1("Because you watched", "byw_1"), BYW_2("Because you watched", "byw_2"),
    BYW_3("Because you watched", "byw_3"), BYW_4("Because you watched", "byw_4"),
    GENRE_ACTION("Action", "genre_28", isLazyRemote = true), GENRE_SCIFI("Sci-Fi", "genre_878", isLazyRemote = true),
    GENRE_COMEDY("Comedy", "genre_35", isLazyRemote = true), GENRE_THRILLER("Thriller", "genre_53", isLazyRemote = true),
    GENRE_HORROR("Horror", "genre_27", isLazyRemote = true),
    GENRE_DRAMA("Drama", "genre_18", isLazyRemote = true),
    GENRE_ANIMATION("Animation", "genre_16", isLazyRemote = true),
    PROVIDER_NETFLIX("Netflix", "provider_NETFLIX", isLazyRemote = true),
    PROVIDER_APPLE_TV("Apple TV+", "provider_APPLE_TV", isLazyRemote = true),
    PROVIDER_DISNEY("Disney+", "provider_DISNEY_PLUS", isLazyRemote = true),
    PROVIDER_MAX("Max", "provider_MAX", isLazyRemote = true),
    PROVIDER_PRIME("Prime Video", "provider_PRIME_VIDEO", isLazyRemote = true),
    PICK_UP_AGAIN("Pick up again?", "pick_up_again"),
    FAMILY("Family films", "genre_10751", isLazyRemote = true),
    KIDS_TV("Kids TV", "kidstv_10762", isLazyRemote = true)
}

@OptIn(ExperimentalComposeUiApi::class)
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
    topNavFocus: FocusRequester,
    focusOwner: FocusIntentOwner,
    overlayOpen: Boolean,
    onNavigateSearch: () -> Unit, onNavigateBrowse: () -> Unit = {},
    onVoiceClick: () -> Unit,
    onOpenLibrary: () -> Unit,
    onNavigateSettings: () -> Unit, onFinishSetup: () -> Unit,
    onNavigateProfiles: () -> Unit,
    onInstallUpdate: (() -> Unit)?,
    onRefresh: () -> Unit,
    onFocusHero: (MediaItemMeta) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit,
    onResumeWatching: (WatchProgressEntry) -> Unit,
    onOpenQuickMenu: (MediaItemMeta) -> Unit,
    onWarmHomeItem: ((MediaItemMeta) -> Unit)? = null,
    onSurpriseMe: (() -> Unit)? = null,
    onLoadMoreTrending: ((String) -> Unit)? = null,
    onLoadSpatialDeck: ((deckKey: String, loadMore: Boolean) -> Unit)? = null,
    onOpenSpatialDeckGrid: ((title: String, items: List<MediaItemMeta>, deckKey: String) -> Unit)? = null,
    onSpatialNavStateChanged: ((deckKey: String, carouselIndex: Int) -> Unit)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val canvasColor = palette.canvas

    // ONE pipeline: rows are the builder's rows (state.homeRows), stacked vertically (StackedHomeRows).
    val kidsViewer = activeProfile?.isKids == true
    val rowByDeck = remember(state.homeRows) { spatialRowsByDeck(state.homeRows) }
    val cwEntries = rowByDeck[SpatialDeckKind.CONTINUE_WATCHING]?.entries.orEmpty()
    val wlItems = rowByDeck[SpatialDeckKind.MY_LIBRARY]?.watchlist.orEmpty()
    fun deckMetas(deck: SpatialDeckKind): List<MediaItemMeta> =
        rowByDeck[deck]?.metas ?: state.spatialDeckItems[deck.deckKey].orEmpty()
    val availableDecks = remember(rowByDeck) { rowByDeck.keys.toList() }

    // The deck of the focused row (hero fallback); entryDeckKey only changes when focus has to be moved for the user.
    var activeDeck by remember {
        mutableStateOf(
            availableDecks.firstOrNull { it.deckKey == state.spatialActiveDeckKey }
                ?: availableDecks.firstOrNull()
                ?: SpatialDeckKind.TRENDING_MOVIES
        )
    }
    val resolvedActiveDeck = availableDecks.firstOrNull { it == activeDeck } ?: availableDecks.firstOrNull()
    var entryDeckKey by remember { mutableStateOf(resolvedActiveDeck?.deckKey) }
    val activeDeckTabFocus = remember { FocusRequester() }
    val rowsAnchor = remember { FocusRequester() }
    var focusRowsNonce by remember { mutableIntStateOf(0) }
    var focusedContinueWatchingMeta by remember { mutableStateOf<MediaItemMeta?>(null) }
    val latestOnWarmHomeItem by rememberUpdatedState(onWarmHomeItem)

    // 800ms dwell speculative read-only warmup on focused Continue Watching card (0 RD writes)
    LaunchedEffect(focusedContinueWatchingMeta) {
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

    // Resolve the first item of any deck so the hero has a backdrop before a card is focused
    fun firstMetaForDeck(deck: SpatialDeckKind?): MediaItemMeta? = when (deck) {
        null -> null
        SpatialDeckKind.CONTINUE_WATCHING -> cwEntries.firstOrNull()?.toMeta()
        SpatialDeckKind.MY_LIBRARY -> wlItems.firstOrNull()?.let { item ->
            trendingById[item.tmdbId]
                ?: MediaItemMeta(
                    tmdbId = item.tmdbId,
                    mediaType = item.mediaType,
                    title = item.title,
                    year = item.year?.toIntOrNull(),
                    posterPath = item.posterPath
                )
        }
        else -> deckMetas(deck).firstOrNull()
    }

    // True from the moment a row takes focus until the top bar takes it back; a removed row cannot clear it.
    var rowsOwnFocus by remember { mutableStateOf(false) }
    fun focusDeck(deck: SpatialDeckKind) {
        activeDeck = deck
        entryDeckKey = deck.deckKey
        focusRowsNonce++
    }
    // An overlay (quick menu, surprise pick, screensaver) owns focus: the rows no longer do, and nothing waiting to
    // enter them may run behind it. Without this a removed Continue Watching row pulled focus out of the open menu.
    LaunchedEffect(overlayOpen) {
        if (overlayOpen) {
            rowsOwnFocus = HomeFocusPolicy.rowsStillOwnFocus(rowsOwnFocus, overlayOpen = true)
            focusOwner.cancel()
        }
    }
    var shownDecks by remember { mutableStateOf(availableDecks) }
    LaunchedEffect(availableDecks) {
        val target = FocusAfterMutation.target(shownDecks, availableDecks, activeDeck)
        shownDecks = availableDecks
        if (target != null && target != activeDeck) {
            if (HomeFocusPolicy.refocusRowsAfterDeckChange(rowsOwnFocus, overlayOpen)) focusDeck(target) else activeDeck = target
            firstMetaForDeck(target)?.let(onFocusHero)
        }
    }
    // No rows (loading / empty): focus the top capsule instead.
    // Keyed on overlayOpen so the capsule is still focused once an overlay closes on an empty Home; never behind one.
    LaunchedEffect(availableDecks.isEmpty(), overlayOpen) {
        if (availableDecks.isEmpty() && HomeEntryFocusPolicy.mayRequestEntryFocus(overlayOpen)) {
            focusOwner.request {
                delay(40)
                focus(topNavFocus)
            }
        }
    }
    // Hero follows a lazy row as soon as its first page lands.
    val activeLazyFirst = resolvedActiveDeck?.takeIf { it.isLazyRemote }?.let { deckMetas(it).firstOrNull() }
    LaunchedEffect(resolvedActiveDeck, activeLazyFirst?.tmdbId) { activeLazyFirst?.let(onFocusHero) }

    // Kids with nothing to show (also while still loading) never fall back to adult trending as the hero.
    val kidsEmpty = kidsHidesHero(kidsViewer, availableDecks.isNotEmpty())
    val heroMeta = (state.heroMeta ?: firstMetaForDeck(resolvedActiveDeck) ?: state.trendingMovies.firstOrNull() ?: state.trendingShows.firstOrNull())
        .takeUnless { kidsEmpty }

    val targetGlowColor = remember(heroMeta?.tmdbId, heroMeta?.genres, heroMeta?.title) {
        resolveMovieAmbientGlow(heroMeta)
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = targetGlowColor,
        animationSpec = tween(450),
        label = "spatial_ambient_glow"
    )

    // 1. 100% Full-Bleed Living 4K Backdrop + Movie-Matched Ambient Color Glow
    SpatialStageBackdropLayer(
        hero = heroMeta,
        ambientGlowColorProvider = { ambientGlowColor },
        canvasColor = canvasColor,
        isLight = palette.isLight
    )

    // 2. Quiet Top-Start Status Pill (Setup / Update / Offline Retry — only shown when actionable)
    val needsSetup = !SetupReadiness.isReady(state.credentials)
    val showUpdateBanner = availableUpdate != null && !updateDismissed && !kidsHides(KidsFeature.DEVICE_SETTINGS)
    val isEmptyCatalog = state.trendingMovies.isEmpty() && state.trendingShows.isEmpty()
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn

    // Retry is only a fallback once the automatic retries have failed, so it can't steal initial focus.
    val showRetry = isEmptyCatalog && state.autoRetriesExhausted && !state.isLoadingHome
    if (needsSetup || showUpdateBanner || showRetry) {
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = HubSafeArea.Vertical, start = HubSafeArea.Horizontal)
                .onFocusChanged { if (it.hasFocus) rowsOwnFocus = false },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (needsSetup) {
                HubGlassPill(
                    label = stringResource(R.string.home_finish_setup),
                    icon = Icons.Rounded.QrCode2,
                    accentBorder = warnColor.copy(alpha = 0.7f),
                    horizontalPadding = 14.dp,
                    verticalPadding = 8.dp,
                    onClick = onFinishSetup, modifier = Modifier.reach("finish_setup")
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
            if (showRetry) {
                HubGlassPill(
                    label = stringResource(R.string.home_row_retry),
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
        downFocusRequester = capsuleDownTarget(availableDecks.size, rowsAnchor, FocusRequester.Default),
        onSearch = onNavigateSearch, onBrowse = onNavigateBrowse,
        onVoice = onVoiceClick,
        onSurpriseMe = onSurpriseMe,
        onLibrary = onOpenLibrary,
        onSettings = onNavigateSettings,
        onProfiles = onNavigateProfiles,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(top = HubSafeArea.Vertical, end = HubSafeArea.Horizontal)
            .zIndex(3f)
            .onFocusChanged { if (it.hasFocus) rowsOwnFocus = false }
    )

    // 4. Lower Stage: Pinned Lower-Left Hero Info + stacked D2 rows (~1.5 rows peek below the hero)
    Column(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .padding(bottom = HubSafeArea.Vertical)
    ) {
        // Pinned Lower-Left Hero Info (ZERO action buttons)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HubSafeArea.Horizontal)
                .padding(bottom = 8.dp),
            contentAlignment = Alignment.BottomStart
        ) {
            if (kidsHomeNeedsSetupMessage(kidsViewer, availableDecks.isNotEmpty(), state.isLoadingHome)) {
                KidsSetupMessage()
            } else if (heroMeta != null) {
                SpatialHeroInfo(meta = heroMeta)
            } else {
                SpatialHeroStatus(state.isLoadingHome, state.errorMessage)
            }
        }

        if (availableDecks.isNotEmpty()) {
            StackedHomeRows(
                decks = availableDecks,
                rowByDeck = rowByDeck,
                state = state,
                trendingById = trendingById,
                newEpisodeBadges = newEpisodeBadges,
                kidsViewer = kidsViewer,
                entryDeckKey = entryDeckKey,
                focusNonce = focusRowsNonce,
                entryFocus = activeDeckTabFocus,
                rowsAnchor = rowsAnchor,
                topNavFocus = topNavFocus,
                focusOwner = focusOwner,
                overlayOpen = { overlayOpen },
                onFocusHero = onFocusHero,
                onOpenDetails = onOpenDetails,
                onResumeWatching = onResumeWatching,
                onOpenQuickMenu = onOpenQuickMenu,
                onLoadMoreTrending = onLoadMoreTrending,
                onLoadSpatialDeck = onLoadSpatialDeck,
                onOpenSpatialDeckGrid = onOpenSpatialDeckGrid,
                onSpatialNavStateChanged = onSpatialNavStateChanged,
                onDeckFocused = { activeDeck = it },
                onCwFocus = { focusedContinueWatchingMeta = it },
                modifier = Modifier
                    .onFocusChanged { if (it.hasFocus) rowsOwnFocus = true }
                    .fillMaxWidth()
                    .height(STACKED_ROWS_HEIGHT)
            )
        }
    }
}

/** Fixed viewport of the stacked rows: one full row plus the top half of the next (Netflix-style peek). */
private val STACKED_ROWS_HEIGHT = 300.dp

private const val BACKDROP_CROSSFADE_MS = HubMotion.DurationMs.toLong()

/** Continue Watching card art decodes at most this wide (card is 236dp; 1280x720 was wasteful). */
internal const val CONTINUE_WATCHING_MAX_DECODE_WIDTH_PX = 720

@Composable
private fun BoxScope.SpatialStageBackdropLayer(
    hero: MediaItemMeta?,
    ambientGlowColorProvider: () -> Color,
    canvasColor: Color,
    isLight: Boolean
) {
    val rawBackdropUrl = hero?.backdropUrl("w1280")
    // 90ms debounce during rapid hold-Right scrolling so we don't decode/crossfade intermediate
    // backdrops when zipping past posters (first backdrop loads immediately at 0ms).
    var debouncedBackdropUrl by remember { mutableStateOf(rawBackdropUrl) }
    LaunchedEffect(rawBackdropUrl) {
        if (debouncedBackdropUrl == null || rawBackdropUrl == null) {
            debouncedBackdropUrl = rawBackdropUrl
        } else {
            kotlinx.coroutines.delay(90L)
            debouncedBackdropUrl = rawBackdropUrl
        }
    }
    val context = LocalContext.current

    // 100% Full-Bleed Living Backdrop with a HubMotion crossfade & capped w1280 decode
    // The previously loaded backdrop stays underneath until the new one has decoded, then the new one
    // fades in over it: no black gap while a not-yet-cached backdrop loads on a tab switch.
    var loadedUrl by remember { mutableStateOf<String?>(null) }
    // decodedUrl flips when the new image is ready (crossfade starts); loadedUrl (the layer kept
    // underneath) only follows once the fade has finished, so the old backdrop never drops early.
    var decodedUrl by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(decodedUrl) {
        val decoded = decodedUrl ?: return@LaunchedEffect
        kotlinx.coroutines.delay(BACKDROP_CROSSFADE_MS + 40L)
        loadedUrl = decoded
    }
    LaunchedEffect(debouncedBackdropUrl) {
        // Hero without a backdrop: clear the retained layer instead of showing a stale one forever.
        if (debouncedBackdropUrl == null) {
            decodedUrl = null
            loadedUrl = null
        }
    }
    val previousRequest = rememberOptimizedImageRequest(
        context = context,
        url = loadedUrl,
        widthDp = 960.dp,
        heightDp = 540.dp,
        highQuality = true,
        crossfadeMs = 0,
        fullBleed = true
    )
    val backdropRequest = rememberOptimizedImageRequest(
        context = context,
        url = debouncedBackdropUrl,
        widthDp = 960.dp,
        heightDp = 540.dp,
        highQuality = true,
        crossfadeMs = HubMotion.durationMs(),
        fullBleed = true
    )
    Box(modifier = Modifier.fillMaxSize()) {
        if (previousRequest != null && debouncedBackdropUrl != null && loadedUrl != debouncedBackdropUrl) {
            AsyncImage(
                model = previousRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (backdropRequest != null) {
            val requestedUrl = debouncedBackdropUrl
            AsyncImage(
                model = backdropRequest,
                contentDescription = hero?.title,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                onSuccess = { decodedUrl = requestedUrl },
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    // Movie-Matched Ambient Color Glow behind the Hero (deferred draw-phase read = 0 recompositions!)
    val glowAlpha = if (isLight) 0.14f else 0.24f
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val glow = ambientGlowColorProvider()
                val radius = maxOf(size.width, size.height) * 0.72f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glow.copy(alpha = glowAlpha),
                            glow.copy(alpha = glowAlpha * 0.42f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 0.76f else 0.24f, size.height * 0.56f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
    )

    // Cached static 5-stop horizontal vignette + vertical scrim (allocated once per layout size)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val hBrush = startToEndGradient(layoutDirection,
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.92f else 0.88f),
                    0.24f to canvasColor.copy(alpha = if (isLight) 0.68f else 0.58f),
                    0.50f to canvasColor.copy(alpha = if (isLight) 0.34f else 0.24f),
                    0.76f to canvasColor.copy(alpha = 0.06f),
                    1.0f to Color.Transparent
                )
                val vBrush = Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.42f to canvasColor.copy(alpha = if (isLight) 0.14f else 0.08f),
                    0.62f to canvasColor.copy(alpha = if (isLight) 0.52f else 0.44f),
                    0.82f to canvasColor.copy(alpha = if (isLight) 0.86f else 0.82f),
                    1.0f to canvasColor.copy(alpha = 0.96f)
                )
                onDrawBehind {
                    drawRect(brush = hBrush)
                    drawRect(brush = vBrush)
                }
            }
    )

    // Subtle top scrim for Top-Right Capsule contrast on bright backdrops
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .align(Alignment.TopCenter)
            .drawWithCache {
                val topBrush = Brush.verticalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.62f else 0.46f),
                    0.55f to canvasColor.copy(alpha = if (isLight) 0.20f else 0.14f),
                    1.0f to Color.Transparent
                )
                onDrawBehind { drawRect(brush = topBrush) }
            }
    )
}

@Composable
private fun SpatialTopRightCapsule(
    profileLabel: String,
    isKidsProfile: Boolean,
    searchFocusRequester: FocusRequester,
    downFocusRequester: FocusRequester = FocusRequester.Default,
    onSearch: () -> Unit, onBrowse: () -> Unit,
    onVoice: () -> Unit,
    onSurpriseMe: (() -> Unit)? = null,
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
    val downModifier = Modifier.focusProperties { down = downFocusRequester }

    Row(
        modifier = modifier
            .shadow(
                elevation = 12.dp,
                shape = HubShape.Pill,
                ambientColor = Color.Black.copy(alpha = 0.40f),
                spotColor = Color.Black.copy(alpha = 0.50f)
            )
            .clip(HubShape.Pill)
            .background(capsuleFill)
            .border(HubStroke.Hairline, capsuleBorder, HubShape.Pill)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.GridView,
            label = stringResource(R.string.browse_nav),
            onClick = onBrowse,
            modifier = downModifier.reach("browse")
        )
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.Search,
            label = stringResource(R.string.home_top_search),
            onClick = onSearch,
            modifier = Modifier
                .focusRequester(searchFocusRequester)
                .then(downModifier)
                .reach("search")
        )
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.Mic,
            label = stringResource(R.string.home_top_voice),
            onClick = onVoice,
            modifier = downModifier.reach("voice")
        )
        if (onSurpriseMe != null) {
            SpatialCapsuleIconButton(
                icon = Icons.Rounded.Casino,
                label = stringResource(R.string.home_top_surprise),
                onClick = onSurpriseMe,
                modifier = downModifier.reach("surprise")
            )
        }
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.VideoLibrary,
            label = stringResource(R.string.home_top_library),
            onClick = onLibrary,
            modifier = downModifier.reach("library")
        )
        SpatialCapsuleIconButton(
            icon = Icons.Rounded.Settings,
            label = stringResource(R.string.settings_title),
            onClick = onSettings,
            modifier = downModifier.reach("settings")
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
            onClick = onProfiles,
            modifier = downModifier.reach("profile")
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
            .clip(HubShape.Pill)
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
            modifier = Modifier.size(22.dp)
        )
        AnimatedVisibility(
            visible = focused,
            enter = HubMotion.fadeIn() + expandHorizontally(HubMotion.spec()),
            exit = HubMotion.fadeOut() + shrinkHorizontally(HubMotion.spec())
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = HubType.Label,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp).widthIn(max = 180.dp)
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
            stringResource(R.string.home_update_updating, progress ?: 0)
        } else {
            stringResource(R.string.home_update_pill, versionName)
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
