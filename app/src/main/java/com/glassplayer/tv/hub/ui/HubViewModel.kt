package com.glassplayer.tv.hub.ui

import android.content.Context
import com.glassplayer.tv.EngineHandoff
import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.OnlineSubtitleOption
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.R
import com.glassplayer.tv.SkippableSegment
import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.XRayCastMember
import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.policy.*
import com.glassplayer.tv.hub.home.ROW_SOFT_CAP
import com.glassplayer.tv.hub.home.mergeRowPage
import com.glassplayer.tv.hub.home.rowPageInFlight
import com.glassplayer.tv.hub.versions.VersionProfileScope
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class HubPlaybackSession(
    val request: MediaRequest,
    val startPosMs: Long = 0L,
    /** Resume point from a percent-only (Trakt) entry; applied once the real duration is known. */
    val resumeFraction: Float? = null,
    val meta: MediaItemMeta? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val nextEpisode: TvEpisodeMeta? = null,
    val pendingSceneQuery: String? = null,
    val subtitleSrtFilePath: String? = null,
    val availableSources: List<SwitchableSource> = emptyList(),
    val activeSourceId: String? = null,
    val rankedCandidates: List<RankedStream> = emptyList(),
    /** The stream this session launched with, kept even when it ranks outside [rankedCandidates] (top 10). */
    val launchedRanked: RankedStream? = null,
    val initialPlaybackSpeed: Double = 1.0,
    val initialSubDelaySec: Double = 0.0,
    val initialFrameRateOverride: com.glassplayer.tv.TitleFrameRateOverride = com.glassplayer.tv.TitleFrameRateOverride.AUTO,
    val castMembers: List<XRayCastMember> = emptyList(),
    val preferredShowAudioLang: String? = null,
    val preferredShowSubLang: String? = null,
    val preferredShowSubsOff: Boolean = false,
    val resolvedProvider: String? = null,
    val playbackId: Long = 0L, val nextGate: NextEpisodeGate = NextEpisodeGate.OPEN // both stamped by navigateTo
)

sealed interface HubRoute {
    data object Home : HubRoute
    data object Library : HubRoute
    data object Search : HubRoute
    data class Detail(
        val meta: MediaItemMeta,
        val focusSourcesOnOpen: Boolean = false
    ) : HubRoute
    data class PosterGrid(
        val title: String,
        val subtitle: String,
        val items: List<MediaItemMeta>,
        val providerFilter: StreamingProvider? = null,
        val providerMediaType: String = "movie",
        val deckKey: String? = null,
        val referenceTitle: String? = null,
        val routeKey: String = title,
        val page: Int = 1,
        val hasMore: Boolean = false,
        val isLoadingMore: Boolean = false,
        val inCloudKeys: Set<String> = emptySet()
    ) : HubRoute
    data object Cloud : HubRoute
    data object Settings : HubRoute
    data object Profiles : HubRoute
    data class Player(val session: HubPlaybackSession) : HubRoute
}

data class HubHomeUiState(
    val continueWatching: List<WatchProgressEntry> = emptyList(),
    val trendingMovies: List<MediaItemMeta> = emptyList(),
    val trendingShows: List<MediaItemMeta> = emptyList(),
    val trendingMoviesPage: Int = 1,
    val trendingMoviesHasMore: Boolean = true,
    val isLoadingMoreTrendingMovies: Boolean = false,
    val trendingShowsPage: Int = 1,
    val trendingShowsHasMore: Boolean = true,
    val isLoadingMoreTrendingShows: Boolean = false,
    val spatialDeckItems: Map<String, List<MediaItemMeta>> = emptyMap(),
    val spatialDeckPages: Map<String, Int> = emptyMap(),
    val spatialDeckHasMore: Map<String, Boolean> = emptyMap(),
    val spatialDeckLoadingKey: String? = null,
    val spatialDeckSettled: Map<String, Int> = emptyMap(), // finished loads per deck, ok or failed (LazyDeckQueue)
    val spatialActiveDeckKey: String? = null,
    /** Output of the single home-row builder (see HubViewModelHomeRows); both home layouts render this. */
    val homeRows: List<com.glassplayer.tv.hub.home.HomeRow> = emptyList(),
    val spatialCarouselIndex: Int = 0,
    val selectedProvider: StreamingProvider = StreamingProvider.ALL,
    val providerMediaType: String = "all",
    val providerPicks: List<MediaItemMeta> = emptyList(),
    val providerPage: Int = 1,
    val providerHasMore: Boolean = false,
    val isLoadingMoreProvider: Boolean = false,
    val heroMeta: MediaItemMeta? = null,
    val isLoadingHome: Boolean = false,
    val isLoadingProvider: Boolean = false,
    val isOfflineCache: Boolean = false,
    val hasNetworkError: Boolean = false,
    val autoRetriesExhausted: Boolean = false,
    val errorMessage: String? = null,
    val credentials: HubCredentials = HubCredentials()
)

data class HubDetailUiState(
    val meta: MediaItemMeta? = null,
    val details: MediaDetailsResult? = null,
    val selectedSeason: Int = 1,
    val seasonEpisodes: List<TvEpisodeMeta> = emptyList(),
    val selectedEpisode: TvEpisodeMeta? = null,
    val episodeProgressMap: Map<Int, WatchProgressEntry> = emptyMap(),
    /** Resumable saved position for the movie / selected episode; drives the Resume label and Start over. */
    val resumeEntry: WatchProgressEntry? = null,
    val rankedStreams: List<RankedStream> = emptyList(),
    val isInWatchlist: Boolean = false,
    val isOnRadar: Boolean = false,
    val isLoadingDetails: Boolean = false,
    val isLoadingStreams: Boolean = false,
    val isResolvingStream: Boolean = false,
    val resolvingStatus: String? = null,
    val isLoadingRecap: Boolean = false,
    val recapBullets: List<String>? = null,
    val recapError: String? = null,
    val isLoadingEnding: Boolean = false,
    val endingBullets: List<String>? = null,
    val endingError: String? = null,
    val isOrderingStream: Boolean = false,
    val uncachedOrderAvailable: Boolean = false,
    val errorMessage: String? = null
)

data class RdCloudUiState(
    val torrents: List<RdTorrent> = emptyList(),
    val isLoading: Boolean = false,
    val resolvingTorrentId: String? = null,
    val activeDetailsTorrent: RdTorrent? = null,
    val activeTorrentDetails: RdTorrentDetails? = null,
    val isLoadingDetails: Boolean = false,
    val errorMessage: String? = null
)

data class HubSettingsUiState(
    val credentials: HubCredentials = HubCredentials(),
    val lanServerUrl: String? = null,
    val lanServerError: String? = null,
    val rdDeviceCode: RdDeviceCode? = null,
    val rdStatusMessage: String? = null,
    val isPollingRd: Boolean = false,
    val traktDeviceCode: TraktDeviceCode? = null,
    val traktStatusMessage: String? = null,
    val isPollingTrakt: Boolean = false
)

/**
 * Central state holder wiring all `hub.data` and `hub.voice` services into Compose StateFlows.
 */
