package com.glassplayer.tv.hub.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.EngineHandoff
import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.OnlineSubtitleOption
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.SkippableSegment
import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.data.matchMediaItemsInCloud
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.VoiceSessionState

/**
 * Pure-Kotlin helper identifying TV remote buttons that invoke GlassPlayer Voice AI:
 * Search, Google TV Streamer Star (`★` / Bookmark), Menu, Info, and Guide.
 */
fun isVoiceShortcutKey(key: Key): Boolean = when (key) {
    Key.Search, Key.Bookmark, Key.Menu, Key.Info, Key.Guide -> true
    else -> false
}

/**
 * Bundled GlassPlayer v3.5.0 AI Cinema Superpowers state & callbacks forwarded into `PlayerScreen`.
 */
data class PlayerSuperpowersBindings(
    val whatDidTheySayNonce: Int,
    val onRequestNextSrtCue: (positionSec: Double) -> Pair<Double, String>?,
    val isTranslatingSubtitles: Boolean,
    val onTranslateSubtitles: (targetLang: String, onLoaded: (uri: String, label: String, lang: String) -> Unit) -> Unit,
    val aiChapters: List<MediaChapter>,
    val isGeneratingAiChapters: Boolean,
    val onGenerateAiChapters: () -> Unit,
    val onAutoRescueMissingSubtitles: (preferredLang: String, onLoaded: (uri: String, label: String, lang: String?) -> Unit) -> Unit,
    val preferredSubtitleLang: String,
    val onLivePlayerBridgeChanged: (LivePlayerBridge?) -> Unit,
    val onSearchOnlineSubtitlesForLang: (langCode: String) -> Unit = {},
    val onUpNextVisible: () -> Unit = {}
)

/**
 * Top-level Minimal Glass TV Hub navigation host.
 * Screens: Home, Search, Detail, PosterGrid, Cloud, Settings, Player.
 */
@Composable
fun GlassHubNavHost(
    viewModel: HubViewModel,
    initialDeepLink: Pair<String, Int>? = null,
    onConsumeDeepLink: () -> Unit = {},
    renderPlayer: @Composable (
        session: HubPlaybackSession,
        voiceOverlayVisible: Boolean,
        pendingSceneSeekSec: Double?,
        externalSkipSegments: List<SkippableSegment>,
        onlineSubtitles: List<OnlineSubtitleOption>,
        isSearchingOnlineSubtitles: Boolean,
        onConsumeSceneSeek: () -> Unit,
        onVoiceFromPlayer: (ActiveMovieContext?, List<MediaChapter>) -> Unit,
        onProgressSnapshot: (positionMs: Long, durationMs: Long, ended: Boolean) -> Unit,
        onSwitchSource: (SwitchableSource, Long) -> Unit,
        onPlayNextEpisode: (exitOnFailure: Boolean) -> Unit,
        onSearchOnlineSubtitles: () -> Unit,
        onSelectOnlineSubtitle: (OnlineSubtitleOption, onLoaded: (uri: String, label: String, lang: String?) -> Unit) -> Unit,
        onUserTrackChoiceChanged: (audioLang: String?, subLang: String?, subsOff: Boolean) -> Unit,
        onEngineHandoffProvider: ((() -> EngineHandoff)?) -> Unit,
        onSubDelayChanged: (Double) -> Unit,
        superpowers: PlayerSuperpowersBindings,
        onExitPlayer: () -> Unit
    ) -> Unit
) {
    val context = LocalContext.current
    val route by viewModel.currentRoute.collectAsState()
    val homeState by viewModel.homeState.collectAsState()
    val watchlist by viewModel.watchlist.collectAsState()
    val watchedKeys by viewModel.watchedKeys.collectAsState()
    val radarItems by viewModel.radarItems.collectAsState()
    val collectionInfo by viewModel.collectionInfo.collectAsState()
    val newEpisodeBadges by viewModel.newEpisodeBadges.collectAsState()
    val surprisePick by viewModel.surprisePick.collectAsState()
    val profiles by viewModel.profiles.collectAsState()
    val activeProfile by viewModel.activeProfile.collectAsState()
    val rdAccountInfo by viewModel.rdAccountInfo.collectAsState()
    val addonHealth by viewModel.addonHealth.collectAsState()
    val isCheckingAddons by viewModel.isCheckingAddons.collectAsState()
    val availableUpdate by viewModel.availableUpdate.collectAsState()
    val updateDismissed by viewModel.updateDismissed.collectAsState()
    val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsState()
    val updateDownloadProgress by viewModel.updateDownloadProgress.collectAsState()
    val openAiKeyTestStatus by viewModel.openAiKeyTestStatus.collectAsState()
    val isTestingOpenAiKey by viewModel.isTestingOpenAiKey.collectAsState()
    val measuredWifiMbps by viewModel.measuredWifiMbps.collectAsState()
    val isTestingWifiSpeed by viewModel.isTestingWifiSpeed.collectAsState()
    val searchState by viewModel.searchState.collectAsState()
    val activeBrowseHeading by viewModel.activeBrowseHeading.collectAsState()
    val detailState by viewModel.detailState.collectAsState()
    val cloudState by viewModel.cloudState.collectAsState()
    val settingsState by viewModel.settingsState.collectAsState()
    val watchPartyState by viewModel.watchPartyState.collectAsState()
    val voiceState by viewModel.voiceState.collectAsState()
    val voiceAmplitude by viewModel.voiceAmplitude.collectAsState()
    val speechFallbackNonce by viewModel.speechFallbackNonce.collectAsState()
    val toastMessage by viewModel.toastMessage.collectAsState()
    val pendingSceneSeekSec by viewModel.pendingSceneSeekSec.collectAsState()
    val externalSkipSegments by viewModel.externalSkipSegments.collectAsState()
    val onlineSubtitles by viewModel.onlineSubtitles.collectAsState()
    val isSearchingOnlineSubtitles by viewModel.isSearchingOnlineSubtitles.collectAsState()
    val whatDidTheySayNonce by viewModel.whatDidTheySayNonce.collectAsState()
    val isTranslatingSubtitles by viewModel.isTranslatingSubtitles.collectAsState()
    val aiChapters by viewModel.aiChapters.collectAsState()
    val isGeneratingAiChapters by viewModel.isGeneratingAiChapters.collectAsState()
    val tasteDnaTitle by viewModel.tasteDnaTitle.collectAsState()
    val tasteDnaItems by viewModel.tasteDnaItems.collectAsState()

    LaunchedEffect(initialDeepLink) {
        val link = initialDeepLink ?: return@LaunchedEffect
        viewModel.openDeepLink(link.first, link.second)
        onConsumeDeepLink()
    }

    // Hoisted scroll states so returning from Detail preserves exact scroll position
    val homeListState = rememberLazyListState()
    val posterGridState = rememberLazyGridState()
    val searchGridState = rememberLazyGridState()

    var pendingVoiceContext by remember { mutableStateOf<Pair<ActiveMovieContext?, List<MediaChapter>>?>(null) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingVoiceContext
        pendingVoiceContext = null
        if (granted) {
            val activeSession = (route as? HubRoute.Player)?.session
            viewModel.startVoiceCapture(
                activeMovie = pending?.first,
                chapters = pending?.second.orEmpty(),
                srtPath = activeSession?.subtitleSrtFilePath
            )
        } else {
            viewModel.showToast("Microphone permission is needed for Voice AI")
        }
    }

    val speechFallbackLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val transcript = matches?.firstOrNull().orEmpty()
            if (transcript.isNotBlank()) {
                viewModel.handleFallbackSpeechTranscript(transcript)
            } else {
                viewModel.dismissVoice()
            }
        } else {
            viewModel.dismissVoice()
        }
    }

    LaunchedEffect(speechFallbackNonce) {
        if (speechFallbackNonce > 0) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask GlassPlayer...")
            }
            runCatching { speechFallbackLauncher.launch(intent) }
                .onFailure {
                    viewModel.showToast("Voice recognition unavailable on this device")
                    viewModel.dismissVoice()
                }
        }
    }

    fun launchVoice(activeMovie: ActiveMovieContext? = null, chapters: List<MediaChapter> = emptyList()) {
        val activeSession = (route as? HubRoute.Player)?.session
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startVoiceCapture(
                activeMovie = activeMovie,
                chapters = chapters,
                srtPath = activeSession?.subtitleSrtFilePath
            )
        } else {
            pendingVoiceContext = activeMovie to chapters
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val voiceOverlayVisible = voiceState != VoiceSessionState.Idle

    // Pop Hub navigation stack on non-Player screens when VoiceOverlay is closed
    BackHandler(enabled = !voiceOverlayVisible && route != HubRoute.Home && route !is HubRoute.Player) {
        viewModel.navigateBack()
    }

    val selectedThemeMode = remember(settingsState.credentials.themeMode) {
        HubThemeMode.fromKey(settingsState.credentials.themeMode)
    }
    val themeMode = remember(selectedThemeMode, settingsState.credentials.autoDayNightTheme) {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        resolveEffectiveThemeMode(selectedThemeMode, settingsState.credentials.autoDayNightTheme, hour)
    }
    val detectedHdrMode = remember(context) {
        DisplayCapabilities.detectCurrentDisplayHdr(context)
    }
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val layoutMetrics = rememberHubLayoutMetrics()
    val homeLayout = remember(settingsState.credentials.homeLayout, screenWidthDp) {
        resolveEffectiveHomeLayout(
            preferred = HubHomeLayout.fromKey(settingsState.credentials.homeLayout),
            screenWidthDp = screenWidthDp
        )
    }
    val playerPrefs = remember(context) { PlayerPrefs(context) }
    var tvSafeAreaDp by remember(playerPrefs) { mutableIntStateOf(playerPrefs.tvSafeAreaDp) }
    LaunchedEffect(route) {
        tvSafeAreaDp = playerPrefs.tvSafeAreaDp
    }
    DisposableEffect(context, playerPrefs) {
        val sharedPrefs = context.applicationContext
            .getSharedPreferences("glassplayer_prefs", Context.MODE_PRIVATE)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "tvSafeAreaDp") {
                tvSafeAreaDp = playerPrefs.tvSafeAreaDp
            }
        }
        sharedPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {
            sharedPrefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    val libraryWatchlist = remember(watchlist) {
        watchlist.map { item ->
            MediaItemMeta(
                tmdbId = item.tmdbId,
                mediaType = item.mediaType,
                title = item.title,
                year = item.year?.toIntOrNull(),
                posterPath = item.posterPath
            )
        }
    }
    val libraryContinueWatching = remember(homeState.continueWatching) {
        homeState.continueWatching.map { entry ->
            MediaItemMeta(
                tmdbId = entry.tmdbId,
                imdbId = entry.imdbId,
                mediaType = entry.mediaType,
                title = entry.title,
                posterPath = entry.posterPath,
                backdropPath = entry.backdropPath
            )
        }
    }
    val libraryInCloudKeys = remember(libraryWatchlist, libraryContinueWatching, cloudState.torrents) {
        matchMediaItemsInCloud(libraryWatchlist + libraryContinueWatching, cloudState.torrents)
    }

    fun toggleWatchlistMeta(meta: MediaItemMeta) {
        viewModel.toggleWatchlist(
            WatchlistItem(
                tmdbId = meta.tmdbId,
                mediaType = meta.mediaType,
                title = meta.title,
                posterPath = meta.posterPath,
                year = meta.year?.toString()
            )
        )
    }

    val activePalette = hubThemePalette(themeMode)
    CompositionLocalProvider(
        LocalHubThemeMode provides themeMode,
        LocalHubHomeLayout provides homeLayout
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (route !is HubRoute.Player) {
                    Modifier
                        .background(activePalette.canvas)
                        .safeDrawingPadding()
                        .then(
                            if (!layoutMetrics.isCompactPhone && tvSafeAreaDp > 0) {
                                Modifier.padding(tvSafeAreaDp.dp)
                            } else {
                                Modifier
                            }
                        )
                } else {
                    Modifier
                }
            )
            .onPreviewKeyEvent { keyEvent ->
                if (!voiceOverlayVisible &&
                    route !is HubRoute.Player &&
                    keyEvent.type == KeyEventType.KeyDown &&
                    keyEvent.nativeKeyEvent.repeatCount == 0 &&
                    isVoiceShortcutKey(keyEvent.key)
                ) {
                    launchVoice()
                    return@onPreviewKeyEvent true
                }
                false
            }
    ) {
        when (val current = route) {
            HubRoute.Home -> {
                HubHomeScreen(
                    state = homeState,
                    watchlist = watchlist,
                    radarItems = radarItems,
                    newEpisodeBadges = newEpisodeBadges,
                    surprisePick = surprisePick,
                    activeProfile = activeProfile,
                    rdAccountInfo = rdAccountInfo,
                    availableUpdate = availableUpdate,
                    updateDismissed = updateDismissed,
                    updateDownloadProgress = updateDownloadProgress,
                    tasteDnaTitle = tasteDnaTitle,
                    tasteDnaItems = tasteDnaItems,
                    listState = homeListState,
                    onNavigateSearch = { viewModel.navigateTo(HubRoute.Search) },
                    onNavigateCloud = { viewModel.navigateTo(HubRoute.Cloud) },
                    onNavigateSettings = { viewModel.navigateTo(HubRoute.Settings) },
                    onNavigateProfiles = { viewModel.navigateTo(HubRoute.Profiles) },
                    onOpenLibrary = { viewModel.navigateTo(HubRoute.Library) },
                    onDismissUpdateBanner = viewModel::dismissUpdateBanner,
                    onInstallUpdate = { viewModel.downloadAndInstallUpdate(context) },
                    onVoiceClick = { launchVoice() },
                    onSurpriseMe = viewModel::pickSurprise,
                    onDismissSurprise = viewModel::dismissSurprisePick,
                    onRemoveRadarItem = viewModel::removeRadarItem,
                    onHeroDebouncedFocus = viewModel::updateHeroSpotlight,
                    onSelectProvider = viewModel::selectProvider,
                    onSelectProviderMediaType = viewModel::setProviderMediaType,
                    onOpenProviderGrid = viewModel::openProviderGrid,
                    onLoadMoreProviderPicks = viewModel::loadMoreProviderPicks,
                    onSmartPlay = { meta -> viewModel.smartPlay(meta) },
                    onOpenDetails = { meta -> viewModel.navigateTo(HubRoute.Detail(meta)) },
                    onResumeWatching = viewModel::resumeContinueWatching,
                    onDismissContinueWatching = { entry ->
                        viewModel.removeContinueWatching(entry.tmdbId, entry.mediaType)
                    },
                    onToggleWatchlist = { toggleWatchlistMeta(it) },
                    onRemoveContinueWatching = viewModel::removeFromContinueWatching,
                    onMarkWatched = viewModel::markAsWatched,
                    onRefresh = viewModel::refreshHome
                )
            }

            HubRoute.Library -> {
                HubLibraryScreen(
                    watchlist = libraryWatchlist,
                    continueWatching = libraryContinueWatching,
                    inCloudKeys = libraryInCloudKeys,
                    watchedKeys = watchedKeys,
                    onOpenItem = { meta -> viewModel.navigateTo(HubRoute.Detail(meta)) },
                    onPlayItem = { meta -> viewModel.smartPlay(meta) },
                    onToggleWatchlist = { toggleWatchlistMeta(it) },
                    onRemoveContinueWatching = viewModel::removeFromContinueWatching,
                    onMarkWatched = viewModel::markAsWatched,
                    onBack = { viewModel.navigateBack() }
                )
            }

            HubRoute.Search -> {
                HubSearchScreen(
                    state = searchState,
                    gridState = searchGridState,
                    initialType = searchState.selectedType,
                    onTypeChanged = viewModel::setSearchMediaType,
                    onBack = { viewModel.navigateBack() },
                    onQueryChange = viewModel::searchManual,
                    onSubmitSearch = viewModel::submitSearch,
                    onClearQuery = viewModel::clearSearch,
                    onSelectQuickChip = viewModel::searchQuickChip,
                    onOpenDetails = { meta -> viewModel.navigateTo(HubRoute.Detail(meta)) },
                    onVoiceClick = { launchVoice() },
                    onBrowseByGenre = viewModel::browseByGenre,
                    onBrowseByProvider = viewModel::browseByProviderInSearch,
                    activeBrowseHeading = activeBrowseHeading
                )
            }

            is HubRoute.Detail -> {
                HubDetailScreen(
                    state = detailState,
                    lanServerUrl = settingsState.lanServerUrl,
                    lanServerError = settingsState.lanServerError,
                    tvSupportsDolbyVision = DisplayCapabilities.resolveDolbyVisionSupport(
                        HdrMode.fromKey(settingsState.credentials.hdrMode),
                        detectedHdrMode
                    ),
                    hasOpenAiKey = settingsState.credentials.hasOpenAiKey,
                    hasConfiguredAddons = settingsState.credentials.scraperBaseUrls.isNotEmpty(),
                    hasHomeCacheServer = settingsState.credentials.homeCacheServerUrl.isNotBlank(),
                    measuredWifiMbps = measuredWifiMbps,
                    focusSourcesOnOpen = current.focusSourcesOnOpen,
                    collectionInfo = collectionInfo,
                    onBack = { viewModel.navigateBack() },
                    onSmartPlay = { meta, s, e, epTitle -> viewModel.smartPlay(meta, s, e, epTitle) },
                    onCancelSmartPlay = viewModel::cancelSmartPlay,
                    onPlayStream = { meta, ranked, s, e, epTitle ->
                        viewModel.playManualStream(meta, ranked, s, e, epTitle)
                    },
                    onOrderUncachedStream = viewModel::orderUncachedStream,
                    onPreloadToHomeServer = { viewModel.preloadBestToHomeServer(current.meta) },
                    onToggleWatchlist = viewModel::toggleWatchlist,
                    onToggleRadar = viewModel::toggleQualityRadar,
                    onRequestRecap = viewModel::requestRecap,
                    onDismissRecap = viewModel::dismissRecap,
                    onRequestExplainEnding = viewModel::requestExplainEnding,
                    onDismissExplainEnding = viewModel::dismissExplainEnding,
                    onEnsureLanServer = viewModel::startLanConfigServer,
                    onSelectSeason = viewModel::selectSeason,
                    onSelectEpisode = viewModel::selectEpisode,
                    onOpenPersonCredits = viewModel::openPersonCredits,
                    onHideFromDiscovery = viewModel::hideFromDiscovery,
                    onOpenSimilar = { sim -> viewModel.navigateTo(HubRoute.Detail(sim)) },
                    onPlayFocused = { focused ->
                        val activeEp = if (detailState.meta?.isTv == true) detailState.selectedEpisode else null
                        viewModel.onPlayButtonFocused(
                            focused,
                            detailState.meta ?: current.meta,
                            activeEp?.seasonNumber,
                            activeEp?.episodeNumber
                        )
                    }
                )
            }

            is HubRoute.PosterGrid -> {
                PosterGridScreen(
                    routeKey = current.routeKey,
                    title = current.title,
                    subtitle = current.subtitle,
                    items = current.items,
                    inCloudKeys = current.inCloudKeys,
                    gridState = posterGridState,
                    isLoadingMore = current.isLoadingMore,
                    hasMore = current.hasMore,
                    onLoadMore = viewModel::loadMorePosterGrid,
                    onBack = { viewModel.navigateBack() },
                    onVoiceFollowUp = { launchVoice() },
                    onSmartPlay = { meta -> viewModel.smartPlay(meta) },
                    onOpenDetails = { meta -> viewModel.navigateTo(HubRoute.Detail(meta)) }
                )
            }

            HubRoute.Cloud -> {
                RdCloudScreen(
                    state = cloudState,
                    lanServerUrl = settingsState.lanServerUrl,
                    lanServerError = settingsState.lanServerError,
                    onBack = { viewModel.navigateBack() },
                    onRefresh = { viewModel.refreshCloudTorrents(silent = false) },
                    onEnsureLanServer = viewModel::startLanConfigServer,
                    onPlayTorrent = viewModel::playRdTorrent,
                    onOpenTorrentFiles = viewModel::loadTorrentDetails,
                    onPlayTorrentFile = viewModel::playTorrentFile,
                    onDismissTorrentDetails = viewModel::dismissTorrentDetails,
                    onDeleteTorrent = viewModel::deleteRdTorrent
                )
            }

            HubRoute.Settings -> {
                HubSettingsScreen(
                    state = settingsState,
                    profiles = profiles,
                    activeProfile = activeProfile,
                    rdAccountInfo = rdAccountInfo,
                    addonHealth = addonHealth,
                    isCheckingAddons = isCheckingAddons,
                    currentAppVersion = viewModel.currentAppVersion,
                    availableUpdate = availableUpdate,
                    isCheckingUpdate = isCheckingUpdate,
                    updateDownloadProgress = updateDownloadProgress,
                    openAiKeyTestStatus = openAiKeyTestStatus,
                    isTestingOpenAiKey = isTestingOpenAiKey,
                    measuredWifiMbps = measuredWifiMbps,
                    isTestingWifiSpeed = isTestingWifiSpeed,
                    onTestWifiSpeed = viewModel::testWifiSpeed,
                    onBack = { viewModel.navigateBack() },
                    onStartLanServer = viewModel::startLanConfigServer,
                    onStopLanServer = viewModel::stopLanConfigServer,
                    onTestOpenAiKey = viewModel::testOpenAiKey,
                    onStartRdAuth = viewModel::startRdDeviceAuth,
                    onDisconnectRd = viewModel::disconnectRd,
                    onStartTraktAuth = viewModel::startTraktDeviceAuth,
                    onDisconnectTrakt = viewModel::disconnectTrakt,
                    onSelectRegion = viewModel::setWatchRegion,
                    onSelectSubtitleLang = viewModel::setPreferredSubtitleLang,
                    onSelectAudioLang = viewModel::setPreferredAudioLang,
                    onSelectDolbyVision = viewModel::setTvSupportsDolbyVision,
                    onSelectHideCamStreams = viewModel::setHideCamStreams,
                    onSelectAlwaysChooseSource = viewModel::setAlwaysChooseSource,
                    onOpenCloud = { viewModel.navigateTo(HubRoute.Cloud) },
                    onSelectThemeMode = viewModel::setThemeMode,
                    onSelectHomeLayout = viewModel::setHomeLayout,
                    onSelectAmbientScreensaver = viewModel::setAmbientScreensaverEnabled,
                    onSelectAutoDayNightTheme = viewModel::setAutoDayNightTheme,
                    onSelectHdrMode = viewModel::setHdrMode,
                    detectedHdrLabel = detectedHdrMode.label,
                    onSelectCinemaClarity = viewModel::setCinemaClarity,
                    watchPartyRoomCode = watchPartyState.roomCode,
                    onToggleWatchParty = {
                        if (watchPartyState.isActive) viewModel.leaveWatchParty() else viewModel.hostWatchParty()
                    },
                    onOpenProfilePicker = { viewModel.navigateTo(HubRoute.Profiles) },
                    onCreateProfile = { name, colorHex, isKids ->
                        viewModel.createProfile(name, colorHex, isKids)
                    },
                    onToggleActiveKidsMode = { viewModel.toggleProfileKidsMode(activeProfile.id) },
                    onSetActiveProfilePin = { pin -> viewModel.setProfilePin(activeProfile.id, pin) },
                    onDeleteActiveProfile = { viewModel.deleteProfile(activeProfile.id) },
                    onRecheckAddons = viewModel::checkAddonsHealth,
                    onCheckForUpdate = { viewModel.checkForAppUpdate(forceRefresh = true) },
                    onInstallUpdate = { viewModel.downloadAndInstallUpdate(context) }
                )
            }

            HubRoute.Profiles -> {
                HubProfileScreen(
                    profiles = profiles,
                    activeProfile = activeProfile,
                    onSelectProfile = viewModel::switchProfile,
                    onCreateProfile = { name, colorHex, isKids ->
                        val created = viewModel.createProfile(name, colorHex, isKids)
                        viewModel.switchProfile(created.id, null)
                    },
                    onClose = { viewModel.dismissProfilePickerOnLaunch() }
                )
            }

            is HubRoute.Player -> {
                key(current.session.request.url, current.session.activeSourceId) {
                    renderPlayer(
                        current.session,
                        voiceOverlayVisible,
                        pendingSceneSeekSec,
                        externalSkipSegments,
                        onlineSubtitles,
                        isSearchingOnlineSubtitles,
                        viewModel::consumePendingSceneSeek,
                        { activeMovie, chapters -> launchVoice(activeMovie, chapters) },
                        { posMs, durMs, ended ->
                            viewModel.recordPlaybackProgress(current.session, posMs, durMs, ended)
                            viewModel.onPlaybackProgressTick(current.session, posMs, durMs)
                        },
                        { source, posMs ->
                            viewModel.switchPlaybackSource(source, posMs)
                        },
                        { exitOnFailure -> viewModel.playNextEpisode(current.session, exitOnFailure) },
                        { viewModel.searchOnlineSubtitlesForActiveSession() },
                        viewModel::downloadOnlineSubtitle,
                        { audioLang, subLang, subsOff ->
                            current.session.meta?.tmdbId?.let { tmdbId ->
                                viewModel.saveShowTrackPreference(tmdbId, audioLang, subLang, subsOff)
                            }
                        },
                        viewModel::setEngineHandoffProvider,
                        { delaySec -> viewModel.saveSubtitleDelay(current.session, delaySec) },
                        PlayerSuperpowersBindings(
                            whatDidTheySayNonce = whatDidTheySayNonce,
                            onRequestNextSrtCue = viewModel::findNextSrtCueForActiveSession,
                            isTranslatingSubtitles = isTranslatingSubtitles,
                            onTranslateSubtitles = viewModel::translateSubtitlesForActiveSession,
                            aiChapters = aiChapters,
                            isGeneratingAiChapters = isGeneratingAiChapters,
                            onGenerateAiChapters = viewModel::generateAiChaptersForActiveSession,
                            onAutoRescueMissingSubtitles = viewModel::autoRescueMissingSubtitles,
                            preferredSubtitleLang = settingsState.credentials.preferredSubtitleLang,
                            onLivePlayerBridgeChanged = viewModel::setLivePlayerBridge,
                            onSearchOnlineSubtitlesForLang = { langCode ->
                                viewModel.searchOnlineSubtitlesForActiveSession(langCode)
                            },
                            onUpNextVisible = {
                                viewModel.warmUpNextEpisodeStream(current.session)
                            }
                        ),
                        { viewModel.navigateBack() }
                    )
                }
            }
        }

        // VoiceOverlay BackHandler composed AFTER PlayerScreen so Back always dismisses VoiceOverlay first
        BackHandler(enabled = voiceOverlayVisible) {
            viewModel.dismissVoice()
        }

        // Global Minimal Glass Voice Overlay (Listening, Disambiguation Strip, Recap & Scene Matches)
        VoiceOverlay(
            voiceState = voiceState,
            amplitude = voiceAmplitude,
            onStopListening = viewModel::stopVoiceCapture,
            onRetryVoice = { viewModel.retryVoiceCapture() },
            onDismiss = viewModel::dismissVoice,
            onSelectCandidate = viewModel::selectDisambiguationCandidate,
            onSelectScene = viewModel::selectSceneCandidate
        )

        // Subtle Top-Center Glass Toast
        AnimatedVisibility(
            visible = !toastMessage.isNullOrBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 26.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HubTokens.GlassFillFocused)
                    .border(1.dp, Color(0x77FFFFFF), RoundedCornerShape(999.dp))
                    .padding(horizontal = 22.dp, vertical = 10.dp)
            ) {
                Text(
                    text = toastMessage.orEmpty(),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
    }
}