class HubViewModel(context: Context) {
    internal val appContext = context.applicationContext
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + networkSafeExceptionHandler())
    internal val viewerJobs = SupervisorJob(scope.coroutineContext[Job])
    internal val viewerPlaybackIds = HashSet<Long>()
    internal val revokedPlaybackIds = HashSet<Long>()
    /** Replaced on a viewer change or debrid disconnect; a cloud request started before must not publish. */
    @Volatile
    internal var cloudOwner = Any()
    /** The joined Watch Party room; callbacks of any other room are ignored. */
    @Volatile
    internal var watchPartyRoom: Any? = null

    /** Sleep timer mode + deadline; outlives player-session hand-offs (Next Episode / Change Source). */
    val sleepTimerClock = com.glassplayer.tv.SleepTimerClock()
    /** "Still watching?" counter; survives the per-episode overlay re-key. */
    val bingeGuard = com.glassplayer.tv.BingeGuard()
    val playbackWatchClock = com.glassplayer.tv.hub.data.PlaybackWatchClock() // real played time per title; gates progress writes

    val keyStore = SecureKeyStore(appContext)
    internal val playerPrefs = PlayerPrefs(appContext)
    val profileStore = ProfileStore(appContext, keyStore)
    val updateChecker = AppUpdateChecker()
    val tmdbClient = TmdbClient(keyStore)
    val realDebridClient = RealDebridClient(keyStore)
    val torBoxClient = TorBoxClient(apiKeyProvider = { keyStore.getCredentials().torBoxApiKey })
    val allDebridClient = AllDebridClient(apiKeyProvider = { keyStore.getCredentials().allDebridApiKey })
    val premiumizeClient = PremiumizeClient(apiKeyProvider = { keyStore.getCredentials().premiumizeApiKey })
    val multiDebridRouter = MultiDebridRouter(
        entries = listOf(
            MultiDebridRouter.ProviderEntry(
                name = "Real-Debrid",
                provider = realDebridClient,
                isConfigured = { keyStore.getCredentials().hasRdAuth }
            ),
            MultiDebridRouter.ProviderEntry(
                name = "TorBox",
                provider = torBoxClient,
                isConfigured = { keyStore.getCredentials().hasTorBoxKey }
            ),
            MultiDebridRouter.ProviderEntry(
                name = "AllDebrid",
                provider = allDebridClient,
                isConfigured = { keyStore.getCredentials().hasAllDebridKey }
            ),
            MultiDebridRouter.ProviderEntry(
                name = "Premiumize",
                provider = premiumizeClient,
                isConfigured = { keyStore.getCredentials().hasPremiumizeKey }
            )
        )
    )
    internal var debridProvider: DebridProvider? = null
    internal val activeDebridProvider: DebridProvider
        get() = debridProvider ?: multiDebridRouter
    val scraperClient = StreamScraperClient(keyStore)
    val subtitleClient = SubtitleDownloadClient(appContext, keyStore)
    val watchProgressStore = WatchProgressStore(appContext)
    internal val traktLogin: TraktLogin = createTraktLogin() // the only writer of Trakt tokens: HubViewModelTrakt.kt
    internal val traktSession: TvTraktSession = createTraktSession()
    internal val watchlistSync by lazy { createWatchlistSync() }
    internal val lastGoodStreamStore = LastGoodStreamStore(dirProvider = { watchProgressStore.profileDirectory() })
    internal var lastGoodSavedPlaybackId: Long = -1L
    /** System.nanoTime() of the first placeholder detection of this playback; 0 = none yet. */
    internal var placeholderSkipStartNs: Long = 0L
    val introDbClient = IntroDbClient()
    val homeCacheClient = HomeCacheClient()

    val currentAppVersion: String = runCatching {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "3.5.0"

    internal val openAiClient = OpenAiVoiceClient(apiKeyProvider = { keyStore.getOpenAiApiKey().orEmpty() })
    internal val sceneJumpResolver = SceneJumpResolver(
        matcherClient = openAiClient,
        cacheDir = File(appContext.cacheDir, "scene_transcripts"), labels = sceneTimeLabels(appContext)
    )
    /** Replaced per OPENAI_CAPTURE attempt so a stale attempt keeps its own stop flag; stop() hits the current one. */
    internal var voiceAudioCapture = VoiceAudioCapture().apply {
        isTv = appContext.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    }
    internal val voiceAttempts = newVoiceAttemptOwner() // the only holder of the mic: HubViewModelVoiceListen.kt

    internal var lanConfigServer: LanConfigServer? = null
    internal var lanServerPort: Int = com.glassplayer.tv.hub.data.defaultLanPort()
    /** On-TV approval gate for LAN key export; survives LAN server restarts. */
    internal val lanKeyExportConfirmation = com.glassplayer.tv.hub.data.LanKeyExportConfirmation()
    val lanKeyExportState: kotlinx.coroutines.flow.StateFlow<com.glassplayer.tv.hub.data.LanKeyExportConfirmation.State>
        get() = lanKeyExportConfirmation.state
    fun approveLanKeyExport(): String? = if (viewerAllows(KidsFeature.PHONE_KEY_EXPORT)) lanKeyExportConfirmation.approve() else null
    fun denyLanKeyExport() = lanKeyExportConfirmation.deny()
    fun expireLanKeyExport() { lanKeyExportConfirmation.currentState() }
    internal var lanServerJob: Job? = null
    internal val firstRun by lazy { createFirstRun() }
    internal var rdPollJob: Job? = null
    internal var traktPollJob: Job? = null
    internal var cloudOrderPollJob: Job? = null
    internal var appInBackground = false
    internal val lanLock = Any() // orders a late server start against stop
    internal val networkRecovery = NetworkRecovery()
    internal val playbackGeneration = PlaybackGeneration()
    internal val startSession = com.glassplayer.tv.PlaybackStartSession(nowMs = { System.nanoTime() / 1_000_000L })
    internal val offMain = OffMainReads()
    /** The viewer's current resolve. Replacing or clearing it drops any pending auto-reconnect. */
    internal var resolveJob: Job? = null
        set(value) {
            networkRecovery.cancel()
            field = value
        }
    /** Set while the system recognizer is covering for a failed OpenAI transcription. */
    internal var openAiSttFailed = false
    /** Lives as long as the ViewModel; dismissing voice deliberately leaves it alone. */
    internal val openAiKeyRejection = com.glassplayer.tv.hub.voice.OpenAiKeyRejection()
    internal fun openAiUsable(): Boolean =
        openAiKeyRejection.isUsable(keyStore.getCredentials().openAiApiKey)
    @Volatile private var homeRefreshJob: Job? = null
    internal var traktSyncJob: Job? = null
    internal val traktSyncs = SupervisorJob(scope.coroutineContext[Job]) // manual and after-tap syncs
    // Trakt scrobble state machine + Watch Next change tracking (see PlaybackPolicy.kt)
    internal var lastScrobbleAction: com.glassplayer.tv.ScrobbleAction? = null
    internal var lastScrobbleKey: String? = null
    internal var lastWatchNextPosMs: Long? = null
    internal var lastProgressEntry: WatchProgressEntry? = null
    // Scrobble HTTP calls run strictly in event order (pause can't land after a later start)
    internal val scrobbleQueue = com.glassplayer.tv.SerialTaskQueue(scope, kotlinx.coroutines.Dispatchers.IO)
    internal val scrobbleSender = com.glassplayer.tv.ScrobbleSender()
    // Manual-Next progress, committed only once the next episode resolves and launches
    internal var stagedNextProgress: com.glassplayer.tv.StagedNextProgress? = null
    private var continueWatchingRefreshJob: Job? = null
    internal var watchNextJob: Job? = null // the boundary reconcile: KidsStoredTitles.kt
    private var heroLogoJob: Job? = null
    internal var heroFactsJob: Job? = null
    internal val heroDetails = lruMap<String, MediaItemMeta>(64) // HubViewModelHeroFacts.kt
    private var providerLoadJob: Job? = null
    private var providerMoreJob: Job? = null
    private var posterGridMoreJob: Job? = null
    private val pageFailureNotice = PageFailureNotice()
    internal var detailJob: Job? = null
    internal var seasonJob: Job? = null; internal var seasonPreferredEpisode: Int? = null
    private val detailRefreshGate = DetailRefreshGate()
    internal var streamsJob: Job? = null
    internal var episodeStreamJob: Job? = null
    internal var introDbJob: Job? = null
    internal var playerMetadataJob: Job? = null
    internal var onlineSubtitlesJob: Job? = null
    private var personCreditsJob: Job? = null
    internal var collectionJob: Job? = null
    internal var radarCheckJob: Job? = null
    internal var newEpisodeCheckJob: Job? = null
    internal var recapJob: Job? = null
    internal var explainEndingJob: Job? = null
    internal var sceneJumpJob: Job? = null
    internal val playerActions = PlayerActionOwnership() // one-shot seek, replay, source switch, mic dialog
    internal var rdAccountJob: Job? = null
    internal var addonHealthJob: Job? = null
    internal var updateCheckJob: Job? = null
    internal var updateDownloadJob: Job? = null
    internal var openAiKeyTestJob: Job? = null
    internal var wifiSpeedTestJob: Job? = null
    internal var translateSubtitlesJob: Job? = null
    internal var aiChaptersJob: Job? = null
    internal var autoRescueSubJob: Job? = null
    internal var tasteDnaJob: Job? = null
    internal var preloadJob: Job? = null
    internal var trendingMoreJob: Job? = null
    internal val deckJobs = DeckJobSlots() // user-started and preload deck loads never cancel each other
    internal val browse = BrowseStore() // Browse tab: HubViewModelBrowse.kt
    internal var warmDetailReadOnlyJob: Job? = null
    internal var playFocusDwellJob: Job? = null
    internal val warmedSubtitleCache = ConcurrentHashMap<String, Pair<Long, File>>()
    @Volatile
    internal var warmedStreamKey: String? = null
    @Volatile
    internal var warmedStreamTopHash: String? = null
    @Volatile
    internal var warmedStreamStartedAtMs: Long = 0L
    @Volatile
    internal var inFlightWarmResolve: Deferred<ResolvedStreamResult?>? = null
    internal val prefetchedNextStreams = lruMap<String, List<RankedStream>>(8)
    internal val prefetchedNextStreamJobs = ConcurrentHashMap<String, Job>()
    internal val prefetchedNextResolved = lruMap<String, Deferred<ResolvedStreamResult?>>(4) { it.cancel() }
    internal var lastTasteDnaProfileId: String? = null
    internal var lastNewEpisodeCheckAtMs: Long = 0L
    internal var lastNewEpisodeCheckKey: String = ""
    private val shownSurpriseIds = LinkedHashSet<Int>()
    internal val providerPicksCache = lruMap<String, List<MediaItemMeta>>(24)
    internal var activePlayerChapters: List<MediaChapter> = emptyList()
    internal var activePlayerSrtPath: ForPlayback<String>? = null
    internal var lastVoiceRetry: ForPlayback<VoiceRetry>? = null
    internal val trackedOrderingIds = LinkedHashSet<String>()
    // Append-only log of deleted cloud ids. A list request hides only the ids appended after it started (mark = size before the call). Main-thread only.
    internal val deletedCloudIds = mutableListOf<String>()
    internal var placeholderAutoSkipCount: Int = 0
    internal val triedPlaceholderSourceIds = LinkedHashSet<String>()
    internal var onlineSubtitleCandidates: ForPlayback<List<OnlineSubtitleCandidate>>? = null
    internal var engineHandoffProvider: (() -> EngineHandoff)? = null
    @Volatile
    internal var livePlayerBridge: LivePlayerBridge? = null
    @Volatile
    internal var preferSystemSpeechRecognizer: Boolean = false
    @Volatile
    internal var lastCuratedInCloudKeys: Set<String> = emptySet()
    internal val kidsRatings = KidsRatings(appContext.filesDir) { tmdbClient } // Kids admission: KidsRatings.kt
    internal val profileGeneration = AtomicLong(0L); internal val viewerCuts = MutableStateFlow(0) // the nav host drops its outgoing screen

    internal val backStack = mutableListOf<HubRoute>(HubRoute.Home)
    internal val _currentRoute = MutableStateFlow<HubRoute>(HubRoute.Home)
    val currentRoute: StateFlow<HubRoute> = _currentRoute.asStateFlow()

    internal val _homeState = MutableStateFlow(HubHomeUiState())
    val homeState: StateFlow<HubHomeUiState> = _homeState.asStateFlow()

    internal val _watchlist = MutableStateFlow<List<WatchlistItem>>(emptyList())
    val watchlist: StateFlow<List<WatchlistItem>> = _watchlist.asStateFlow()

    internal val _searchState = MutableStateFlow(HubSearchUiState())
    val searchState: StateFlow<HubSearchUiState> = _searchState.asStateFlow()

    internal val _activeBrowseHeading = MutableStateFlow<String?>(null)
    val activeBrowseHeading: StateFlow<String?> = _activeBrowseHeading.asStateFlow()

    internal val searchSession = ProfileSearchSession(_searchState, _activeBrowseHeading)
    internal var searchJob: Job? by searchSession::searchJob
    private var searchMoreJob: Job? by searchSession::searchMoreJob
    private var searchPaginationSource: SearchPaginationSource? by searchSession::pagination
    internal var voiceTranscriptJob: Job? by searchSession::voiceTranscriptJob

    internal val _detailState = MutableStateFlow(HubDetailUiState())
    val detailState: StateFlow<HubDetailUiState> = _detailState.asStateFlow()

    internal val _currentAvailableStreams = MutableStateFlow<List<ScraperStream>>(emptyList())
    val currentAvailableStreams: StateFlow<List<ScraperStream>> = _currentAvailableStreams.asStateFlow()

    internal val _cloudState = MutableStateFlow(RdCloudUiState())
    val cloudState: StateFlow<RdCloudUiState> = _cloudState.asStateFlow()

    private val detectedDisplayHdr: HdrMode by lazy {
        DisplayCapabilities.detectCurrentDisplayHdr(appContext)
    }

    fun effectiveDolbyVisionSupport(creds: HubCredentials = keyStore.getCredentials()): Boolean =
        DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.fromKey(creds.hdrMode), detectedDisplayHdr)

    fun effectiveHdr10PlusSupport(creds: HubCredentials = keyStore.getCredentials()): Boolean =
        TvProfile.resolveHdr10PlusSupport(HdrMode.fromKey(creds.hdrMode), TvProfile.current(appContext))

    internal var watchPartyClient = WatchPartyClient() // var: tests put a fake transport behind it
    @Volatile
    internal var suppressWatchPartyBroadcastUntilMs: Long = 0L
    internal val _watchPartyState = MutableStateFlow(WatchPartyState())
    val watchPartyState: StateFlow<WatchPartyState> = _watchPartyState.asStateFlow()

    internal val _settingsState = MutableStateFlow(HubSettingsUiState())
    val settingsState: StateFlow<HubSettingsUiState> = _settingsState.asStateFlow()

    internal val _voiceAmplitude = MutableStateFlow(0f)
    val voiceAmplitude: StateFlow<Float> = _voiceAmplitude.asStateFlow()

    internal val _speechFallbackNonce = MutableStateFlow(0L) // the attempt waiting for Google's screen
    val speechFallbackNonce: StateFlow<Long> = _speechFallbackNonce.asStateFlow()

    internal val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow(); private var toastExpiry: Job? = null

    internal val _pendingSceneSeekSec = MutableStateFlow<Double?>(null)
    val pendingSceneSeekSec: StateFlow<Double?> = _pendingSceneSeekSec.asStateFlow()

    internal val _externalSkipSegments = MutableStateFlow<List<SkippableSegment>>(emptyList())
    val externalSkipSegments: StateFlow<List<SkippableSegment>> = _externalSkipSegments.asStateFlow()

    internal val _onlineSubtitles = MutableStateFlow<List<OnlineSubtitleOption>>(emptyList())
    val onlineSubtitles: StateFlow<List<OnlineSubtitleOption>> = _onlineSubtitles.asStateFlow()

    internal val _isSearchingOnlineSubtitles = MutableStateFlow(false)
    val isSearchingOnlineSubtitles: StateFlow<Boolean> = _isSearchingOnlineSubtitles.asStateFlow()

    internal val _radarItems = MutableStateFlow<List<QualityRadarItem>>(emptyList())
    val radarItems: StateFlow<List<QualityRadarItem>> = _radarItems.asStateFlow()

    internal val _collectionInfo = MutableStateFlow<CollectionInfo?>(null)
    val collectionInfo: StateFlow<CollectionInfo?> = _collectionInfo.asStateFlow()

    internal val _newEpisodeBadges = MutableStateFlow<Map<Int, String>>(emptyMap())
    val newEpisodeBadges: StateFlow<Map<Int, String>> = _newEpisodeBadges.asStateFlow()

    internal val _surprisePick = MutableStateFlow<MediaItemMeta?>(null)
    val surprisePick: StateFlow<MediaItemMeta?> = _surprisePick.asStateFlow()

    internal val _profiles = MutableStateFlow<List<UserProfile>>(emptyList())
    val profiles: StateFlow<List<UserProfile>> = _profiles.asStateFlow()

    internal val _activeProfile = MutableStateFlow(
        UserProfile(id = "default", name = com.glassplayer.tv.hub.data.ProfileStore.DEFAULT_PROFILE_NAME, avatarColorHex = 0xFF4A90E2L)
    )
    val activeProfile: StateFlow<UserProfile> = _activeProfile.asStateFlow()
    init { VersionProfileScope.bind(activeProfile) } // per-profile versions filters/view (D4 M2)

    internal val recentSearchStore = com.glassplayer.tv.hub.data.RecentSearchStore.from(appContext)
    /** The active profile's recent searches, newest first, for the "Recent" chips on an empty Search screen. */
    val recentSearches: StateFlow<List<String>> = recentSearchStore.recents
    init { scope.launch { _activeProfile.collect { recentSearchStore.show(it.id, hidden = it.isKids && !kidsAllows(KidsFeature.RECENT_SEARCHES)) } } }

    /** True only after a PIN-verified switch, or while the active profile has no PIN. Not tied to picker visibility. */
    @Volatile
    internal var launchAuthenticated: Boolean = true

    internal val _showProfilePickerOnLaunch = MutableStateFlow(false)
    val showProfilePickerOnLaunch: StateFlow<Boolean> = _showProfilePickerOnLaunch.asStateFlow()

    internal val _rdAccountInfo = MutableStateFlow<RdAccountInfo?>(null)
    val rdAccountInfo: StateFlow<RdAccountInfo?> = _rdAccountInfo.asStateFlow()

    internal val _addonHealth = MutableStateFlow<List<AddonHealthStatus>>(emptyList())
    val addonHealth: StateFlow<List<AddonHealthStatus>> = _addonHealth.asStateFlow()

    internal val _isCheckingAddons = MutableStateFlow(false)
    val isCheckingAddons: StateFlow<Boolean> = _isCheckingAddons.asStateFlow()

    internal val _availableUpdate = MutableStateFlow<AppUpdateInfo?>(null)
    val availableUpdate: StateFlow<AppUpdateInfo?> = _availableUpdate.asStateFlow()

    internal val _updateDismissed = MutableStateFlow(false)
    val updateDismissed: StateFlow<Boolean> = _updateDismissed.asStateFlow()

    internal val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    internal val _updateDownloadProgress = MutableStateFlow<Int?>(null)
    val updateDownloadProgress: StateFlow<Int?> = _updateDownloadProgress.asStateFlow()

    internal val _openAiKeyTestStatus = MutableStateFlow<KeyTestStatus?>(null)
    val openAiKeyTestStatus: StateFlow<KeyTestStatus?> = _openAiKeyTestStatus.asStateFlow()

    internal val _isTestingOpenAiKey = MutableStateFlow(false)
    val isTestingOpenAiKey: StateFlow<Boolean> = _isTestingOpenAiKey.asStateFlow()

    internal val _measuredWifiMbps = MutableStateFlow(playerPrefs.measuredWifiMbps)
    val measuredWifiMbps: StateFlow<Int> = _measuredWifiMbps.asStateFlow()

    internal val _isTestingWifiSpeed = MutableStateFlow(false)
    val isTestingWifiSpeed: StateFlow<Boolean> = _isTestingWifiSpeed.asStateFlow()

    internal val _hiddenKeys = MutableStateFlow<Set<String>>(emptySet())
    val hiddenKeys: StateFlow<Set<String>> = _hiddenKeys.asStateFlow()

    internal val _watchedKeys = MutableStateFlow<Set<String>>(emptySet())
    val watchedKeys: StateFlow<Set<String>> = _watchedKeys.asStateFlow()

    internal val _whatDidTheySayNonce = MutableStateFlow(0)
    val whatDidTheySayNonce: StateFlow<Int> = _whatDidTheySayNonce.asStateFlow()

    internal val _isTranslatingSubtitles = MutableStateFlow(false)
    val isTranslatingSubtitles: StateFlow<Boolean> = _isTranslatingSubtitles.asStateFlow()

    internal val _aiChapters = MutableStateFlow<List<MediaChapter>>(emptyList())
    val aiChapters: StateFlow<List<MediaChapter>> = _aiChapters.asStateFlow()

    internal val _isGeneratingAiChapters = MutableStateFlow(false)
    val isGeneratingAiChapters: StateFlow<Boolean> = _isGeneratingAiChapters.asStateFlow()

    internal val _tasteDnaTitle = MutableStateFlow<String?>(null)
    val tasteDnaTitle: StateFlow<String?> = _tasteDnaTitle.asStateFlow()

    internal val _tasteDnaItems = MutableStateFlow<List<MediaItemMeta>>(emptyList())
    val tasteDnaItems: StateFlow<List<MediaItemMeta>> = _tasteDnaItems.asStateFlow()


    private var connectivityRetry: ConnectivityRetry? = null

    private val healHandlerLazy = lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val healHandler by healHandlerLazy
    private val homeSelfHeal = HomeSelfHeal(
        needsHeal = { _homeState.value.hasNetworkError },
        refresh = { refreshHome() },
        scheduler = object : HealScheduler {
            override fun postDelayed(delayMs: Long, task: () -> Unit) {
                cancel()
                healHandler.postDelayed({ task() }, delayMs)
            }

            override fun cancel() {
                if (healHandlerLazy.isInitialized()) healHandler.removeCallbacksAndMessages(null)
            }
        },
        onExhaustedChanged = { v -> _homeState.update { it.copy(autoRetriesExhausted = v) } },
        screenOn = runCatching {
            (appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive
        }.getOrNull() ?: true
    )
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: android.content.Intent?) {
            when (intent?.action) {
                android.content.Intent.ACTION_SCREEN_ON -> homeSelfHeal.onScreen(true)
                android.content.Intent.ACTION_SCREEN_OFF -> homeSelfHeal.onScreen(false)
            }
        }
    }

    fun onAppResumed() {
        reconcileStoredViewer()
        appInBackground = false; homeSelfHeal.onForeground(); resumeCloudPollingIfPending(); onAppResumedTraktSync()
    }

    internal val voiceDelegate: VoiceHubDelegate = createVoiceHubDelegate()

    val voiceController = VoiceSessionController(
        intentClient = openAiClient,
        delegate = voiceDelegate,
        words = { voiceWords(appContext) }
    ).also { it.refusal = { neutralVoiceRefusal() } }
    val voiceState: StateFlow<VoiceSessionState> = voiceController.state

    init {
        val loadedProfiles = profileStore.getProfiles()
        val active = profileStore.getActiveProfile()
        _profiles.value = loadedProfiles
        _activeProfile.value = active
        watchProgressStore.setActiveProfileId(active.id)
        val withinGrace = profileStore.isPinGraceActive()
        launchAuthenticated = ProfilePinPolicy.initialLaunchAuthenticated(active.hasPin, withinGrace)
        if (ProfilePinPolicy.shouldShowPickerAtLaunch(loadedProfiles.size, active.hasPin, withinGrace)) {
            _showProfilePickerOnLaunch.value = true
            navigateTo(HubRoute.Profiles)
        }
        refreshHome()
        if (active.isKids || active.hasPin) reconcileWatchNext() // earlier run's rows: emptied if locked, else restored
        connectivityRetry = ConnectivityRetry(
            appContext,
            shouldRetry = { true }, // HomeSelfHeal owns the "is it needed" gate
            retry = { homeSelfHeal.trigger() }
        ).also { it.start() }
        runCatching {
            val filter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_ON)
                addAction(android.content.Intent.ACTION_SCREEN_OFF)
            }
            androidx.core.content.ContextCompat.registerReceiver(
                appContext, screenReceiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        checkForAppUpdate(forceRefresh = false)
        // Keep Phone Companion / LAN server lightly reachable for /remote & /play
        startLanConfigServer()
        startSourceConfigSync()
        startKidsRatings()
        followStoredViewer() // ViewerReconcile.kt
    }

    // --- Navigation ---

    internal fun cancelPlayerBackgroundJobs() {
        stagedNextProgress = null // leaving the player: a stale staged Next must never commit later
        bingeGuard.reset(); playbackWatchClock.reset() // exit save already read watchedMs by value
        // True exit only (both call sites are Player -> non-Player); Player -> Player hand-offs never reach here.
        sleepTimerClock.cancel()
        resolveJob?.cancel()
        resolveJob = null
        dropPlaybackState(keepTitleData = false)
        invalidatePlayerActions()
        activePlayerSrtPath = null
    }

    /** One-shot "land on this category" request read by the Settings route (see openSettingsAtPhoneSetup). */
    internal val pendingSettingsCategory = PendingSettingsCategory()

    fun navigateTo(target: HubRoute) {
        // Single PIN choke point: every caller (voice, LAN, deep link, UI, auto-play) lands here.
        if (!ProfilePinPolicy.isRouteAllowed(target, _activeProfile.value.hasPin, launchAuthenticated)) {
            _showProfilePickerOnLaunch.value = true
            return
        }
        if (backStack.lastOrNull() == target || (target == HubRoute.Cloud && !viewerAllows(KidsFeature.CLOUD))) return
        if (!mayOpen(target)) return
        val route = if (target is HubRoute.Player) {
            val previous = (backStack.lastOrNull() as? HubRoute.Player)?.session
            if (playbackGeneration.isAlreadyBound(previous, target.session)) return
            if (previous != null) cancelPendingVoiceLookups() // asked over the playback being replaced
            commitStagedNextProgress(previous, target.session)
            HubRoute.Player(
                gateNextEpisode(playbackGeneration.bind(previous, target.session)).also {
                    trackViewerPlayback(it.playbackId)
                    bindPlayerState(it)
                }
            )
        } else {
            target
        }
        if (backStack.lastOrNull() is HubRoute.Detail && route !is HubRoute.Player && route !is HubRoute.Detail) {
            recapJob?.cancel()
            explainEndingJob?.cancel()
            cancelDetailWarmUp()
        }
        if (_currentRoute.value is HubRoute.Player && route !is HubRoute.Player) {
            if (backStack.lastOrNull() is HubRoute.Player) {
                backStack.removeAt(backStack.lastIndex)
            }
            cancelPlayerBackgroundJobs()
        }
        when {
            route == HubRoute.Home -> {
                backStack.clear()
                backStack.add(HubRoute.Home)
            }
            route is HubRoute.Player && backStack.lastOrNull() is HubRoute.Player -> {
                // Replace current Player entry so Auto-Play Next Episode / Switch Source doesn't pile up history.
                backStack[backStack.lastIndex] = route
            }
            else -> backStack.add(route)
        }
        showRoute(route)
        when (route) {
            HubRoute.Home, HubRoute.Library -> refreshContinueWatchingAndCreds()
            is HubRoute.Detail -> loadDetails(route.meta)
            HubRoute.Cloud -> refreshCloudTorrents()
            HubRoute.Settings -> {
                refreshCredentials()
                checkAddonsHealth()
            }
            HubRoute.Profiles -> loadProfilePicker(_profiles)
            HubRoute.Search -> Unit
            is HubRoute.Player -> {
                if (lanConfigServer?.isRunning != true) {
                    startLanConfigServer()
                }
            }
            else -> Unit
        }
    }

    fun openDeepLink(mediaType: String, tmdbId: Int) {
        val normalized = if (mediaType.equals("tv", ignoreCase = true)) "tv" else "movie"
        if (ProfilePinPolicy.deepLinkDecision(
                launchAuthenticated = launchAuthenticated,
                activeProfileHasPin = _activeProfile.value.hasPin
            ) == ProfilePinPolicy.DeepLinkDecision.DEFER_UNTIL_PROFILE_UNLOCKED
        ) {
            // Never bypass the PIN gate, even after the picker was dismissed. Queue only while
            // the picker can still unlock it; otherwise drop.
            pendingDeepLink = if (ProfilePinPolicy.shouldQueueDeferred(_showProfilePickerOnLaunch.value)) {
                normalized to tmdbId
            } else null
            return
        }
        _showProfilePickerOnLaunch.value = false
        openRatedDetail(MediaItemMeta(tmdbId = tmdbId, mediaType = normalized, title = str(R.string.home_loading)))
    }

    internal var pendingDeepLink: Pair<String, Int>? = null

    private fun applyPendingDeepLink(switchedViaPicker: Boolean) {
        val link = pendingDeepLink ?: return
        pendingDeepLink = null
        if (ProfilePinPolicy.applyPendingAfterPickerClose(switchedViaPicker, _activeProfile.value.hasPin)) {
            openDeepLink(link.first, link.second)
        }
    }

    // --- Multi-Profile, PIN Lock & Kids Mode ---

    /** True while "Continue"/Back must not open Home because the active profile has an unverified PIN. */
    fun continueRequiresPin(): Boolean =
        ProfilePinPolicy.continueRequiresPin(_activeProfile.value.hasPin, launchAuthenticated)

    fun dismissProfilePickerOnLaunch() {
        if (!ProfilePinPolicy.canDismissPicker(_activeProfile.value.hasPin, launchAuthenticated)) {
            return // keep the picker; the PIN must be entered first (unlockActiveProfile)
        }
        _showProfilePickerOnLaunch.value = false
        if (_currentRoute.value == HubRoute.Profiles) {
            if (!navigateBack()) {
                navigateTo(HubRoute.Home)
            }
        }
        applyPendingDeepLink(switchedViaPicker = false)
    }

    /** Verifies the active profile's PIN for the launch picker's "Continue as ..." and opens Home. */
    fun unlockActiveProfile(pin: String): Boolean {
        val active = _activeProfile.value
        if (active.hasPin && !verifyProfilePin(active.id, pin)) return false
        openUnlocked {
            if (_currentRoute.value == HubRoute.Profiles && !navigateBack()) navigateTo(HubRoute.Home)
        }
        return true
    }

    private fun openUnlocked(leavePicker: () -> Unit) {
        launchAuthenticated = true; reconcileWatchNext() // the locked launch emptied the launcher rows
        _showProfilePickerOnLaunch.value = false
        leavePicker()
        applyPendingDeepLink(switchedViaPicker = true)
    }

    internal val pinAttemptLimiter = PinAttemptLimiter.forFilesDir(appContext.filesDir) // shared with the external gate

    /** Remaining PIN lockout for a profile in ms (0 = not locked). */
    fun pinLockoutRemainingMs(profileId: String): Long = pinAttemptLimiter.remainingLockMs(profileId)

    /** Budgeted PIN check: locked profiles are rejected without consulting the store. */
    private fun verifyPinLimited(profileId: String, attempt: String): Boolean =
        pinAttemptLimiter.attempt(profileId) { profileStore.verifyPin(profileId, attempt) }.verified
            .also { if (it) profileStore.recordPinUnlock(profileId) }

    fun verifyProfilePin(profileId: String, pin: String): Boolean {
        val attempt = pin.trim()
        if (attempt.length != 4 || !attempt.all { it.isDigit() }) return false
        return verifyPinLimited(profileId, attempt)
    }

    internal fun cancelProfileScopedJobs() {
        homeSelfHeal.reset() // every viewer change passes through here
        homeRefreshJob?.cancel()
        traktSyncJob?.cancel(); traktSyncs.cancelChildren() // also Sync now and the after-tap sync
        continueWatchingRefreshJob?.cancel()
        heroLogoJob?.cancel()
        heroFactsJob?.cancel()
        heroDetails.clear() // fetched for the previous viewer, in their language
        resolveJob?.cancel()
        startSession.cancel()
        networkRecovery.cancel()
        providerLoadJob?.cancel()
        providerMoreJob?.cancel()
        posterGridMoreJob?.cancel()
        dismissVoiceImpl() // mic, system recognizer and conversation too: a late transcript is the old viewer's
        searchSession.endForViewerChange()
        personCreditsJob?.cancel()
        detailJob?.cancel()
        seasonJob?.cancel()
        streamsJob?.cancel()
        episodeStreamJob?.cancel()
        collectionJob?.cancel()
        recapJob?.cancel()
        explainEndingJob?.cancel()
        radarCheckJob?.cancel()
        newEpisodeCheckJob?.cancel()
        tasteDnaJob?.cancel()
        preloadJob?.cancel()
        trendingMoreJob?.cancel()
        deckJobs.cancelAll()
        browse.cancel()
        rdAccountJob?.cancel()
        cancelDetailWarmUp()
    }

    fun switchProfile(profileId: String, pinAttempt: String? = null): Boolean =
        switchTarget(profileId, pinAttempt)?.let { enterProfile(it) } ?: false // KidsPinRules.kt

    /** The one switch, for an already authorized target: from [switchProfile] or [selectCreated]. */
    private fun enterProfile(target: UserProfile): Boolean {
        if (ProfilePinPolicy.isUnlockOfActive(target.id, _activeProfile.value.id) && profileStore.getActiveProfile().id == target.id) {
            openUnlocked { navigateTo(HubRoute.Home) }
            return true
        }
        val leavingKids = exitGuarded() && !target.isKids // KidsPinRules.kt
        val switched = profileStore.setActiveProfile(target.id) ?: return false
        launchAuthenticated = true // PIN (if any) was verified by the caller
        if (switched.hasPin && !leavingKids) profileStore.recordPinUnlock(switched.id) // leaving Kids: no grace window
        playbackWatchClock.reset() // the previous viewer's watched time is never credited to this one
        watchProgressStore.setActiveProfileId(switched.id)
        _profiles.value = profileStore.getProfiles()
        _activeProfile.value = switched
        crossViewerBoundary(clearWatched = true, keepPlayer = false)
        shownSurpriseIds.clear()
        _rdAccountInfo.value = null
        _showProfilePickerOnLaunch.value = false
        navigateTo(HubRoute.Home)
        refreshHome()
        refreshCredentials()
        showToast(str(R.string.player_toast_switched_to, switched.name))
        return true
    }

    /** Picker "Add profile": [createProfile] authorizes, then the new profile is entered without a second PIN. */
    internal fun createAndSelectProfile(name: String, avatarColorHex: Long, isKids: Boolean, adultPin: String?): Boolean {
        val viewerId = _activeProfile.value.id
        return selectCreated(viewerId, createProfile(name, avatarColorHex, isKids, adultPin).id)
    }

    private fun selectCreated(viewerId: String, createdId: String): Boolean {
        val created = profileStore.getProfiles().firstOrNull { it.id == createdId } ?: return false
        return _activeProfile.value.id == viewerId && enterProfile(created)
    }

    fun createProfile(name: String, avatarColorHex: Long, isKids: Boolean, adultPin: String? = null): UserProfile {
        if (!authorizeProfileCreation(isKids, adultPin)) throw AdultPinRequiredException() // KidsPinRules.kt
        val created = profileStore.createProfile(name, avatarColorHex, isKids)
        _profiles.value = profileStore.getProfiles()
        showToast(str(R.string.home_toast_profile_created, created.name))
        return created
    }

    fun toggleProfileKidsMode(profileId: String, currentPin: String? = null, adultPin: String? = null): Boolean {
        val current = kidsToggleTarget(profileId, currentPin, adultPin) ?: return false // KidsPinRules.kt
        val updated = profileStore.updateProfile(current.id, isKids = !current.isKids) ?: return false
        _profiles.value = profileStore.getProfiles()
        if (_activeProfile.value.id == updated.id) {
            _activeProfile.value = updated
            crossViewerBoundary(clearWatched = false, keepPlayer = true)
            refreshHome()
        }
        showToast(str(if (updated.isKids) R.string.home_toast_kids_on else R.string.home_toast_kids_off, updated.name))
        return true
    }

    fun setProfilePin(profileId: String, pin4Digits: String?, currentPin: String? = null, adultPin: String? = null): Boolean {
        val id = pinChangeTarget(profileId, currentPin, adultPin)?.id ?: return false // KidsPinRules.kt
        if (pin4Digits.isNullOrBlank()) {
            profileStore.clearPin(id)
            showToast(str(R.string.home_toast_pin_cleared))
        } else {
            val saved = runCatching { profileStore.setPin(id, pin4Digits) }
                .onSuccess { showToast(str(R.string.home_toast_pin_saved)) }
                .onFailure { showToast(str(R.string.home_toast_pin_format)) }
            if (saved.isFailure) return false
        }
        _profiles.value = profileStore.getProfiles()
        _activeProfile.value = republishedViewer(_profiles.value) // KidsPinRules.kt
        // The caller was authorized above; keep the launch authenticated if this is the active profile.
        if (_activeProfile.value.id == id) { launchAuthenticated = true; reconcileWatchNext() }
        return true
    }

    fun deleteProfile(profileId: String, currentPin: String? = null, adultPin: String? = null): Boolean {
        val id = deletionTarget(profileId, currentPin, adultPin)?.id ?: return false // KidsPinRules.kt
        val wasActive = _activeProfile.value.id == id
        val deleted = profileStore.deleteProfile(id)
        if (!deleted) {
            showToast(str(R.string.home_toast_main_profile))
            return false
        }
        pinAttemptLimiter.reset(id); recentSearchStore.clear(id)
        if (!wasActive) { // the viewer did not change: nothing running is touched
            _profiles.value = profileStore.getProfiles()
            showToast(str(R.string.home_toast_profile_deleted, _activeProfile.value.name))
            return true
        }
        val active = profileStore.getActiveProfile()
        playbackWatchClock.reset() // the deleted viewer's watched time is never credited to the next one
        watchProgressStore.setActiveProfileId(active.id)
        _profiles.value = profileStore.getProfiles()
        launchAuthenticated = ProfilePinPolicy.initialLaunchAuthenticated(active.hasPin) // locked before published
        _activeProfile.value = active
        crossViewerBoundary(clearWatched = true, keepPlayer = false)
        if (ProfilePinPolicy.mustRelockAfterActiveChange(active.hasPin, launchAuthenticated)) {
            // Deletion auto-activated a PIN-protected profile nobody unlocked: re-show the picker and
            // drop every earlier route so Back can never reach the locked profile's screens.
            _showProfilePickerOnLaunch.value = true
            backStack.clear()
            backStack.add(HubRoute.Profiles)
            showRoute(HubRoute.Profiles)
        }
        refreshHome()
        refreshCredentials()
        refreshContinueWatchingAndCreds() // reconciles Watch Next for the new active profile
        showToast(str(R.string.home_toast_profile_deleted, active.name))
        return true
    }

    // --- Hidden / Not Interested Items ---

    internal fun isMetaHidden(meta: MediaItemMeta, hidden: Set<String>): Boolean =
        HubViewModel.isMetaHidden(meta, hidden)

    fun hideFromDiscovery(tmdbId: Int, mediaType: String) {
        val gen = profileGeneration.get()
        val writeProfileId = _activeProfile.value.id // captured on the calling thread
        scope.launch(Dispatchers.IO) {
            if (profileGeneration.get() != gen) return@launch
            if (!watchProgressStore.hideItem(tmdbId, mediaType, writeProfileId)) return@launch
            val updatedHidden = watchProgressStore.getHiddenKeys()
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen) return@withContext
                _hiddenKeys.value = updatedHidden
                _homeState.update { state ->
                    val filteredMovies = state.trendingMovies.filterNot { isMetaHidden(it, updatedHidden) }
                    val filteredShows = state.trendingShows.filterNot { isMetaHidden(it, updatedHidden) }
                    val filteredPicks = state.providerPicks.filterNot { isMetaHidden(it, updatedHidden) }
                    val nextHero = state.heroMeta?.takeUnless { isMetaHidden(it, updatedHidden) }
                        ?: filteredMovies.firstOrNull()
                        ?: filteredShows.firstOrNull()
                    state.copy(
                        trendingMovies = filteredMovies,
                        trendingShows = filteredShows,
                        providerPicks = filteredPicks,
                        heroMeta = nextHero
                    )
                }
                fetchHeroLogoIfNeeded(_homeState.value.heroMeta)
                showToast(str(R.string.home_toast_hidden))
                if ((_currentRoute.value as? HubRoute.Detail)?.meta?.tmdbId == tmdbId) {
                    navigateBack()
                }
            }
        }
    }


    fun navigateBack(): Boolean {
        if (startSession.swallowRepeatedBack()) return true // a double press must not close the page behind
        if (backStack.size <= 1) return false
        if (_currentRoute.value == HubRoute.Profiles &&
            !ProfilePinPolicy.canDismissPicker(_activeProfile.value.hasPin, launchAuthenticated)
        ) {
            return false // system Back must not open Home under a locked PIN profile
        }
        // Back must never reveal a non-picker route while the active profile is locked.
        if (!ProfilePinPolicy.isRouteAllowed(
                backStack[backStack.lastIndex - 1], _activeProfile.value.hasPin, launchAuthenticated
            )
        ) {
            _showProfilePickerOnLaunch.value = true
            return false
        }
        if (resolveJob?.isActive == true) { // a resolve in flight must not open the player after the user left
            resolveJob?.cancel()
            resolveJob = null
            startSession.cancel()
            _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
        }
        val popped = backStack.removeAt(backStack.lastIndex)
        if (popped is HubRoute.Player) {
            startSession.cancel()
            cancelPlayerBackgroundJobs()
        }
        if (popped is HubRoute.Detail) {
            collectionJob?.cancel()
            recapJob?.cancel()
            explainEndingJob?.cancel()
            _collectionInfo.value = null
            cancelDetailWarmUp()
        }
        val top = backStack.last()
        showRoute(top)
        when (top) {
            HubRoute.Home, HubRoute.Library -> refreshContinueWatchingAndCreds()
            is HubRoute.Detail -> {
                if (!_detailState.value.isTitle(top.meta)) {
                    loadDetails(top.meta)
                } else {
                    refreshDetailWatchlistAndProgress()
                }
            }
            else -> Unit
        }
        return true
    }

    fun showToast(message: String, durationMs: Long = 3_200L) {
        _toastMessage.value = message
        toastExpiry?.cancel() // an older timer must not clear a newer, identical message
        toastExpiry = scope.launch { delay(durationMs); _toastMessage.value = null }
    }

    // --- Watchlist & Continue Watching ---

    fun toggleWatchlist(item: WatchlistItem) {
        val admitted = admitsWatchlistAdd(item) // tap time, like the viewer, profile and login below
        val item = item.copy(localOnly = _activeProfile.value.isKids) // a Kids tap never reaches Trakt
        val viewer = viewerStamp()
        _detailState.update { state ->
            val detailMeta = state.meta
            if (detailMeta != null &&
                detailMeta.tmdbId == item.tmdbId &&
                detailMeta.mediaType.equals(item.mediaType, ignoreCase = true)
            ) {
                state.copy(isInWatchlist = !state.isInWatchlist)
            } else {
                state
            }
        }
        val writeProfileId = _activeProfile.value.id // captured on the calling thread
        val gen = profileGeneration.get()
        val login = traktLogin.generation // captured at tap time too
        scope.launch(Dispatchers.IO) {
            val saved = watchlistSync.toggle(item, writeProfileId, login) { adding -> viewer.isCurrent() && (admitted || !adding) }
                ?: return@launch withContext(Dispatchers.Main.immediate) { if (profileGeneration.get() == gen) watchlistTapUnchanged(admitted) }
            val updated = watchProgressStore.getWatchlist()
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen) return@withContext
                _watchlist.value = updated
                val detailMeta = _detailState.value.meta
                if (detailMeta != null &&
                    detailMeta.tmdbId == item.tmdbId &&
                    detailMeta.mediaType.equals(item.mediaType, ignoreCase = true)
                ) {
                    _detailState.update { it.copy(isInWatchlist = saved) }
                }
                showToast(str(if (saved) R.string.home_toast_list_added else R.string.home_toast_list_removed))
            }
            if (mayUseTrakt(_activeProfile.value)) scope.launch(traktSyncs + Dispatchers.IO) { syncWatchlist(login) }
        }
    }

    internal fun computeWatchedKeys(): Set<String> {
        val entries = watchProgressStore.getAllEntries()
        val byTitle = entries.groupBy { "${it.mediaType.lowercase()}:${it.tmdbId}" }
        val result = LinkedHashSet<String>()
        for ((key, titleEntries) in byTitle) {
            if (key.startsWith("movie:")) {
                if (titleEntries.any { it.isCompleted }) result += key
            } else {
                // For TV series, only treat the show as watched when explicitly marked watched
                // at the series level (season == null) or every tracked episode is completed.
                val seriesCompleted = titleEntries.any { it.season == null && it.isCompleted }
                val allTrackedCompleted = titleEntries.isNotEmpty() && titleEntries.all { it.isCompleted }
                if (seriesCompleted || allTrackedCompleted) result += key
            }
        }
        return result
    }

    fun removeContinueWatching(tmdbId: Int, mediaType: String) {
        val gen = profileGeneration.get()
        val profileId = _activeProfile.value.id
        val isKids = _activeProfile.value.isKids
        val login = traktLogin.generation // the queued delete belongs to this login, not to a later one
        scope.launch(Dispatchers.IO) {
            com.glassplayer.tv.hub.data.publishContinueWatchingRemoval(
                remove = {
                    com.glassplayer.tv.hub.data.removeFromContinueWatchingEverywhere(
                        watchProgressStore, tmdbId, mediaType, profileId, isKids,
                        submitTrakt = scrobbleQueue::submit // after any pending pause/stop, which would recreate the item
                    ) {
                        if (profileGeneration.get() == gen) {
                            traktSession.callOrNull(login) { watchProgressStore.trakt.removePlayback(tmdbId, mediaType, it) }
                        }
                    }
                },
                load = {
                    WatchNextPublisher.removeWatchNext(appContext, profileId, tmdbId, mediaType) {
                        profileGeneration.get() == gen && _activeProfile.value.id == profileId
                    }
                    watchProgressStore.getContinueWatching() to computeWatchedKeys()
                },
                publishOn = Dispatchers.Main.immediate,
                stillCurrent = { profileGeneration.get() == gen }
            ) { (cw, watched) ->
                _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw) }
                val detailMeta = _detailState.value.meta
                if (detailMeta != null && detailMeta.tmdbId == tmdbId && detailMeta.mediaType.equals(mediaType, ignoreCase = true)) {
                    refreshDetailWatchlistAndProgress() // the Resume label follows the removal
                }
                showToast(str(R.string.home_toast_cw_removed))
            }
        }
    }

    fun removeFromContinueWatching(meta: MediaItemMeta) = removeContinueWatching(meta.tmdbId, meta.mediaType)

    fun markAsWatched(meta: MediaItemMeta) {
        val gen = profileGeneration.get()
        val profileId = _activeProfile.value.id
        scope.launch(Dispatchers.IO) {
            watchProgressStore.markTitleWatched(meta, expectedProfileId = profileId)
            WatchNextPublisher.removeWatchNext(appContext, profileId, meta.tmdbId, meta.mediaType) {
                profileGeneration.get() == gen && _activeProfile.value.id == profileId
            }
            val cw = watchProgressStore.getContinueWatching()
            val watched = computeWatchedKeys()
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen) return@withContext; _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw) }
                val detailMeta = _detailState.value.meta
                if (detailMeta != null &&
                    detailMeta.tmdbId == meta.tmdbId &&
                    detailMeta.mediaType.equals(meta.mediaType, ignoreCase = true)
                ) {
                    refreshDetailWatchlistAndProgress()
                }
                showToast(str(R.string.home_toast_marked_watched))
            }
        }
    }

    // --- Home & Offline Cache ---

    fun refreshContinueWatchingAndCreds() {
        val gen = profileGeneration.get()
        val viewer = viewerStamp(); val kids = _activeProfile.value.isKids
        val watchNextProfileId = _activeProfile.value.id
        continueWatchingRefreshJob?.cancel()
        continueWatchingRefreshJob = scope.launch(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            val cw = watchProgressStore.getContinueWatching()
            val wl = watchProgressStore.getWatchlist()
            val radar = watchProgressStore.getRadarItems()
            val hidden = watchProgressStore.getHiddenKeys()
            val watched = computeWatchedKeys()
            if (profileGeneration.get() != gen) return@launch
            // Full reconcile (also when empty) so another profile's rows never linger.
            syncWatchNext(watchNextProfileId, viewer, kids, cw)
            withContext(Dispatchers.Main.immediate) {
                if (profileGeneration.get() != gen) return@withContext
                _watchlist.value = wl
                _radarItems.value = radar.takeIf { viewerAllows(KidsFeature.RADAR) }.orEmpty()
                _hiddenKeys.value = hidden
                _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw, credentials = traktLogin.overlay(creds)) }
                _settingsState.update { it.copy(credentials = traktLogin.overlay(creds)) }
                if (creds.hasRdAuth) refreshRdAccountStatus(forceRefresh = false)
            }
        }
    }


    fun pickSurprise() {
        val pick = surpriseCandidate()
        if (pick == null) showToast(str(R.string.home_toast_catalog_loading)) else _surprisePick.value = pick
    }

    /** The Surprise Me pool. Browse's "Just play" passes [allowWatched] = false, so it never repeats a watched title. */
    internal fun surpriseCandidate(excludedKeys: Set<String> = emptySet(), allowWatched: Boolean = true): MediaItemMeta? {
        val state = _homeState.value
        val hidden = _hiddenKeys.value
        val watchedKeys = _watchedKeys.value
        val inProgressIds = state.continueWatching.mapTo(HashSet()) { it.tmdbId }
        val forYouItems = state.spatialDeckItems["for_you"].orEmpty()
        val extraDeckItems = state.spatialDeckItems
            .filterKeys { it != "for_you" }
            .values
            .flatten()
        // Kids: the pool is built only from admitted data (strict, so even a stray unrated title can't be picked).
        val basePool = admit(kidsStamped(forYouItems + state.trendingMovies + state.providerPicks.filter { it.isMovie } + extraDeckItems), _activeProfile.value, AdmitSource.RAW)
            .filter { !isMetaHidden(it, hidden) }
            .distinctBy { "${it.mediaType}_${it.tmdbId}" }
            .ifEmpty { admit(kidsStamped(state.trendingShows), _activeProfile.value, AdmitSource.RAW).filterNot { isMetaHidden(it, hidden) }.distinctBy { it.tmdbId } }

        if (basePool.isEmpty()) return null

        val fresh = basePool.filterNot { item ->
            item.tmdbId in inProgressIds ||
                "${item.mediaType.lowercase()}_${item.tmdbId}" in watchedKeys ||
                "${item.mediaType.lowercase()}:${item.tmdbId}" in watchedKeys ||
                "${item.mediaType.lowercase()}:${item.tmdbId}" in excludedKeys ||
                (!allowWatched && com.glassplayer.tv.hub.browse.isPoorlyRated(item))
        }
        val unwatched = if (allowWatched) fresh.ifEmpty { basePool } else fresh
        var candidates = unwatched.filterNot { it.tmdbId in shownSurpriseIds }
        if (candidates.isEmpty()) {
            shownSurpriseIds.clear()
            candidates = unwatched
        }
        val highRated = candidates.filter { it.rating >= 7.0 }
        val pool = highRated.ifEmpty { candidates }
        val pick = pool.randomOrNull() ?: return null
        shownSurpriseIds.add(pick.tmdbId)
        return pick
    }

    fun dismissSurprisePick() {
        _surprisePick.value = null
    }

    private var lastContentLang = ContentLanguage.tag()

    /** The activity is not recreated on a locale change, so rows fetched in the old language must be reloaded here. */
    fun onContentLanguageChanged() {
        val tag = ContentLanguage.tag()
        if (tag == lastContentLang) return
        lastContentLang = tag
        reloadingScreens { resetViewerState(clearWatched = false) }
        refreshHome()
    }

    fun refreshHome() {
        val token = homeSelfHeal.onRefreshStarted()
        val gen = profileGeneration.get()
        val refreshProfileId = _activeProfile.value.id // captured at call time
        homeRefreshJob?.cancel()
        val job = scope.launch {
            // Hydrate credentials, Continue Watching, Watchlist, Quality Radar, and cached Home rails off Main thread
            val hydrated = withContext(Dispatchers.IO) {
                val creds = keyStore.getCredentials()
                val cw = watchProgressStore.getContinueWatching()
                val wl = watchProgressStore.getWatchlist()
                val radar = watchProgressStore.getRadarItems()
                val hidden = watchProgressStore.getHiddenKeys()
                val watched = computeWatchedKeys()
                kidsRatings.store.load() // the cached rails below are rated from it
                val cached = if (_homeState.value.trendingMovies.isEmpty() && _homeState.value.trendingShows.isEmpty()) {
                    runCatching { watchProgressStore.loadHomeCache()?.let { decodeHomeCacheJson(it) } }.getOrNull()
                } else null
                Triple(creds to radar, (cw to wl) to cached, hidden to watched)
            }
            if (profileGeneration.get() != gen) return@launch
            val (creds, radar) = hydrated.first
            val (cw, wl) = hydrated.second.first
            val cached = hydrated.second.second
            val (hidden, watched) = hydrated.third
            val isKids = _activeProfile.value.isKids

            _watchlist.value = wl
            _radarItems.value = radar.takeIf { viewerAllows(KidsFeature.RADAR) }.orEmpty()
            _hiddenKeys.value = hidden
            _watchedKeys.value = watched
            _settingsState.update { it.copy(credentials = traktLogin.overlay(creds)) }
            _homeState.update { state ->
                val base = state.copy(continueWatching = cw, credentials = traktLogin.overlay(creds))
                if (cached != null && (cached.movies.isNotEmpty() || cached.shows.isNotEmpty())) {
                    // The disk cache is raw (may predate a Kids toggle / hold unrated data): strict admit for Kids.
                    val cMovies = admit(kidsStamped(cached.movies.filter { !isMetaHidden(it, hidden) && TmdbClient.isReleasedYet(null, year = it.year) }), _activeProfile.value, AdmitSource.RAW)
                    val cShows = admit(kidsStamped(cached.shows.filter { !isMetaHidden(it, hidden) && TmdbClient.isReleasedYet(null, year = it.year) }), _activeProfile.value, AdmitSource.RAW)
                    base.copy(
                        trendingMovies = cMovies,
                        trendingShows = cShows,
                        heroMeta = admit(listOfNotNull(base.heroMeta), _activeProfile.value, AdmitSource.RAW).firstOrNull() ?: cMovies.firstOrNull() ?: cShows.firstOrNull(),
                        isOfflineCache = true
                    )
                } else base
            }

            if (creds.hasRdAuth) {
                refreshRdAccountStatus(forceRefresh = false)
            }

            scope.launch { traktLogin.retryPending() } // a sign-in or sign-out that did not reach disk
            // Pull Trakt playback progress in background when Trakt is connected.
            if (traktLogin.overlay(creds).hasTraktAuth) {
                traktSyncJob?.cancel()
                val login = traktLogin.generation
                traktSyncJob = scope.launch(Dispatchers.IO) {
                    syncWatchlist(login); if (profileGeneration.get() != gen) return@launch
                    val pulled = traktSession.callOrNull(login) {
                        watchProgressStore.pullTraktPlaybackProgress(it)
                    } ?: return@launch
                    if (profileGeneration.get() != gen) return@launch
                    if (pulled.isNotEmpty()) {
                        pulled.forEach { entry ->
                            if (profileGeneration.get() != gen) return@launch
                            val local = watchProgressStore.getEntry(
                                entry.tmdbId, entry.mediaType, entry.season, entry.episode
                            )
                            if (shouldAcceptTraktEntry(local, entry)) {
                                watchProgressStore.upsertProgress(entry, refreshProfileId) { traktLogin.ifCurrent(login, it) }
                            }
                        }
                        if (profileGeneration.get() != gen) return@launch
                        val mergedCw = watchProgressStore.getContinueWatching()
                        withContext(Dispatchers.Main.immediate) {
                            if (profileGeneration.get() != gen) return@withContext
                            _homeState.update { it.copy(continueWatching = mergedCw) }
                        }
                    }
                }
            }

            _homeState.update { it.copy(isLoadingHome = true, hasNetworkError = false, errorMessage = null) }
            try {
                val (movies0, shows0) = awaitBoth(
                    { tmdbClient.trending("movie", "week", kidsMode = isKids) },
                    { tmdbClient.trending("tv", "week", kidsMode = isKids) }
                )
                // Kids trending is PG-capped + stamped only with a TMDB key; the Cinemeta fallback is raw (see trendingAdmitSource).
                val trendSource = trendingAdmitSource(tmdbClient.hasApiKey())
                val ratedMovies = rated(movies0.filterNot { isMetaHidden(it, _hiddenKeys.value) })
                val ratedShows = rated(shows0.filterNot { isMetaHidden(it, _hiddenKeys.value) })
                if (profileGeneration.get() != gen) return@launch
                val movies = admit(kidsStamped(ratedMovies), _activeProfile.value, trendSource) // shows were awaited since
                val shows = admit(kidsStamped(ratedShows), _activeProfile.value, trendSource)
                _homeState.update { state ->
                    state.copy(
                        trendingMovies = movies,
                        trendingShows = shows,
                        heroMeta = admit(listOfNotNull(state.heroMeta), _activeProfile.value, trendSource).firstOrNull() ?: movies.firstOrNull() ?: shows.firstOrNull(),
                        isLoadingHome = false,
                        isOfflineCache = false,
                        hasNetworkError = false,
                        errorMessage = null
                    )
                }
                fetchHeroLogoIfNeeded(_homeState.value.heroMeta)
                preloadHomeDecks(gen)
                launch(Dispatchers.IO) {
                    if (profileGeneration.get() != gen) return@launch
                    val snapshot = HomeCacheSnapshot(
                        trending = (movies.take(10) + shows.take(10)),
                        movies = movies,
                        shows = shows,
                        cachedAtMs = System.currentTimeMillis()
                    )
                    runCatching { watchProgressStore.saveHomeCache(encodeHomeCacheJson(snapshot)) }
                }
                // Lazy provider loading: only fetch a specific provider if the user has selected one.
                val selected = _homeState.value.selectedProvider
                if (selected != StreamingProvider.ALL) {
                    selectProvider(selected)
                }
                // Non-blocking background checks for Quality Radar (6h throttled), New Episode badges, and Taste DNA
                checkQualityRadar()
                checkNewEpisodesAsync(_homeState.value.continueWatching, _watchlist.value, creds.hasTmdbKey)
                refreshTasteDnaAsync(creds)
                homeSelfHeal.onRefreshResult(token, failed = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (profileGeneration.get() != gen) return@launch
                val hasCachedContent = _homeState.value.trendingMovies.isNotEmpty() ||
                    _homeState.value.trendingShows.isNotEmpty()
                _homeState.update {
                    it.copy(
                        isLoadingHome = false,
                        hasNetworkError = true,
                        isOfflineCache = hasCachedContent,
                        errorMessage = if (hasCachedContent) {
                            str(R.string.home_offline_cached)
                        } else {
                            errorText(e, R.string.home_error_catalog)
                        }
                    )
                }
                homeSelfHeal.onRefreshResult(token, failed = true) // after the state update: the gate reads hasNetworkError
            }
        }
        homeRefreshJob = job
        job.invokeOnCompletion { cause ->
            if (cause == null || cause is CancellationException) {
                homeSelfHeal.onRefreshCancelled(token) // no-op when an outcome was already reported
            } else if (homeSelfHeal.isLatest(token)) {
                // Failed outside the try: flag it so the retry timer sees something to heal.
                _homeState.update { it.copy(isLoadingHome = false, hasNetworkError = true) }
                homeSelfHeal.onRefreshResult(token, failed = true)
            }
        }
    }

    fun updateHeroSpotlight(focused: MediaItemMeta) {
        val meta = withCachedHeroFacts(focused)
        fetchHeroFactsIfNeeded(meta)
        _homeState.update { state ->
            val preservedLogo = meta.logoPath
                ?: state.heroMeta?.takeIf {
                    it.tmdbId == meta.tmdbId && it.mediaType.equals(meta.mediaType, ignoreCase = true)
                }?.logoPath
                ?: tmdbClient.getCachedLogoPath(meta.mediaType, meta.tmdbId)
            val updatedHero = if (preservedLogo != null && meta.logoPath == null) {
                meta.copy(logoPath = preservedLogo)
            } else {
                meta
            }
            state.copy(heroMeta = admit(kidsStamped(listOf(updatedHero)), _activeProfile.value, trendingAdmitSource(tmdbClient.hasApiKey())).firstOrNull() ?: state.heroMeta)
        }
    }

    private fun fetchHeroLogoIfNeeded(hero: MediaItemMeta?) {
        if (hero == null || hero.tmdbId <= 0 || !hero.logoPath.isNullOrBlank()) return
        heroLogoJob?.cancel()
        val targetId = hero.tmdbId
        val targetType = hero.mediaType
        heroLogoJob = scope.launch {
            val logoPath = tmdbClient.fetchLogoPath(targetType, targetId)
            if (!isActive || logoPath.isNullOrBlank()) return@launch
            _homeState.update { state ->
                val current = state.heroMeta
                if (current != null &&
                    current.tmdbId == targetId &&
                    current.mediaType.equals(targetType, ignoreCase = true) &&
                    current.logoPath != logoPath
                ) {
                    state.copy(heroMeta = current.copy(logoPath = logoPath))
                } else {
                    state
                }
            }
        }
    }

    fun setProviderMediaType(mediaType: String) {
        val normalized = when (mediaType.lowercase()) {
            "tv" -> "tv"
            "movie" -> "movie"
            else -> "all"
        }
        if (_homeState.value.providerMediaType == normalized) return
        _homeState.update { state ->
            val newHero = when (normalized) {
                "tv" -> state.trendingShows.firstOrNull() ?: state.heroMeta
                "movie" -> state.trendingMovies.firstOrNull() ?: state.heroMeta
                else -> state.trendingMovies.firstOrNull() ?: state.trendingShows.firstOrNull() ?: state.heroMeta
            }
            state.copy(providerMediaType = normalized, heroMeta = newHero)
        }
        fetchHeroLogoIfNeeded(_homeState.value.heroMeta)
        val selected = _homeState.value.selectedProvider
        if (selected != StreamingProvider.ALL) {
            selectProvider(selected)
        }
    }

    fun selectProvider(provider: StreamingProvider) {
        providerLoadJob?.cancel()
        providerMoreJob?.cancel()
        _homeState.update {
            it.copy(
                selectedProvider = provider,
                providerPage = 1,
                providerHasMore = false,
                isLoadingMoreProvider = false
            )
        }
        if (provider == StreamingProvider.ALL) {
            _homeState.update { it.copy(providerPicks = emptyList(), isLoadingProvider = false) }
            return
        }
        val viewer = viewerStamp()
        providerLoadJob = scope.launch {
            val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
            if (!creds.hasTmdbKey || !viewer.isCurrent()) return@launch
            val mediaType = _homeState.value.providerMediaType
            val region = creds.watchRegion
            val isKids = _activeProfile.value.isKids
            val cacheKey = "${provider.name}_${mediaType}_${region}_kids$isKids"
            val cached = providerPicksCache[cacheKey]
            if (cached != null) {
                val visibleCached = admit(kidsStamped(cached.filterNot { isMetaHidden(it, _hiddenKeys.value) }), _activeProfile.value, AdmitSource.RAW)
                val pageSize = if (mediaType == "all") 40 else 20
                _homeState.update { state ->
                    state.copy(
                        providerPicks = visibleCached,
                        providerPage = (visibleCached.size / pageSize).coerceAtLeast(1),
                        providerHasMore = visibleCached.size >= 15,
                        heroMeta = visibleCached.firstOrNull() ?: state.heroMeta,
                        isLoadingProvider = false
                    )
                }
                fetchHeroLogoIfNeeded(_homeState.value.heroMeta)
                return@launch
            }
            _homeState.update { it.copy(isLoadingProvider = true) }
            // Debounce rapid D-pad provider/filter switching to avoid wasted TMDB requests
            delay(180)
            val picks = admit(
                rated(fetchProviderPage(provider = provider, mediaType = mediaType, region = region, page = 1, kidsMode = isKids)
                    .filterNot { isMetaHidden(it, _hiddenKeys.value) }),
                _activeProfile.value, AdmitSource.RAW
            )
            if (!viewer.isCurrent()) return@launch
            if (picks.isNotEmpty()) {
                providerPicksCache[cacheKey] = picks
            }
            _homeState.update { state ->
                state.copy(
                    providerPicks = picks,
                    providerPage = 1,
                    providerHasMore = picks.size >= 15,
                    heroMeta = picks.firstOrNull() ?: state.heroMeta,
                    isLoadingProvider = false
                )
            }
            fetchHeroLogoIfNeeded(_homeState.value.heroMeta)
        }
    }

    private suspend fun fetchProviderPage(
        provider: StreamingProvider,
        mediaType: String,
        region: String,
        page: Int,
        kidsMode: Boolean,
        strict: Boolean = false
    ): List<MediaItemMeta> {
        if (mediaType == "all") {
            return coroutineScope {
                val moviesDeferred = async(Dispatchers.IO) {
                    providerPage(strict) {
                        tmdbClient.discoverByProvider(provider = provider, mediaType = "movie", watchRegion = region, page = page, kidsMode = kidsMode)
                    }
                }
                val showsDeferred = async(Dispatchers.IO) {
                    providerPage(strict) {
                        tmdbClient.discoverByProvider(provider = provider, mediaType = "tv", watchRegion = region, page = page, kidsMode = kidsMode)
                    }
                }
                interleaveMediaLists(moviesDeferred.await(), showsDeferred.await())
            }
        }
        return providerPage(strict) {
            tmdbClient.discoverByProvider(provider = provider, mediaType = mediaType, watchRegion = region, page = page, kidsMode = kidsMode)
        }
    }

    fun loadMoreProviderPicks() {
        val state = _homeState.value
        val provider = state.selectedProvider
        if (provider == StreamingProvider.ALL || state.isLoadingProvider || state.isLoadingMoreProvider || !state.providerHasMore) {
            return
        }
        if (providerMoreJob?.isActive == true) return
        val nextPage = state.providerPage + 1
        if (nextPage > 500) {
            _homeState.update { it.copy(providerHasMore = false) }
            return
        }
        val mediaType = state.providerMediaType
        val region = state.credentials.watchRegion
        val viewer = viewerStamp()
        providerMoreJob = scope.launch {
            _homeState.update { it.copy(isLoadingMoreProvider = true) }
            val isKids = _activeProfile.value.isKids
            val more = rated(fetchProviderPage(
                provider = provider,
                mediaType = mediaType,
                region = region,
                page = nextPage,
                kidsMode = isKids
            ).filterNot { isMetaHidden(it, _hiddenKeys.value) })
            _homeState.updateFor(viewer) { current ->
                if (current.selectedProvider != provider || current.providerMediaType != mediaType) {
                    return@updateFor current.copy(isLoadingMoreProvider = false)
                }
                val merged = admit((current.providerPicks + more).distinctBy { "${it.mediaType}_${it.tmdbId}" }, _activeProfile.value, AdmitSource.RAW)
                val cacheKey = "${provider.name}_${mediaType}_${region}_kids$isKids"
                if (merged.isNotEmpty()) providerPicksCache[cacheKey] = merged
                current.copy(
                    providerPicks = merged,
                    providerPage = nextPage,
                    providerHasMore = more.size >= 15,
                    isLoadingMoreProvider = false
                )
            }
        }
    }

    fun setSpatialNavigationState(deckKey: String, carouselIndex: Int) {
        val safeIdx = carouselIndex.coerceAtLeast(0)
        _homeState.update { state ->
            if (state.spatialActiveDeckKey == deckKey && state.spatialCarouselIndex == safeIdx) {
                state
            } else {
                state.copy(
                    spatialActiveDeckKey = deckKey,
                    spatialCarouselIndex = safeIdx
                )
            }
        }
    }

    fun openSpatialDeckGrid(title: String, items: List<MediaItemMeta>, deckKey: String) {
        val provider = when {
            deckKey.startsWith("provider_") -> runCatching {
                StreamingProvider.valueOf(deckKey.removePrefix("provider_"))
            }.getOrNull()
            else -> null
        }
        val home = _homeState.value
        val shown = listed(items) // home rows may hold unrated titles; a grid does not
        val currentPage = when (deckKey) {
            "trending_movies" -> home.trendingMoviesPage
            "trending_shows" -> home.trendingShowsPage
            else -> home.spatialDeckPages[deckKey] ?: 1
        }
        val canPaginate = deckKey != "continue_watching" &&
            deckKey != "my_library" &&
            shown.isNotEmpty() &&
            currentPage < 500
        navigateTo(
            HubRoute.PosterGrid(
                title = title,
                subtitle = str(R.string.home_press_ok_details),
                items = shown,
                providerFilter = provider,
                providerMediaType = "all",
                deckKey = deckKey,
                routeKey = "spatial_$deckKey",
                page = currentPage,
                hasMore = canPaginate
            )
        )
    }

    fun loadMoreTrending(mediaType: String) {
        val isTv = mediaType.equals("tv", ignoreCase = true)
        val home = _homeState.value
        val alreadyLoading = if (isTv) home.isLoadingMoreTrendingShows else home.isLoadingMoreTrendingMovies
        val hasMore = if (isTv) home.trendingShowsHasMore else home.trendingMoviesHasMore
        val nextPage = (if (isTv) home.trendingShowsPage else home.trendingMoviesPage) + 1
        if (alreadyLoading || !hasMore || nextPage > 500) return
        if (trendingMoreJob?.isActive == true) return
        val gen = profileGeneration.get()
        val isKids = _activeProfile.value.isKids
        trendingMoreJob = scope.launch {
            _homeState.update {
                if (isTv) it.copy(isLoadingMoreTrendingShows = true) else it.copy(isLoadingMoreTrendingMovies = true)
            }
            try {
                val more = rated(tmdbClient.trending(
                    mediaType = if (isTv) "tv" else "movie",
                    timeWindow = "week",
                    page = nextPage,
                    kidsMode = isKids
                ).filterNot { isMetaHidden(it, _hiddenKeys.value) })
                if (profileGeneration.get() != gen) return@launch
                _homeState.update { state ->
                    if (isTv) {
                        val merged = mergeRowPage(state.trendingShows, more) { admit(it, _activeProfile.value, trendingAdmitSource(tmdbClient.hasApiKey())) }
                        state.copy(
                            trendingShows = merged,
                            trendingShowsPage = nextPage,
                            trendingShowsHasMore = more.isNotEmpty() && nextPage < 500 && merged.size < ROW_SOFT_CAP,
                            isLoadingMoreTrendingShows = false
                        )
                    } else {
                        val merged = mergeRowPage(state.trendingMovies, more) { admit(it, _activeProfile.value, trendingAdmitSource(tmdbClient.hasApiKey())) }
                        state.copy(
                            trendingMovies = merged,
                            trendingMoviesPage = nextPage,
                            trendingMoviesHasMore = more.isNotEmpty() && nextPage < 500 && merged.size < ROW_SOFT_CAP,
                            isLoadingMoreTrendingMovies = false
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (profileGeneration.get() == gen) _homeState.update {
                    if (isTv) it.copy(isLoadingMoreTrendingShows = false) else it.copy(isLoadingMoreTrendingMovies = false)
                }
            }
        }
    }

    fun loadSpatialDeck(deckKey: String, loadMore: Boolean = false, fromPreload: Boolean = false) {
        val home = _homeState.value
        val existing = home.spatialDeckItems[deckKey].orEmpty()
        if (!loadMore && existing.isNotEmpty()) return
        if (home.spatialDeckLoadingKey == deckKey || (loadMore && rowPageInFlight(deckJobs.userJob?.isActive == true))) return
        val currentPage = home.spatialDeckPages[deckKey] ?: 0
        val hasMore = home.spatialDeckHasMore[deckKey] ?: true
        if (loadMore && (!hasMore || currentPage >= 500)) return
        val nextPage = if (loadMore) (currentPage + 1).coerceAtLeast(2) else 1
        val gen = profileGeneration.get()
        val isKids = _activeProfile.value.isKids
        deckJobs.launch(scope, fromPreload) {
            _homeState.update { it.copy(spatialDeckLoadingKey = deckKey) }
            try {
                val region = withContext(Dispatchers.IO) { keyStore.getWatchRegion() }
                val fetched: List<MediaItemMeta> = when {
                    deckKey == "for_you" -> {
                        val watchedKeys = _watchedKeys.value
                        val inProgressIds = stateSnapshotForYouSeeds(home)
                        val catalogByKey: Map<String, MediaItemMeta> = buildMap {
                            home.trendingMovies.forEach { put("${it.mediaType.lowercase()}:${it.tmdbId}", it) }
                            home.trendingShows.forEach { put("${it.mediaType.lowercase()}:${it.tmdbId}", it) }
                            home.providerPicks.forEach { put("${it.mediaType.lowercase()}:${it.tmdbId}", it) }
                        }
                        // Seeds are real watches only: neither a quick sample nor a My List entry (recommendationSeeds).
                        val seedMetas: List<MediaItemMeta> = withContext(Dispatchers.IO) {
                            com.glassplayer.tv.hub.home.recommendationSeeds(watchProgressStore.getAllEntries())
                        }.map { catalogByKey["${it.mediaType.lowercase()}:${it.tmdbId}"] ?: it.toMeta() }
                        val recs = if (seedMetas.isNotEmpty() && !loadMore) {
                            seedMetas.flatMap { seed ->
                                tmdbClient.recommendations(
                                    mediaType = seed.mediaType,
                                    tmdbId = seed.tmdbId,
                                    page = 1,
                                    kidsMode = isKids,
                                    sourceMeta = seed
                                ).also { publishSeedRecs(gen, seed, it) }
                            }
                        } else {
                            emptyList()
                        }
                        val freshRecs = recs.filterNot { item ->
                            item.tmdbId in inProgressIds ||
                                "${item.mediaType.lowercase()}_${item.tmdbId}" in watchedKeys ||
                                "${item.mediaType.lowercase()}:${item.tmdbId}" in watchedKeys
                        }
                        freshRecs.ifEmpty {
                            tmdbClient.discoverByVibe(
                                vibe = TmdbClient.DiscoveryVibe.CRITICS_8_PLUS,
                                mediaType = "movie",
                                page = nextPage,
                                kidsMode = isKids
                            ).filterNot { item ->
                                item.tmdbId in inProgressIds ||
                                    "${item.mediaType.lowercase()}_${item.tmdbId}" in watchedKeys ||
                                    "${item.mediaType.lowercase()}:${item.tmdbId}" in watchedKeys
                            }
                        }
                    }
                    deckKey.startsWith("genre_") -> {
                        val genreId = deckKey.removePrefix("genre_").toIntOrNull() ?: return@launch
                        tmdbClient.homeGenreDeck(genreId, nextPage, isKids)
                    }
                    deckKey.startsWith("kidstv_") && isKids -> tmdbClient.kidsDiscover("tv", nextPage, deckKey.removePrefix("kidstv_"))
                    deckKey.startsWith("provider_") && !isKids -> {
                        val provider = runCatching {
                            StreamingProvider.valueOf(deckKey.removePrefix("provider_"))
                        }.getOrNull() ?: return@launch
                        fetchProviderPage(
                            provider = provider,
                            mediaType = "all",
                            region = region,
                            page = nextPage,
                            kidsMode = isKids
                        )
                    }
                    else -> emptyList()
                }.filterNot { isMetaHidden(it, _hiddenKeys.value) }.let { rated(it) }
                if (profileGeneration.get() != gen) return@launch
                _homeState.update { state ->
                    val prior = if (loadMore) state.spatialDeckItems[deckKey].orEmpty() else emptyList()
                    val merged = mergeRowPage(prior, fetched) { admit(it, _activeProfile.value, deckAdmitSource(deckKey, tmdbClient.hasApiKey())) }
                    state.copy(
                        spatialDeckItems = state.spatialDeckItems + (deckKey to merged),
                        spatialDeckPages = state.spatialDeckPages + (deckKey to nextPage),
                        spatialDeckHasMore = state.spatialDeckHasMore + (deckKey to (fetched.isNotEmpty() && nextPage < 500 && merged.size < ROW_SOFT_CAP)),
                        spatialDeckSettled = state.spatialDeckSettled.countSettled(deckKey),
                        spatialDeckLoadingKey = if (state.spatialDeckLoadingKey == deckKey) null else state.spatialDeckLoadingKey
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (profileGeneration.get() == gen) _homeState.update {
                    it.copy(
                        spatialDeckSettled = it.spatialDeckSettled.countSettled(deckKey),
                        spatialDeckLoadingKey = if (it.spatialDeckLoadingKey == deckKey) null else it.spatialDeckLoadingKey
                    )
                }
            }
        }
    }

    private fun stateSnapshotForYouSeeds(home: HubHomeUiState): Set<Int> =
        home.continueWatching.mapTo(HashSet()) { it.tmdbId }

    fun openMoreLikeThis(meta: MediaItemMeta) {
        if (meta.tmdbId <= 0) return
        val gen = profileGeneration.get()
        val isKids = _activeProfile.value.isKids
        val named = admit(kidsStamped(listOf(meta)), _activeProfile.value, AdmitSource.RAW).isNotEmpty() // no title until admitted
        scope.launch {
            showToast(if (named) str(R.string.home_toast_finding_similar, meta.title) else str(R.string.viewer_finding_similar))
            val fetch: suspend (HubRoute.PosterGrid?) -> List<MediaItemMeta> = {
                tmdbClient.recommendations(
                    mediaType = meta.mediaType,
                    tmdbId = meta.tmdbId,
                    page = 1,
                    kidsMode = isKids,
                    sourceMeta = meta
                ).filterNot { isMetaHidden(it, _hiddenKeys.value) || it.tmdbId == meta.tmdbId }.let { listable(it) }
            }
            kidsRatings.gridReloads["more_like_${meta.mediaType}_${meta.tmdbId}"] = fetch
            val recs = try {
                fetch(null)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
            if (profileGeneration.get() != gen) return@launch
            if (recs.isEmpty()) {
                showToast(if (named) str(R.string.home_toast_no_similar, meta.title) else str(R.string.viewer_no_similar))
                return@launch
            }
            navigateTo(
                HubRoute.PosterGrid(
                    title = if (named) str(R.string.home_more_like_title, meta.title) else str(R.string.viewer_more_like_this),
                    subtitle = str(R.string.home_press_ok_details),
                    items = recs,
                    routeKey = "more_like_${meta.mediaType}_${meta.tmdbId}",
                    page = 1,
                    hasMore = false
                )
            )
        }
    }

    fun browseByVibeInSearch(mediaType: String, vibe: TmdbClient.DiscoveryVibe) {
        searchJob?.cancel(); searchSession.replay = { browseByVibeInSearch(mediaType, vibe) }
        searchMoreJob?.cancel()
        val safeType = if (mediaType == "tv") "tv" else "movie"
        searchPaginationSource = SearchPaginationSource.Vibe(safeType, vibe)
        val heading = joinMeta(listOf(str(vibe.labelRes), str(if (safeType == "tv") R.string.home_nav_tv_shows else R.string.home_nav_movies)), metaLang())
        _activeBrowseHeading.value = heading
        _searchState.update {
            it.copy(
                isSearching = true,
                query = "",
                activeChip = heading, personSummary = null,
                selectedType = safeType,
                errorMessage = null,
                page = 1,
                hasMore = false,
                isLoadingMore = false
            )
        }
        val gen = profileGeneration.get()
        val isKids = _activeProfile.value.isKids
        val trace = SearchTrace(heading, SearchSource.CHIP)
        searchJob = scope.launch {
            try {
                val results = tmdbClient.discoverByVibe(
                    vibe = vibe,
                    mediaType = safeType,
                    page = 1,
                    kidsMode = isKids
                ).filterNot { isMetaHidden(it, _hiddenKeys.value) }.let { listable(it) }
                if (profileGeneration.get() != gen) return@launch
                logSearch(trace, results.size, hasMore = results.isNotEmpty())
                _searchState.update {
                    it.copy(
                        results = results,
                        isSearching = false,
                        page = 1,
                        hasMore = results.isNotEmpty(),
                        isLoadingMore = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (profileGeneration.get() == gen) _searchState.update {
                    it.copy(
                        isSearching = false,
                        errorMessage = errorText(t, R.string.home_error_failed_load, str(vibe.labelRes))
                    )
                }
            }
        }
    }

    fun openProviderGrid(provider: StreamingProvider) {
        val home = _homeState.value
        val mediaType = home.providerMediaType
        val typeLabel = when (mediaType) {
            "tv" -> str(R.string.home_nav_tv_shows)
            "movie" -> str(R.string.home_nav_movies)
            else -> str(R.string.home_top_picks)
        }
        val items = listed(if (provider == StreamingProvider.ALL) {
            when (mediaType) {
                "tv" -> home.trendingShows
                "movie" -> home.trendingMovies
                else -> interleaveMediaLists(home.trendingMovies, home.trendingShows)
            }
        } else {
            home.providerPicks
        })
        val region = home.credentials.watchRegion
        kidsRatings.gridReloads["provider_${provider.name}_${mediaType}_$region"] = { grid ->
            val isKids = _activeProfile.value.isKids
            val fetched = if (provider == StreamingProvider.ALL) {
                suspend fun trend(type: String) =
                    tmdbClient.trending(mediaType = type, timeWindow = "week", page = 1, kidsMode = isKids)
                when (mediaType) {
                    "tv", "movie" -> trend(mediaType)
                    else -> interleaveMediaLists(trend("movie"), trend("tv"))
                }
            } else {
                (1..(grid?.page ?: 1)).flatMap { fetchProviderPage(provider, mediaType, region, it, isKids, strict = true) }
            }
            listable(fetched.filterNot { isMetaHidden(it, _hiddenKeys.value) })
        }
        navigateTo(
            HubRoute.PosterGrid(
                title = str(R.string.home_provider_title, providerName(provider), typeLabel),
                subtitle = str(R.string.home_region_press_ok, region),
                items = items,
                providerFilter = provider,
                providerMediaType = mediaType,
                routeKey = "provider_${provider.name}_${mediaType}_$region",
                page = if (provider == StreamingProvider.ALL) 1 else home.providerPage,
                hasMore = provider != StreamingProvider.ALL && items.size >= 15
            )
        )
    }

    fun loadMorePosterGrid() {
        val current = _currentRoute.value as? HubRoute.PosterGrid ?: return
        if (current.isLoadingMore || !current.hasMore) return
        if (posterGridMoreJob?.isActive == true) return
        val deckKey = current.deckKey
        val provider = current.providerFilter?.takeIf { it != StreamingProvider.ALL }
        if (deckKey == null && provider == null) return
        if (deckKey != null && !homeDeckPaginates(deckKey)) return updateCurrentPosterGrid { it.copy(hasMore = false) }
        val nextPage = current.page + 1
        if (nextPage > 500) {
            updateCurrentPosterGrid { it.copy(hasMore = false) }
            return
        }
        val isKids = _activeProfile.value.isKids
        val viewer = viewerStamp()
        posterGridMoreJob = scope.launch {
            updateCurrentPosterGrid { it.copy(isLoadingMore = true) }
            loadNextPage(current.routeKey, pageFailureNotice, fetch = {
                val region = withContext(Dispatchers.IO) { keyStore.getWatchRegion() }
                when {
                    deckKey == "trending_movies" -> tmdbClient.trending(
                        mediaType = "movie",
                        timeWindow = "week",
                        page = nextPage,
                        kidsMode = isKids
                    )
                    deckKey == "trending_shows" -> tmdbClient.trending(
                        mediaType = "tv",
                        timeWindow = "week",
                        page = nextPage,
                        kidsMode = isKids
                    )
                    deckKey == "for_you" -> tmdbClient.discoverByVibe(
                        vibe = TmdbClient.DiscoveryVibe.CRITICS_8_PLUS,
                        mediaType = "movie",
                        page = nextPage,
                        kidsMode = isKids
                    )
                    deckKey != null && deckKey.startsWith("genre_") ->
                        deckKey.removePrefix("genre_").toIntOrNull()?.let { tmdbClient.homeGenreDeck(it, nextPage, isKids) } ?: emptyList()
                    deckKey != null && deckKey.startsWith("kidstv_") && isKids ->
                        tmdbClient.kidsDiscover("tv", nextPage, deckKey.removePrefix("kidstv_"))
                    provider != null -> fetchProviderPage(
                        provider = provider,
                        mediaType = current.providerMediaType,
                        region = region,
                        page = nextPage,
                        kidsMode = isKids,
                        strict = true
                    )
                    else -> emptyList()
                }.filterNot { isMetaHidden(it, _hiddenKeys.value) }.let { listable(it) } // a grid is strict, unlike its row
            }, apply = { more ->
                updatePosterGridByKey(current.routeKey) { grid ->
                    if (!viewer.isCurrent()) return@updatePosterGridByKey grid
                    val merged = (grid.items + more).distinctBy { "${it.mediaType}_${it.tmdbId}" }
                    grid.copy(items = merged, page = nextPage, hasMore = more.isNotEmpty() && nextPage < 500, isLoadingMore = false)
                }
            }, failed = { if (viewer.isCurrent()) updatePosterGridByKey(current.routeKey) { it.copy(isLoadingMore = false) } },
                notify = { if ((_currentRoute.value as? HubRoute.PosterGrid)?.routeKey == current.routeKey) showToastFor(viewer, str(R.string.home_toast_load_more_failed)) })
        }
    }

    internal fun updateCurrentPosterGrid(transform: (HubRoute.PosterGrid) -> HubRoute.PosterGrid) {
        val current = _currentRoute.value as? HubRoute.PosterGrid ?: return
        val updated = transform(current)
        if (backStack.lastOrNull() is HubRoute.PosterGrid) {
            backStack[backStack.lastIndex] = updated
        }
        _currentRoute.value = updated
    }

    internal fun updatePosterGridByKey(routeKey: String, transform: (HubRoute.PosterGrid) -> HubRoute.PosterGrid) {
        for (i in backStack.indices) (backStack[i] as? HubRoute.PosterGrid)?.takeIf { it.routeKey == routeKey }
            ?.let { backStack[i] = transform(it) }
        (_currentRoute.value as? HubRoute.PosterGrid)?.takeIf { it.routeKey == routeKey }
            ?.let { _currentRoute.value = transform(it) }
    }

    fun openPersonCredits(person: CastMember) {
        personCreditsJob?.cancel()
        val viewer = viewerStamp()
        personCreditsJob = scope.launch {
            showToast(str(R.string.home_toast_filmography_loading, person.name))
            val credits = runCatching { tmdbClient.getPersonCredits(person.personId) }
                .getOrDefault(emptyList()).let { admit(rated(it), _activeProfile.value, AdmitSource.RAW) }
            if (!isActive || !viewer.isCurrent()) return@launch // runCatching also catches a cancellation
            if (credits.isEmpty()) {
                showToast(str(R.string.home_toast_no_credits, person.name))
                return@launch
            }
            kidsRatings.gridReloads["person_${person.personId}"] = { listable(tmdbClient.getPersonCredits(person.personId)) }
            navigateTo(
                HubRoute.PosterGrid(
                    title = person.name,
                    subtitle = joinMeta(
                        listOf(
                            person.character?.takeIf { it.isNotBlank() }
                                ?.let { str(R.string.home_known_for, it) }
                                ?: str(R.string.home_filmography),
                            plural(R.plurals.home_title_count, credits.size)
                        ),
                        metaLang()
                    ),
                    items = credits,
                    routeKey = "person_${person.personId}",
                    page = 1,
                    hasMore = false
                )
            )
        }
    }

    // --- Manual TV Search (works with or without OpenAI key) ---

    internal suspend fun discoverGenreBrowse(browse: GenreBrowse, page: Int, isKids: Boolean): List<MediaItemMeta> =
        tmdbClient.discoverByProvider(
            provider = StreamingProvider.ALL,
            mediaType = browse.mediaType,
            genreId = browse.genreId,
            minYear = browse.minYear,
            maxYear = browse.maxYear,
            page = page,
            kidsMode = isKids
        )

    /** Looks a query up without touching the Search screen. */
    internal suspend fun hasCatalogResults(query: String): Boolean =
        searchCatalogWithPersonFilmography(query, _activeProfile.value.isKids).results.isNotEmpty()

    /** A new search owns the screen: a late "more results" page of the previous one must not append to it. */
    internal fun resetSearchPagination() {
        searchMoreJob?.cancel()
        searchPaginationSource = null
        // The cancelled page job rethrows CancellationException and never clears its own spinner.
        _searchState.update { if (it.isLoadingMore) it.copy(isLoadingMore = false) else it }
    }

    fun searchManual(query: String) {
        _activeBrowseHeading.value = null
        searchJob?.cancel(); searchSession.replay = { searchManual(query) }
        searchMoreJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            searchPaginationSource = null
            _searchState.update {
                it.copy(
                    query = "",
                    activeChip = null, personSummary = null,
                    results = emptyList(),
                    isSearching = false,
                    isLoadingMore = false,
                    hasMore = false,
                    errorMessage = null
                )
            }
            return
        }
        _searchState.update { it.awaiting(query) }
        val viewer = viewerStamp()
        searchJob = scope.launch {
            delay(380)
            val trace = SearchTrace(trimmed, SearchSource.TYPED)
            try {
                val found = searchCatalogWithPersonFilmography(trimmed, _activeProfile.value.isKids)
                if (!viewer.isCurrent()) return@launch
                _activeBrowseHeading.value = found.heading
                searchMoreJob?.cancel()
                searchPaginationSource = found.pagination
                _searchState.update { it.withCatalog(found) }
                logSearch(trace, found.results.size, _searchState.value.hasMore)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.updateFor(viewer) {
                    it.copy(isSearching = false, errorMessage = errorText(e, R.string.home_error_search))
                }
            }
        }
    }

    /**
     * Explicit search submission (IME Search / Done on TV keyboard).
     * Routes natural-language queries straight to the OpenAI Smart Brain when an OpenAI key is configured;
     * otherwise runs TMDB search + actor filmography lookup in parallel and falls back to Smart Brain
     * if 0 results for 3+ words.
     */
    fun submitSearch(query: String, allowSmartBrain: Boolean = true, source: SearchSource = SearchSource.TYPED) {
        resetSearchPagination()
        _activeBrowseHeading.value = null
        _searchState.update { it.awaiting(query) }
        searchJob?.cancel(); searchSession.replay = { inFlight -> submitSearch(query, allowSmartBrain && inFlight, source) }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.update {
                it.copy(
                    results = emptyList(),
                    resultsQuery = "",
                    activeChip = null, personSummary = null,
                    isSearching = false,
                    hasMore = false,
                    isLoadingMore = false
                )
            }
            return
        }
        recentSearchStore.add(_activeProfile.value.id, trimmed)
        val trace = SearchTrace(trimmed, source)
        val creds = keyStore.getCredentials()
        val smartBrain = allowSmartBrain && openAiUsable()
        val viewer = viewerStamp()
        if (usesSmartBrainFirst(trimmed, smartBrain, creds.hasTmdbKey)) {
            searchJob = scope.launch {
                processVoiceTranscript(trimmed, null, trace)
                // The answer may have started a newer search, which owns the spinner now.
                if (isActive) _searchState.updateFor(viewer) { it.copy(isSearching = false) }
            }
            return
        }
        searchJob = scope.launch {
            try {
                val found = searchCatalogWithPersonFilmography(trimmed, _activeProfile.value.isKids)
                if (!viewer.isCurrent()) return@launch
                _activeBrowseHeading.value = found.heading
                searchMoreJob?.cancel()
                searchPaginationSource = found.pagination
                val wasDiscovery = found.pagination is SearchPaginationSource.Discovery
                val fallBack = fallsBackToSmartBrain(trimmed, found.results.isEmpty(), smartBrain, wasDiscovery)
                _searchState.update { it.withCatalog(found).copy(isSearching = fallBack) }
                if (fallBack) {
                    processVoiceTranscript(trimmed, null, trace) // logs the one line for this search
                    if (isActive) _searchState.update { it.copy(isSearching = false) }
                } else {
                    logSearch(trace, found.results.size, _searchState.value.hasMore)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.updateFor(viewer) {
                    it.copy(isSearching = false, errorMessage = errorText(e, R.string.home_error_search))
                }
            }
        }
    }

    fun searchQuickChip(label: String, genreName: String? = null, mediaType: String = "movie") {
        resetSearchPagination()
        searchJob?.cancel(); searchSession.replay = { searchQuickChip(label, genreName, mediaType) }
        _activeBrowseHeading.value = null
        _searchState.update {
            it.copy(
                query = "", activeChip = label, personSummary = null, isSearching = true, errorMessage = null,
                page = 1, hasMore = false, isLoadingMore = false
            )
        }
        val trace = SearchTrace(label, SearchSource.CHIP)
        val viewer = viewerStamp()
        searchJob = scope.launch {
            try {
                val isKids = _activeProfile.value.isKids
                val results = listable(if (genreName == null || !keyStore.getCredentials().hasTmdbKey) {
                    tmdbClient.trending(mediaType, "week", kidsMode = isKids)
                } else {
                    tmdbClient.discoverByProvider(
                        provider = StreamingProvider.ALL,
                        mediaType = mediaType,
                        watchRegion = keyStore.getWatchRegion(),
                        genreName = genreName,
                        kidsMode = isKids
                    )
                })
                if (!viewer.isCurrent()) return@launch
                _searchState.update { it.copy(results = results, isSearching = false) }
                logSearch(trace, results.size)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.updateFor(viewer) {
                    it.copy(isSearching = false, errorMessage = errorText(e, R.string.home_error_could_not_load, label))
                }
            }
        }
    }

    fun browseByGenre(mediaType: String, genreId: Int, genreLabel: String) {
        searchJob?.cancel(); searchSession.replay = { browseByGenre(mediaType, genreId, genreLabel) }
        searchMoreJob?.cancel()
        searchPaginationSource = SearchPaginationSource.Genre(mediaType, genreId)
        _activeBrowseHeading.value = genreLabel
        _searchState.update {
            it.copy(
                query = "",
                activeChip = genreLabel, personSummary = null,
                isSearching = true,
                errorMessage = null,
                page = 1,
                hasMore = false,
                isLoadingMore = false
            )
        }
        val trace = SearchTrace(genreLabel, SearchSource.CHIP)
        val viewer = viewerStamp()
        searchJob = scope.launch {
            try {
                val results = listable(if (genreId <= 0) {
                    val type = if (mediaType == "tv" || mediaType == "movie") mediaType else "all"
                    tmdbClient.trending(mediaType = type, timeWindow = "week", kidsMode = _activeProfile.value.isKids)
                } else {
                    tmdbClient.discoverByGenre(mediaType = mediaType, genreId = genreId, kidsMode = _activeProfile.value.isKids)
                })
                _searchState.updateFor(viewer) {
                    it.copy(
                        results = results,
                        isSearching = false,
                        page = 1,
                        hasMore = results.isNotEmpty(),
                        isLoadingMore = false
                    )
                }
                if (viewer.isCurrent()) logSearch(trace, results.size, hasMore = results.isNotEmpty())
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.updateFor(viewer) {
                    it.copy(isSearching = false, errorMessage = errorText(e, R.string.home_error_could_not_load, genreLabel))
                }
            }
        }
    }

    fun browseByProviderInSearch(mediaType: String, provider: StreamingProvider) {
        searchJob?.cancel(); searchSession.replay = { browseByProviderInSearch(mediaType, provider) }
        searchMoreJob?.cancel()
        val safeType = if (mediaType == "tv") "tv" else "movie"
        searchPaginationSource = SearchPaginationSource.Provider(safeType, provider)
        val typeLabel = str(if (safeType == "tv") R.string.home_nav_tv_shows else R.string.home_nav_movies)
        val heading = str(if (safeType == "tv") R.string.home_search_heading_tv else R.string.home_search_heading_movies, providerName(provider))
        _activeBrowseHeading.value = heading
        _searchState.update {
            it.copy(
                query = "",
                activeChip = heading, personSummary = null,
                selectedType = safeType,
                isSearching = true,
                errorMessage = null,
                page = 1,
                hasMore = false,
                isLoadingMore = false
            )
        }
        val trace = SearchTrace(heading, SearchSource.CHIP)
        val viewer = viewerStamp()
        searchJob = scope.launch {
            try {
                val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
                val isKids = _activeProfile.value.isKids
                var results = listable(tmdbClient.discoverByProvider(
                    provider = provider,
                    mediaType = safeType,
                    watchRegion = creds.watchRegion,
                    kidsMode = isKids
                ))
                if (!creds.hasTmdbKey) {
                    if (results.isEmpty()) {
                        results = listable(tmdbClient.trending(
                            mediaType = safeType,
                            timeWindow = "week",
                            kidsMode = isKids
                        ))
                    }
                    if (viewer.isCurrent()) _activeBrowseHeading.value = str(R.string.home_trending_add_key, typeLabel, providerName(provider))
                }
                if (!viewer.isCurrent()) return@launch
                _searchState.update {
                    it.copy(
                        results = results,
                        isSearching = false,
                        page = 1,
                        hasMore = results.isNotEmpty(),
                        isLoadingMore = false
                    )
                }
                logSearch(trace, results.size, hasMore = results.isNotEmpty())
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.updateFor(viewer) {
                    it.copy(isSearching = false, errorMessage = errorText(e, R.string.home_error_could_not_load, heading))
                }
            }
        }
    }

    fun loadMoreSearchResults() {
        val current = _searchState.value
        val source = searchPaginationSource ?: return
        if (current.isSearching || current.isLoadingMore || !current.hasMore) return
        if (searchMoreJob?.isActive == true) return
        val nextPage = current.page + 1
        if (nextPage > 500) {
            _searchState.update { it.copy(hasMore = false) }
            return
        }
        val gen = profileGeneration.get()
        val isKids = _activeProfile.value.isKids
        searchMoreJob = scope.launch {
            _searchState.update { it.copy(isLoadingMore = true) }
            try {
                val more = when (source) {
                    is SearchPaginationSource.Query -> tmdbClient.searchMulti(
                        query = source.query,
                        page = nextPage,
                        kidsMode = isKids
                    )
                    is SearchPaginationSource.Genre -> if (source.genreId <= 0) {
                        val type = if (source.mediaType == "tv" || source.mediaType == "movie") source.mediaType else "all"
                        tmdbClient.trending(mediaType = type, timeWindow = "week", page = nextPage, kidsMode = isKids)
                    } else {
                        tmdbClient.discoverByGenre(mediaType = source.mediaType, genreId = source.genreId, page = nextPage, kidsMode = isKids)
                    }
                    is SearchPaginationSource.Provider -> {
                        val region = withContext(Dispatchers.IO) { keyStore.getWatchRegion() }
                        tmdbClient.discoverByProvider(
                            provider = source.provider,
                            mediaType = source.mediaType,
                            watchRegion = region,
                            page = nextPage,
                            kidsMode = isKids
                        )
                    }
                    is SearchPaginationSource.Discovery -> discoverGenreBrowse(source.browse, nextPage, isKids)
                    is SearchPaginationSource.Vibe -> tmdbClient.discoverByVibe(
                        vibe = source.vibe,
                        mediaType = source.mediaType,
                        page = nextPage,
                        kidsMode = isKids
                    )
                }.filterNot { isMetaHidden(it, _hiddenKeys.value) }.let { listable(it) }
                if (profileGeneration.get() != gen || searchPaginationSource != source) return@launch
                _searchState.update { state ->
                    val merged = (state.results + more).distinctBy { "${it.mediaType}_${it.tmdbId}" }
                    state.copy(
                        results = merged,
                        page = nextPage,
                        hasMore = more.isNotEmpty() && nextPage < 500,
                        isLoadingMore = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (profileGeneration.get() == gen) _searchState.update { it.copy(isLoadingMore = false) }
            }
        }
    }

    fun setSearchMediaType(type: String) {
        val normalized = when (type.lowercase()) {
            "movie" -> "movie"
            "tv" -> "tv"
            else -> "all"
        }
        _searchState.update { it.copy(selectedType = normalized) }
        _searchState.value.personSummary?.let { _activeBrowseHeading.value = personHeading(it, normalized) }
    }

    fun clearSearch() = searchSession.clear()

    // --- Detail, Streams, AI Recap & Order Uncached ---

    internal fun refreshDetailWatchlistAndProgress() {
        val current = _detailState.value
        val meta = current.meta ?: return
        val ticket = detailRefreshGate.begin(current.refreshKey() ?: return)
        val viewer = viewerStamp()
        scope.launch(Dispatchers.IO) {
            val inList = watchProgressStore.isInWatchlist(meta.tmdbId, meta.mediaType)
            val onRadar = watchProgressStore.isOnRadar(meta.tmdbId, meta.mediaType)
            val epMap = if (meta.isTv) watchProgressStore.getEpisodeProgressMap(meta.tmdbId, current.selectedSeason) else emptyMap()
            val titleEntry = if (meta.isTv) null else watchProgressStore.getEntry(meta.tmdbId, meta.mediaType)
            withContext(Dispatchers.Main.immediate) {
                _detailState.updateFor(viewer) {
                    if (!detailRefreshGate.admits(ticket, it.refreshKey())) return@updateFor it
                    it.copy(
                        isInWatchlist = inList, isOnRadar = onRadar && viewerAllows(KidsFeature.RADAR), episodeProgressMap = epMap,
                        resumeEntry = resumableForSelection(it.meta, it.selectedEpisode, epMap, titleEntry)
                    )
                }
            }
        }
    }

    fun loadDetails(meta: MediaItemMeta) {
        detailJob?.cancel()
        seasonJob?.cancel()
        streamsJob?.cancel()
        episodeStreamJob?.cancel()
        collectionJob?.cancel()
        recapJob?.cancel()
        explainEndingJob?.cancel()
        cancelDetailWarmUp()
        _collectionInfo.value = null
        val inListHint = _watchlist.value.any {
            it.tmdbId == meta.tmdbId && it.mediaType.equals(meta.mediaType, ignoreCase = true)
        }
        val onRadarHint = _radarItems.value.any {
            it.tmdbId == meta.tmdbId && it.mediaType.equals(meta.mediaType, ignoreCase = true)
        }
        val initialMeta = if (meta.logoPath.isNullOrBlank()) {
            val heroMatch = _homeState.value.heroMeta?.takeIf {
                it.tmdbId == meta.tmdbId && it.mediaType.equals(meta.mediaType, ignoreCase = true)
            }
            if (!heroMatch?.logoPath.isNullOrBlank()) meta.copy(logoPath = heroMatch?.logoPath) else meta
        } else {
            meta
        }
        _detailState.value = HubDetailUiState(
            meta = initialMeta,
            isInWatchlist = inListHint,
            isOnRadar = onRadarHint,
            isLoadingDetails = true
        )
        val viewer = viewerStamp()
        detailJob = scope.launch {
            try {
                val (region, initialFlags) = withContext(Dispatchers.IO) {
                    keyStore.getWatchRegion() to (
                        watchProgressStore.isInWatchlist(meta.tmdbId, meta.mediaType) to
                            watchProgressStore.isOnRadar(meta.tmdbId, meta.mediaType)
                        )
                }
                _detailState.updateFor(viewer) {
                    it.copy(isInWatchlist = initialFlags.first, isOnRadar = initialFlags.second && viewerAllows(KidsFeature.RADAR))
                }
                if (!meta.isTv) refreshDetailWatchlistAndProgress() // movie resume label on open
                val result = if (meta.isTv) {
                    tmdbClient.tvDetails(meta.tmdbId, region)
                } else {
                    tmdbClient.movieDetails(meta.tmdbId, region)
                }
                val nextUnwatched = if (result.meta.isTv) {
                    withContext(Dispatchers.IO) {
                        watchProgressStore.getNextUnwatchedEpisode(result.meta.tmdbId, result.seasons)
                    }
                } else null

                val targetSeason = nextUnwatched?.first
                    ?: result.seasons.firstOrNull { it.seasonNumber > 0 }?.seasonNumber
                    ?: result.seasons.firstOrNull()?.seasonNumber
                    ?: 1
                val targetEpNum = nextUnwatched?.second
                val resolvedMeta = if (result.meta.logoPath.isNullOrBlank() && !initialMeta.logoPath.isNullOrBlank()) {
                    result.meta.copy(logoPath = initialMeta.logoPath)
                } else {
                    result.meta
                }
                if (!viewer.isCurrent()) return@launch
                val hiddenKeys = _hiddenKeys.value
                val resolvedResult = result.copy(
                    meta = resolvedMeta,
                    recommendations = admit(rated(result.recommendations.filterNot { isMetaHidden(it, hiddenKeys) }), _activeProfile.value, AdmitSource.RAW),
                    similar = admit(rated(result.similar.filterNot { isMetaHidden(it, hiddenKeys) }), _activeProfile.value, AdmitSource.RAW)
                )
                _detailState.update {
                    it.copy(
                        meta = resolvedMeta,
                        details = listedDetails(resolvedResult),
                        selectedSeason = targetSeason,
                        isLoadingDetails = false
                    )
                }
                result.collectionId?.let { colId ->
                    loadCollectionAsync(colId, result.meta.tmdbId)
                }
                if (result.meta.isTv) {
                    loadSeasonEpisodes(resolvedMeta, targetSeason, preferredEpisodeNum = targetEpNum)
                } else {
                    loadStreamsForMovie(resolvedMeta)
                    warmDetailReadOnly(resolvedMeta, season = null, episode = null)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _detailState.updateFor(viewer) {
                    it.copy(isLoadingDetails = false, errorMessage = errorText(e, R.string.home_error_details))
                }
            }
        }
    }

    internal fun loadCollectionAsync(collectionId: Int, ownerTmdbId: Int) {
        collectionJob?.cancel()
        val viewer = viewerStamp()
        collectionJob = scope.launch(Dispatchers.IO) {
            val info = runCatching { tmdbClient.getCollection(collectionId) }.getOrNull()
                ?.let { it.copy(parts = admit(rated(it.parts), _activeProfile.value, AdmitSource.RAW)) }
            if (isActive && _detailState.value.meta?.tmdbId == ownerTmdbId) {
                withContext(Dispatchers.Main.immediate) {
                    if (viewer.isCurrent()) _collectionInfo.value = info?.let { it.copy(parts = listed(it.parts)) }
                }
            }
        }
    }

    fun selectSeason(seasonNumber: Int) {
        val meta = _detailState.value.meta ?: return
        _detailState.update { it.withSeasonSelected(seasonNumber) }
        loadSeasonEpisodes(meta, seasonNumber, preferredEpisodeNum = null)
    }

    internal fun loadSeasonEpisodes(
        meta: MediaItemMeta,
        seasonNumber: Int,
        preferredEpisodeNum: Int? = null
    ) {
        seasonJob?.cancel(); seasonPreferredEpisode = preferredEpisodeNum
        val viewer = viewerStamp()
        seasonJob = scope.launch {
            val episodes = runCatching { tmdbClient.seasonEpisodes(meta.tmdbId, seasonNumber) }
                .getOrDefault(emptyList())
            val epMap = withContext(Dispatchers.IO) {
                watchProgressStore.getEpisodeProgressMap(meta.tmdbId, seasonNumber)
            }
            val selectedEp = preferredEpisodeNum?.let { num ->
                episodes.firstOrNull { it.episodeNumber == num }
            } ?: episodes.firstOrNull()
            if (!isActive || !viewer.isCurrent()) return@launch
            _detailState.update {
                it.copy(
                    seasonEpisodes = episodes,
                    selectedEpisode = selectedEp,
                    episodeProgressMap = epMap,
                    resumeEntry = resumableForSelection(meta, selectedEp, epMap, null)
                )
            }
            if (selectedEp != null) {
                meta.imdbId?.takeIf { it.isNotBlank() }?.let { imdbId ->
                    loadStreamsForEpisode(imdbId, selectedEp.seasonNumber, selectedEp.episodeNumber)
                }
                warmDetailReadOnly(meta, season = selectedEp.seasonNumber, episode = selectedEp.episodeNumber)
            }
        }
    }

    fun selectEpisode(episode: TvEpisodeMeta, debounceMs: Long = 0L) {
        val meta = _detailState.value.meta ?: return
        _detailState.update {
            it.copy(selectedEpisode = episode, resumeEntry = resumableForSelection(it.meta, episode, it.episodeProgressMap, null))
        }
        val imdbId = meta.imdbId ?: return
        episodeStreamJob?.cancel()
        episodeStreamJob = scope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            loadStreamsForEpisodeInternal(imdbId, episode.seasonNumber, episode.episodeNumber)
            if (isActive) warmDetailReadOnly(meta, season = episode.seasonNumber, episode = episode.episodeNumber)
        }
    }

    fun setEngineHandoffProvider(provider: (() -> EngineHandoff)?) {
        engineHandoffProvider = provider
    }

    fun setLivePlayerBridge(bridge: LivePlayerBridge?) {
        livePlayerBridge = bridge
    }


    // --- Settings, QR Onboarding & LAN Config ---

    fun refreshCredentials() {
        val stamp = viewerStamp()
        scope.launch(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            withContext(Dispatchers.Main.immediate) {
                if (!stamp.isCurrent()) return@withContext refreshCredentials() // ask again for whoever is here now
                _settingsState.update { it.copy(credentials = traktLogin.overlay(creds)) }
                _homeState.update { it.copy(credentials = traktLogin.overlay(creds)) }
                if (creds.hasRdAuth) {
                    refreshRdAccountStatus(forceRefresh = false)
                } else {
                    _rdAccountInfo.value = null
                }
            }
        }
    }


    private inline fun updateCredentialsOptimistically(
        crossinline transform: (HubCredentials) -> HubCredentials
    ) {
        _settingsState.update { it.copy(credentials = transform(it.credentials)) }
        _homeState.update { it.copy(credentials = transform(it.credentials)) }
    }

    fun setWatchRegion(region: String) {
        val clean = region.trim().uppercase()
        if (clean.length == 2 && clean.all { it in 'A'..'Z' }) {
            updateCredentialsOptimistically { it.copy(watchRegion = clean) }
        }
        val stamp = viewerStamp()
        scope.launch(Dispatchers.IO) {
            keyStore.setWatchRegion(region)
            val provider = _homeState.value.selectedProvider
            if (provider != StreamingProvider.ALL) {
                withContext(Dispatchers.Main.immediate) {
                    if (stamp.isCurrent()) selectProvider(provider)
                }
            }
        }
    }

    fun setPreferredSubtitleLang(lang: String) {
        val clean = lang.trim().lowercase()
        if (clean == "off" || (clean.length == 2 && clean.all { it in 'a'..'z' })) {
            updateCredentialsOptimistically { it.copy(preferredSubtitleLang = clean) }
            if (clean == "off") warmedSubtitleCache.clear()
        }
        showToast(str(R.string.home_toast_sub_lang, lang.uppercase()))
        scope.launch(Dispatchers.IO) {
            keyStore.setPreferredSubtitleLang(lang)
        }
    }

    fun setPreferredAudioLang(lang: String) {
        val clean = lang.trim().lowercase()
        if (clean.length == 2 && clean.all { it in 'a'..'z' }) {
            updateCredentialsOptimistically { it.copy(preferredAudioLang = clean) }
        }
        showToast(str(R.string.home_toast_audio_lang, lang.uppercase()))
        scope.launch(Dispatchers.IO) {
            keyStore.setPreferredAudioLang(lang)
        }
    }

    fun setTvSupportsDolbyVision(supported: Boolean) {
        updateCredentialsOptimistically { it.copy(tvSupportsDolbyVision = supported) }
        showToast(str(if (supported) R.string.home_toast_hdr_dv else R.string.home_toast_hdr_plus))
        scope.launch(Dispatchers.IO) {
            keyStore.setTvSupportsDolbyVision(supported)
        }
    }

    fun setHideCamStreams(hide: Boolean) {
        updateCredentialsOptimistically { it.copy(hideCamStreams = hide) }
        showToast(str(if (hide) R.string.home_toast_cam_hidden else R.string.home_toast_cam_shown))
        scope.launch(Dispatchers.IO) {
            keyStore.setHideCamStreams(hide)
        }
    }

    fun setAlwaysChooseSource(enabled: Boolean) {
        updateCredentialsOptimistically { it.copy(alwaysChooseSource = enabled) }
        showToast(str(if (enabled) R.string.home_toast_play_choose else R.string.home_toast_play_instant))
        scope.launch(Dispatchers.IO) {
            keyStore.setAlwaysChooseSource(enabled)
        }
    }

    fun setThemeMode(mode: String) {
        val normalized = mode.trim().lowercase().ifEmpty { "oled" }
        updateCredentialsOptimistically { it.copy(themeMode = normalized) }
        val label = str(themeModeRes(HubThemeMode.fromKey(normalized)))
        showToast(str(R.string.home_toast_theme, label))
        scope.launch(Dispatchers.IO) {
            keyStore.setThemeMode(normalized)
        }
    }

    fun setHomeLayout(layout: String) {
        val normalized = layout.trim().lowercase().ifEmpty { "left_rail" }
        updateCredentialsOptimistically { it.copy(homeLayout = normalized) }
        val label = str(homeLayoutRes(HubHomeLayout.fromKey(normalized)))
        showToast(str(R.string.home_toast_layout, label))
        scope.launch(Dispatchers.IO) {
            keyStore.setHomeLayout(normalized)
        }
    }

    fun setAmbientScreensaverEnabled(enabled: Boolean) {
        updateCredentialsOptimistically { it.copy(ambientScreensaverEnabled = enabled) }
        showToast(str(if (enabled) R.string.home_toast_screensaver_on else R.string.home_toast_screensaver_off))
        scope.launch(Dispatchers.IO) {
            keyStore.setAmbientScreensaverEnabled(enabled)
        }
    }

    fun setAutoDayNightTheme(enabled: Boolean) {
        updateCredentialsOptimistically { it.copy(autoDayNightTheme = enabled) }
        showToast(str(if (enabled) R.string.home_toast_day_night_on else R.string.home_toast_day_night_off))
        scope.launch(Dispatchers.IO) {
            keyStore.setAutoDayNightTheme(enabled)
        }
    }

    fun setHdrMode(mode: String) {
        val parsed = HdrMode.fromKey(mode)
        val detected = DisplayCapabilities.detectCurrentDisplayHdr(appContext)
        val effectiveDv = DisplayCapabilities.resolveDolbyVisionSupport(parsed, detected)
        updateCredentialsOptimistically {
            it.copy(hdrMode = parsed.key, tvSupportsDolbyVision = effectiveDv)
        }
        // A forced mode never adds what the device lacks, so the toast names what will actually play.
        val toastRes = if (parsed == HdrMode.AUTO) R.string.home_toast_hdr_auto else R.string.home_toast_hdr_mode
        showToast(str(toastRes, com.glassplayer.tv.ResolvedFormatLabel.planned(appContext, parsed).label))
        scope.launch(Dispatchers.IO) {
            keyStore.setHdrMode(parsed.key)
            keyStore.setTvSupportsDolbyVision(effectiveDv)
        }
    }

    fun setCinemaClarity(clarity: String) {
        val parsed = CinemaClarity.fromKey(clarity)
        updateCredentialsOptimistically { it.copy(cinemaClarity = parsed.key) }
        showToast(str(R.string.home_toast_clarity, str(cinemaClarityRes(parsed))))
        scope.launch(Dispatchers.IO) {
            keyStore.setCinemaClarity(parsed.key)
        }
    }

    fun prepareAndLaunchSystemVoice(
        activeMovie: ActiveMovieContext? = null,
        chapters: List<MediaChapter> = emptyList(),
        srtPath: String? = null
    ) {
        // Always try OpenAI Audio (gpt-transcribe) first; automatically falls back to
        // headless Android SpeechRecognizer if the BLE remote mic delivers zero AudioRecord frames.
        startVoiceCapture(activeMovie = activeMovie, chapters = chapters, srtPath = srtPath)
    }


    fun onAppBackground() {
        appInBackground = true
        homeSelfHeal.onBackground()
        dismissVoiceImpl(backgrounded = true)
        cloudOrderPollJob?.cancel()
        stopLanConfigServer()
    }

    fun close() {
        connectivityRetry?.stop()
        connectivityRetry = null
        runCatching { appContext.unregisterReceiver(screenReceiver) }
        cloudOrderPollJob?.cancel()
        homeRefreshJob?.cancel()
        traktSyncJob?.cancel()
        continueWatchingRefreshJob?.cancel()
        heroLogoJob?.cancel()
        translateSubtitlesJob?.cancel()
        aiChaptersJob?.cancel()
        autoRescueSubJob?.cancel()
        tasteDnaJob?.cancel()
        preloadJob?.cancel()
        providerLoadJob?.cancel()
        providerMoreJob?.cancel()
        posterGridMoreJob?.cancel()
        searchJob?.cancel()
        detailJob?.cancel()
        seasonJob?.cancel()
        streamsJob?.cancel()
        episodeStreamJob?.cancel()
        introDbJob?.cancel()
        playerMetadataJob?.cancel()
        onlineSubtitlesJob?.cancel()
        sceneJumpJob?.cancel()
        personCreditsJob?.cancel()
        collectionJob?.cancel()
        recapJob?.cancel()
        explainEndingJob?.cancel()
        radarCheckJob?.cancel()
        newEpisodeCheckJob?.cancel()
        rdAccountJob?.cancel()
        addonHealthJob?.cancel()
        updateCheckJob?.cancel()
        updateDownloadJob?.cancel()
        resolveJob?.cancel()
        networkRecovery.cancel()
        stopLanConfigServer()
        voiceAttempts.end("closed")
        watchPartyClient.stop()
        voiceAudioCapture.stop()
        scope.cancel()
        homeSelfHeal.close()
    }


    // --- Thin Member Wrappers (preserves `viewModel::method` callable references & cross-package callers) ---

    // Playback (HubViewModelPlayback.kt)
    fun orderUncachedStream(stream: RankedStream) = orderUncachedStreamImpl(stream)
    fun cancelSmartPlay() = cancelSmartPlayImpl()
    fun translateSubtitlesForActiveSession(targetLang: String, onLoaded: (uri: String, label: String, lang: String) -> Unit) =
        translateSubtitlesForActiveSessionImpl(targetLang, onLoaded)
    fun findNextSrtCueForActiveSession(positionSec: Double): Pair<Double, String>? =
        findNextSrtCueForActiveSessionImpl(positionSec)
    suspend fun autoFetchPreferredSubtitle(session: HubPlaybackSession, langCode: String): File? =
        autoFetchPreferredSubtitleImpl(session, langCode)
    fun autoRescueMissingSubtitles(preferredLang: String, onLoaded: (uri: String, label: String, lang: String?) -> Unit) =
        autoRescueMissingSubtitlesImpl(preferredLang, onLoaded)
    fun downloadOnlineSubtitle(option: OnlineSubtitleOption, onLoaded: (uri: String, label: String, lang: String?) -> Unit) =
        downloadOnlineSubtitleImpl(option, onLoaded)
    suspend fun resolveExternalAudioUrl(stream: ScraperStream): String? =
        resolveExternalAudioUrlImpl(stream)
    fun resumeContinueWatching(entry: WatchProgressEntry) = resumeContinueWatchingImpl(entry)
    fun onPlaybackNetworkError(playbackId: Long, streamUrl: String, errorCode: Int, positionMs: Long) =
        onPlaybackNetworkErrorImpl(playbackId, streamUrl, errorCode, positionMs)

    fun onSuspectedPlaceholderClip(streamUrl: String, durationSec: Double) =
        onSuspectedPlaceholderClipImpl(streamUrl, durationSec)

    // Voice & AI (HubViewModelVoiceAndAi.kt)
    fun requestRecap(title: String, mediaType: String, season: Int? = null, episode: Int? = null, overview: String? = null) =
        requestRecapImpl(title, mediaType, season, episode, overview)
    fun dismissRecap() = dismissRecapImpl()
    fun requestExplainEnding(title: String, mediaType: String, season: Int? = null, episode: Int? = null, overview: String? = null) =
        requestExplainEndingImpl(title, mediaType, season, episode, overview)
    fun dismissExplainEnding() = dismissExplainEndingImpl()
    fun generateAiChaptersForActiveSession() = generateAiChaptersForActiveSessionImpl()
    fun stopVoiceCapture() = stopVoiceCaptureImpl()
    fun dismissVoice() = dismissVoiceImpl()
    fun selectDisambiguationCandidate(index: Int) = selectDisambiguationCandidateImpl(index)
    fun selectSceneCandidate(candidate: SceneCandidate) = selectSceneCandidateImpl(candidate)
    fun consumePendingSceneSeek() = consumePendingSceneSeekImpl()
    fun triggerPendingSceneJumpIfNeeded(session: HubPlaybackSession, durationSec: Double, chapters: List<MediaChapter>) =
        triggerPendingSceneJumpIfNeededImpl(session, durationSec, chapters)

    // Social, Cloud & Ops (HubViewModelSocialAndOps.kt)
    fun checkAddonsHealth() = checkAddonsHealthImpl()
    fun testOpenAiKey() = testOpenAiKeyImpl()
    fun testWifiSpeed() = testWifiSpeedImpl()
    fun dismissUpdateBanner() = dismissUpdateBannerImpl()
    fun toggleQualityRadar(detail: MediaDetailsResult, target: RadarTargetQuality = RadarTargetQuality.FOUR_K) =
        toggleQualityRadarImpl(detail, target)
    fun removeRadarItem(tmdbId: Int, mediaType: String) = removeRadarItemImpl(tmdbId, mediaType)
    fun loadTorrentDetails(torrent: RdTorrent) = loadTorrentDetailsImpl(torrent)
    fun dismissTorrentDetails() = dismissTorrentDetailsImpl()
    fun playTorrentFile(torrent: RdTorrent, file: RdTorrentFile, details: RdTorrentDetails) =
        playTorrentFileImpl(torrent, file, details)
    fun playRdTorrent(torrent: RdTorrent) = playRdTorrentImpl(torrent)
    fun deleteRdTorrent(torrent: RdTorrent) = deleteRdTorrentImpl(torrent)
    fun startLanConfigServer() = startLanConfigServerImpl()
    fun stopLanConfigServer() = stopLanConfigServerImpl()
    fun resetPhoneLink() = resetPhoneLinkImpl()
    fun startRdDeviceAuth() = startRdDeviceAuthImpl()
    fun disconnectRd() = disconnectRdImpl()
    fun startTraktDeviceAuth() = startTraktDeviceAuthImpl()
    fun disconnectTrakt() = disconnectTraktImpl()

    suspend fun syncTraktNow() = trackTraktSync { syncTraktNowImpl() }
    fun broadcastWatchPartyPlayback(action: String, positionSec: Double = 0.0, title: String = "", tmdbId: Int = 0, mediaType: String = "movie") =
        broadcastWatchPartyPlaybackImpl(action, positionSec, title, tmdbId, mediaType)
    fun triggerSmartLights(event: String, title: String = "") = triggerSmartLightsImpl(event, title)

    companion object {
        internal fun isMetaHidden(meta: MediaItemMeta, hidden: Set<String>): Boolean {
            if (hidden.isEmpty()) return false
            val type = meta.mediaType.lowercase()
            return "$type:${meta.tmdbId}" in hidden || "${type}_${meta.tmdbId}" in hidden
        }
    }
}

/**
 * Interleaves movie and TV show lists cleanly (`m0, s0, m1, s1...`) while deduplicating
 * by `mediaType:tmdbId`.
 */
internal fun interleaveMediaLists(
    movies: List<MediaItemMeta>,
    shows: List<MediaItemMeta>
): List<MediaItemMeta> {
    val uniqueMovies = movies.distinctBy { "${it.mediaType.lowercase()}:${it.tmdbId}" }
    val uniqueShows = shows.distinctBy { "${it.mediaType.lowercase()}:${it.tmdbId}" }
    val result = ArrayList<MediaItemMeta>(uniqueMovies.size + uniqueShows.size)
    val seen = HashSet<String>(uniqueMovies.size + uniqueShows.size)
    val maxLen = maxOf(uniqueMovies.size, uniqueShows.size)
    for (i in 0 until maxLen) {
        if (i < uniqueMovies.size) {
            val item = uniqueMovies[i]
            if (seen.add("${item.mediaType.lowercase()}:${item.tmdbId}")) {
                result.add(item)
            }
        }
        if (i < uniqueShows.size) {
            val item = uniqueShows[i]
            if (seen.add("${item.mediaType.lowercase()}:${item.tmdbId}")) {
                result.add(item)
            }
        }
    }
    return result
}
