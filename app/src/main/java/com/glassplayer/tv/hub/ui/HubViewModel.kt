package com.glassplayer.tv.hub.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.FileProvider
import com.glassplayer.tv.EngineHandoff
import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.OnlineSubtitleOption
import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.SkipSegmentKind
import com.glassplayer.tv.SkippableSegment
import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.XRayCastMember
import com.glassplayer.tv.hub.data.*
import com.glassplayer.tv.hub.voice.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class HubPlaybackSession(
    val request: MediaRequest,
    val startPosMs: Long = 0L,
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
    val initialPlaybackSpeed: Double = 1.0,
    val initialSubDelaySec: Double = 0.0,
    val castMembers: List<XRayCastMember> = emptyList(),
    val preferredShowAudioLang: String? = null,
    val preferredShowSubLang: String? = null,
    val preferredShowSubsOff: Boolean = false
) {
    val upNextLabel: String?
        get() = nextEpisode?.let { "Up Next · S${it.seasonNumber}E${it.episodeNumber} ${it.title}" }
}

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
    val errorMessage: String? = null,
    val credentials: HubCredentials = HubCredentials()
)

data class HubSearchUiState(
    val query: String = "",
    val results: List<MediaItemMeta> = emptyList(),
    val isSearching: Boolean = false,
    val activeChip: String? = null,
    val errorMessage: String? = null,
    val selectedType: String = "all"
)

data class HubDetailUiState(
    val meta: MediaItemMeta? = null,
    val details: MediaDetailsResult? = null,
    val selectedSeason: Int = 1,
    val seasonEpisodes: List<TvEpisodeMeta> = emptyList(),
    val selectedEpisode: TvEpisodeMeta? = null,
    val episodeProgressMap: Map<Int, WatchProgressEntry> = emptyMap(),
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
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val keyStore = SecureKeyStore(appContext)
    private val playerPrefs = PlayerPrefs(appContext)
    val profileStore = ProfileStore(appContext, keyStore)
    val updateChecker = AppUpdateChecker()
    val tmdbClient = TmdbClient(keyStore)
    val realDebridClient = RealDebridClient(keyStore)
    val scraperClient = StreamScraperClient(keyStore)
    val subtitleClient = SubtitleDownloadClient(appContext, keyStore)
    val watchProgressStore = WatchProgressStore(appContext)
    val introDbClient = IntroDbClient()
    val homeCacheClient = HomeCacheClient()

    val currentAppVersion: String = runCatching {
        appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "3.5.0"

    private val openAiClient = OpenAiVoiceClient(apiKeyProvider = { keyStore.getOpenAiApiKey().orEmpty() })
    private val sceneJumpResolver = SceneJumpResolver(
        matcherClient = openAiClient,
        cacheDir = File(appContext.cacheDir, "scene_transcripts")
    )
    private val voiceAudioCapture = VoiceAudioCapture()
    private var androidSpeechRecognizer: SpeechRecognizer? = null

    private var lanConfigServer: LanConfigServer? = null
    private var lanServerJob: Job? = null
    private var rdPollJob: Job? = null
    private var traktPollJob: Job? = null
    private var cloudOrderPollJob: Job? = null
    private var voiceCaptureJob: Job? = null
    private var resolveJob: Job? = null
    private var homeRefreshJob: Job? = null
    private var heroLogoJob: Job? = null
    private var providerLoadJob: Job? = null
    private var providerMoreJob: Job? = null
    private var posterGridMoreJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var seasonJob: Job? = null
    private var streamsJob: Job? = null
    private var episodeStreamJob: Job? = null
    private var introDbJob: Job? = null
    private var playerMetadataJob: Job? = null
    private var onlineSubtitlesJob: Job? = null
    private var personCreditsJob: Job? = null
    private var collectionJob: Job? = null
    private var radarCheckJob: Job? = null
    private var newEpisodeCheckJob: Job? = null
    private var explainEndingJob: Job? = null
    private var rdAccountJob: Job? = null
    private var addonHealthJob: Job? = null
    private var updateCheckJob: Job? = null
    private var updateDownloadJob: Job? = null
    private var openAiKeyTestJob: Job? = null
    private var wifiSpeedTestJob: Job? = null
    private var translateSubtitlesJob: Job? = null
    private var aiChaptersJob: Job? = null
    private var autoRescueSubJob: Job? = null
    private var tasteDnaJob: Job? = null
    private var preloadJob: Job? = null
    private var warmDetailReadOnlyJob: Job? = null
    private var playFocusDwellJob: Job? = null
    private val warmedSubtitleCache = ConcurrentHashMap<String, Pair<Long, File>>()
    @Volatile
    private var warmedStreamKey: String? = null
    @Volatile
    private var warmedStreamTopHash: String? = null
    @Volatile
    private var warmedStreamStartedAtMs: Long = 0L
    @Volatile
    private var inFlightWarmResolve: Deferred<ResolvedStreamResult?>? = null
    private val prefetchedNextStreams = ConcurrentHashMap<String, List<RankedStream>>()
    private val prefetchedNextStreamJobs = ConcurrentHashMap<String, Job>()
    private val prefetchedNextResolved = ConcurrentHashMap<String, Deferred<ResolvedStreamResult?>>()
    private var lastTasteDnaProfileId: String? = null
    private var lastNewEpisodeCheckAtMs: Long = 0L
    private var lastNewEpisodeCheckKey: String = ""
    private val shownSurpriseIds = LinkedHashSet<Int>()
    private val providerPicksCache = LinkedHashMap<String, List<MediaItemMeta>>()
    private var activePlayerChapters: List<MediaChapter> = emptyList()
    private var activePlayerSrtPath: String? = null
    private var lastVoiceMovieContext: ActiveMovieContext? = null
    private val trackedOrderingIds = LinkedHashSet<String>()
    private var onlineSubtitleCandidates: List<OnlineSubtitleCandidate> = emptyList()
    private var engineHandoffProvider: (() -> EngineHandoff)? = null
    @Volatile
    private var livePlayerBridge: LivePlayerBridge? = null
    @Volatile
    private var preferSystemSpeechRecognizer: Boolean = false
    @Volatile
    private var lastCuratedInCloudKeys: Set<String> = emptySet()
    private val profileGeneration = AtomicLong(0L)

    private val backStack = mutableListOf<HubRoute>(HubRoute.Home)
    private val _currentRoute = MutableStateFlow<HubRoute>(HubRoute.Home)
    val currentRoute: StateFlow<HubRoute> = _currentRoute.asStateFlow()

    private val _homeState = MutableStateFlow(HubHomeUiState())
    val homeState: StateFlow<HubHomeUiState> = _homeState.asStateFlow()

    private val _watchlist = MutableStateFlow<List<WatchlistItem>>(emptyList())
    val watchlist: StateFlow<List<WatchlistItem>> = _watchlist.asStateFlow()

    private val _searchState = MutableStateFlow(HubSearchUiState())
    val searchState: StateFlow<HubSearchUiState> = _searchState.asStateFlow()

    private val _activeBrowseHeading = MutableStateFlow<String?>(null)
    val activeBrowseHeading: StateFlow<String?> = _activeBrowseHeading.asStateFlow()

    private val _detailState = MutableStateFlow(HubDetailUiState())
    val detailState: StateFlow<HubDetailUiState> = _detailState.asStateFlow()

    private val _currentAvailableStreams = MutableStateFlow<List<ScraperStream>>(emptyList())
    val currentAvailableStreams: StateFlow<List<ScraperStream>> = _currentAvailableStreams.asStateFlow()

    private val _cloudState = MutableStateFlow(RdCloudUiState())
    val cloudState: StateFlow<RdCloudUiState> = _cloudState.asStateFlow()

    private val detectedDisplayHdr: HdrMode by lazy {
        DisplayCapabilities.detectCurrentDisplayHdr(appContext)
    }

    fun effectiveDolbyVisionSupport(creds: HubCredentials = keyStore.getCredentials()): Boolean =
        DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.fromKey(creds.hdrMode), detectedDisplayHdr)

    private val watchPartyClient = WatchPartyClient()
    @Volatile
    private var suppressWatchPartyBroadcastUntilMs: Long = 0L
    private val _watchPartyState = MutableStateFlow(WatchPartyState())
    val watchPartyState: StateFlow<WatchPartyState> = _watchPartyState.asStateFlow()

    private val _settingsState = MutableStateFlow(HubSettingsUiState())
    val settingsState: StateFlow<HubSettingsUiState> = _settingsState.asStateFlow()

    private val _voiceAmplitude = MutableStateFlow(0f)
    val voiceAmplitude: StateFlow<Float> = _voiceAmplitude.asStateFlow()

    private val _speechFallbackNonce = MutableStateFlow(0)
    val speechFallbackNonce: StateFlow<Int> = _speechFallbackNonce.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _pendingSceneSeekSec = MutableStateFlow<Double?>(null)
    val pendingSceneSeekSec: StateFlow<Double?> = _pendingSceneSeekSec.asStateFlow()

    private val _externalSkipSegments = MutableStateFlow<List<SkippableSegment>>(emptyList())
    val externalSkipSegments: StateFlow<List<SkippableSegment>> = _externalSkipSegments.asStateFlow()

    private val _onlineSubtitles = MutableStateFlow<List<OnlineSubtitleOption>>(emptyList())
    val onlineSubtitles: StateFlow<List<OnlineSubtitleOption>> = _onlineSubtitles.asStateFlow()

    private val _isSearchingOnlineSubtitles = MutableStateFlow(false)
    val isSearchingOnlineSubtitles: StateFlow<Boolean> = _isSearchingOnlineSubtitles.asStateFlow()

    private val _radarItems = MutableStateFlow<List<QualityRadarItem>>(emptyList())
    val radarItems: StateFlow<List<QualityRadarItem>> = _radarItems.asStateFlow()

    private val _collectionInfo = MutableStateFlow<CollectionInfo?>(null)
    val collectionInfo: StateFlow<CollectionInfo?> = _collectionInfo.asStateFlow()

    private val _newEpisodeBadges = MutableStateFlow<Map<Int, String>>(emptyMap())
    val newEpisodeBadges: StateFlow<Map<Int, String>> = _newEpisodeBadges.asStateFlow()

    private val _surprisePick = MutableStateFlow<MediaItemMeta?>(null)
    val surprisePick: StateFlow<MediaItemMeta?> = _surprisePick.asStateFlow()

    private val _profiles = MutableStateFlow<List<UserProfile>>(emptyList())
    val profiles: StateFlow<List<UserProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow(
        UserProfile(id = "default", name = "Main", avatarColorHex = 0xFF4A90E2L)
    )
    val activeProfile: StateFlow<UserProfile> = _activeProfile.asStateFlow()

    private val _showProfilePickerOnLaunch = MutableStateFlow(false)
    val showProfilePickerOnLaunch: StateFlow<Boolean> = _showProfilePickerOnLaunch.asStateFlow()

    private val _rdAccountInfo = MutableStateFlow<RdAccountInfo?>(null)
    val rdAccountInfo: StateFlow<RdAccountInfo?> = _rdAccountInfo.asStateFlow()

    private val _addonHealth = MutableStateFlow<List<AddonHealthStatus>>(emptyList())
    val addonHealth: StateFlow<List<AddonHealthStatus>> = _addonHealth.asStateFlow()

    private val _isCheckingAddons = MutableStateFlow(false)
    val isCheckingAddons: StateFlow<Boolean> = _isCheckingAddons.asStateFlow()

    private val _availableUpdate = MutableStateFlow<AppUpdateInfo?>(null)
    val availableUpdate: StateFlow<AppUpdateInfo?> = _availableUpdate.asStateFlow()

    private val _updateDismissed = MutableStateFlow(false)
    val updateDismissed: StateFlow<Boolean> = _updateDismissed.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _updateDownloadProgress = MutableStateFlow<Int?>(null)
    val updateDownloadProgress: StateFlow<Int?> = _updateDownloadProgress.asStateFlow()

    private val _openAiKeyTestStatus = MutableStateFlow<String?>(null)
    val openAiKeyTestStatus: StateFlow<String?> = _openAiKeyTestStatus.asStateFlow()

    private val _isTestingOpenAiKey = MutableStateFlow(false)
    val isTestingOpenAiKey: StateFlow<Boolean> = _isTestingOpenAiKey.asStateFlow()

    private val _measuredWifiMbps = MutableStateFlow(playerPrefs.measuredWifiMbps)
    val measuredWifiMbps: StateFlow<Int> = _measuredWifiMbps.asStateFlow()

    private val _isTestingWifiSpeed = MutableStateFlow(false)
    val isTestingWifiSpeed: StateFlow<Boolean> = _isTestingWifiSpeed.asStateFlow()

    private val _hiddenKeys = MutableStateFlow<Set<String>>(emptySet())
    val hiddenKeys: StateFlow<Set<String>> = _hiddenKeys.asStateFlow()

    private val _watchedKeys = MutableStateFlow<Set<String>>(emptySet())
    val watchedKeys: StateFlow<Set<String>> = _watchedKeys.asStateFlow()

    private val _whatDidTheySayNonce = MutableStateFlow(0)
    val whatDidTheySayNonce: StateFlow<Int> = _whatDidTheySayNonce.asStateFlow()

    private val _isTranslatingSubtitles = MutableStateFlow(false)
    val isTranslatingSubtitles: StateFlow<Boolean> = _isTranslatingSubtitles.asStateFlow()

    private val _aiChapters = MutableStateFlow<List<MediaChapter>>(emptyList())
    val aiChapters: StateFlow<List<MediaChapter>> = _aiChapters.asStateFlow()

    private val _isGeneratingAiChapters = MutableStateFlow(false)
    val isGeneratingAiChapters: StateFlow<Boolean> = _isGeneratingAiChapters.asStateFlow()

    private val _tasteDnaTitle = MutableStateFlow<String?>(null)
    val tasteDnaTitle: StateFlow<String?> = _tasteDnaTitle.asStateFlow()

    private val _tasteDnaItems = MutableStateFlow<List<MediaItemMeta>>(emptyList())
    val tasteDnaItems: StateFlow<List<MediaItemMeta>> = _tasteDnaItems.asStateFlow()

    private val voiceDelegate = object : VoiceHubDelegate {
        override suspend fun searchTitles(
            query: String,
            mediaType: MediaKind,
            yearHint: Int?,
            animatedHint: Boolean?
        ): List<VoiceMediaCandidate> {
            val raw = runCatching { tmdbClient.searchMulti(query, kidsMode = _activeProfile.value.isKids) }.getOrDefault(emptyList())
            val filtered = when (mediaType) {
                MediaKind.MOVIE -> raw.filter { it.isMovie }.ifEmpty { raw }
                MediaKind.TV -> raw.filter { it.isTv }.ifEmpty { raw }
                MediaKind.ANY -> raw
            }
            return filtered.mapIndexed { idx, item ->
                item.toVoiceCandidate(popularityRank = (filtered.size - idx).toDouble())
            }
        }

        override suspend fun findSimilar(
            referenceTitle: String,
            filters: RecommendationFilters,
            curatedTitles: List<String>
        ): List<VoiceMediaCandidate> {
            val collected = LinkedHashMap<Int, MediaItemMeta>()
            val refMatch = runCatching { tmdbClient.searchMulti(referenceTitle).firstOrNull() }.getOrNull()
            if (refMatch != null) {
                val details = runCatching {
                    if (refMatch.isTv) tmdbClient.tvDetails(refMatch.tmdbId, keyStore.getWatchRegion())
                    else tmdbClient.movieDetails(refMatch.tmdbId, keyStore.getWatchRegion())
                }.getOrNull()
                details?.recommendations?.forEach { collected[it.tmdbId] = it }
                details?.similar?.forEach { collected.putIfAbsent(it.tmdbId, it) }
            }
            val curatedHits = coroutineScope {
                curatedTitles.take(8).map { title ->
                    async(Dispatchers.IO) {
                        runCatching { tmdbClient.searchMulti(title).firstOrNull() }.getOrNull()
                    }
                }.awaitAll()
            }
            curatedHits.filterNotNull().forEach { hit ->
                collected.putIfAbsent(hit.tmdbId, hit)
            }
            val filtered = collected.values.filter { item ->
                (filters.minYear == null || (item.year ?: 9999) >= filters.minYear) &&
                    (filters.maxYear == null || (item.year ?: 0) <= filters.maxYear) &&
                    (filters.maxRuntimeMin == null || (item.runtimeMin ?: 0) <= filters.maxRuntimeMin) &&
                    (filters.animatedHint == null || item.genres.any { it.equals("Animation", true) } == filters.animatedHint) &&
                    (filters.genre.isNullOrBlank() || item.genres.any { it.contains(filters.genre, true) })
            }.ifEmpty { collected.values.toList() }

            return filtered.take(20).mapIndexed { idx, item ->
                item.toVoiceCandidate(popularityRank = (20 - idx).toDouble())
            }
        }

        override suspend fun resolveCuratedList(
            heading: String,
            titles: List<CuratedTitleQuery>,
            onlyInCloud: Boolean
        ): List<MediaItemMeta> = coroutineScope {
            val isKids = _activeProfile.value.isKids
            val torrentsDeferred = async(Dispatchers.IO) {
                if (keyStore.getCredentials().hasRdAuth) {
                    runCatching { realDebridClient.getTorrents(limit = 200) }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
            }
            val resolvedDeferreds = titles.take(16).map { query ->
                async(Dispatchers.IO) {
                    val raw = runCatching {
                        tmdbClient.searchMulti(query.title, kidsMode = isKids)
                    }.getOrDefault(emptyList())
                    if (raw.isEmpty()) return@async null
                    val byType = when (query.mediaType.lowercase()) {
                        "tv" -> raw.filter { it.isTv }.ifEmpty { raw }
                        "movie" -> raw.filter { it.isMovie }.ifEmpty { raw }
                        else -> raw
                    }
                    val normTarget = normalizeTitleForCloudMatch(query.title)
                    byType.minByOrNull { candidate ->
                        val exactTitlePenalty = if (normalizeTitleForCloudMatch(candidate.title) == normTarget) 0 else 100
                        val yearPenalty = if (query.year != null && candidate.year != null) {
                            kotlin.math.abs(candidate.year - query.year).coerceAtMost(50)
                        } else if (query.year != null) {
                            15
                        } else {
                            0
                        }
                        exactTitlePenalty + yearPenalty
                    } ?: byType.firstOrNull()
                }
            }
            val ordered = LinkedHashMap<String, MediaItemMeta>()
            resolvedDeferreds.awaitAll().filterNotNull().forEach { meta ->
                ordered.putIfAbsent("${meta.mediaType}:${meta.tmdbId}", meta)
            }
            val resolvedList = ordered.values.toList()
            val torrents = torrentsDeferred.await()
            val cloudKeys = matchMediaItemsInCloud(resolvedList, torrents)
            lastCuratedInCloudKeys = cloudKeys
            if (onlyInCloud && cloudKeys.isNotEmpty()) {
                resolvedList.filter { "${it.mediaType}:${it.tmdbId}" in cloudKeys }
            } else {
                resolvedList
            }
        }

        override suspend fun discoverByProvider(
            providerName: String,
            genre: String?,
            maxRuntimeMin: Int?,
            minYear: Int?,
            mediaType: MediaKind
        ): List<VoiceMediaCandidate> = discoverWithConstraints(
            providerName = providerName,
            genre = genre,
            maxRuntimeMin = maxRuntimeMin,
            minYear = minYear,
            maxYear = null,
            originalLanguage = null,
            mediaType = mediaType
        )

        override suspend fun discoverWithConstraints(
            providerName: String,
            genre: String?,
            maxRuntimeMin: Int?,
            minYear: Int?,
            maxYear: Int?,
            originalLanguage: String?,
            mediaType: MediaKind
        ): List<VoiceMediaCandidate> {
            val provider = StreamingProvider.fromName(providerName) ?: StreamingProvider.ALL
            val typeStr = if (mediaType == MediaKind.TV) "tv" else "movie"
            val items = runCatching {
                tmdbClient.discoverByProvider(
                    provider = provider,
                    mediaType = typeStr,
                    watchRegion = keyStore.getWatchRegion(),
                    genreName = genre,
                    minYear = minYear,
                    maxYear = maxYear,
                    maxRuntimeMin = maxRuntimeMin,
                    withOriginalLanguage = originalLanguage,
                    kidsMode = _activeProfile.value.isKids
                )
            }.getOrDefault(emptyList())
            return items.take(20).mapIndexed { idx, item ->
                item.toVoiceCandidate(popularityRank = (20 - idx).toDouble())
            }
        }

        override suspend fun generateRecap(
            title: String,
            mediaType: MediaKind,
            season: Int?,
            episode: Int?
        ): List<String> {
            val match = runCatching { tmdbClient.searchMulti(title).firstOrNull() }.getOrNull()
            val resolvedType = when (mediaType) {
                MediaKind.TV -> "tv"
                MediaKind.MOVIE -> "movie"
                MediaKind.ANY -> if (match?.isTv == true) "tv" else "movie"
            }
            val result = openAiClient.generateSpoilerFreeRecap(
                title = match?.title ?: title,
                mediaType = resolvedType,
                season = season,
                episode = episode,
                overview = match?.overview
            )
            return result.getOrElse { err ->
                throw IllegalStateException(err.message ?: "Unable to generate recap")
            }
        }

        override suspend fun resolveSceneInActiveMovie(
            sceneQuery: String,
            activeMovie: ActiveMovieContext
        ): List<SceneCandidate> {
            val durationMs = ((activeMovie.durationSec ?: 0.0) * 1000.0).toLong()
            val srtPath = activePlayerSrtPath
            val preferredLang = keyStore.getPreferredSubtitleLang()
            return sceneJumpResolver.resolve(
                movieTitle = activeMovie.title,
                year = activeMovie.year,
                tmdbId = activeMovie.tmdbId,
                sceneQuery = sceneQuery,
                durationMs = durationMs,
                chapters = activePlayerChapters,
                season = activeMovie.season,
                episode = activeMovie.episode,
                srtProvider = {
                    val existing = srtPath?.let { File(it) }?.takeIf { it.exists() }
                    if (existing != null) {
                        runCatching { existing.readText(Charsets.UTF_8) }.getOrNull()
                    } else {
                        val downloaded = runCatching {
                            subtitleClient.searchAndDownloadBestSubtitle(
                                tmdbId = activeMovie.tmdbId,
                                title = activeMovie.title,
                                mediaType = if (activeMovie.mediaType == MediaKind.TV) "tv" else "movie",
                                season = activeMovie.season,
                                episode = activeMovie.episode,
                                preferredLang = preferredLang
                            )
                        }.getOrNull()
                        downloaded?.takeIf { it.exists() }?.let { file ->
                            activePlayerSrtPath = file.absolutePath
                            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                        }
                    }
                }
            )
        }

        override suspend fun answerMovieQuestionSoFar(
            question: String,
            activeMovie: ActiveMovieContext?
        ): VoiceSessionState.ResolvedMovieAnswer? {
            val movie = activeMovie ?: return null
            val cutoffSec = movie.currentPositionSec
                ?: livePlayerBridge?.getPositionMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
                ?: 0.0
            val cutoffLabel = formatSecondsClock(cutoffSec)
            val session = (_currentRoute.value as? HubRoute.Player)?.session
            val dialogueUpToNow = withContext(Dispatchers.IO) {
                val srtFile = ensureActiveSrtFile(movie, session)
                if (srtFile != null && srtFile.exists()) {
                    SceneJumpResolver.extractDialogueUpTo(srtFile, cutoffSec)
                } else {
                    ""
                }
            }
            val answer = openAiClient.answerMovieQuestionSoFar(
                title = movie.title,
                question = question,
                dialogueUpToNow = dialogueUpToNow,
                cutoffLabel = cutoffLabel
            ).getOrElse { err ->
                throw IllegalStateException(err.message ?: "Unable to answer question")
            }
            return VoiceSessionState.ResolvedMovieAnswer(
                title = movie.title,
                question = question,
                answer = answer,
                cutoffLabel = cutoffLabel
            )
        }

        override suspend fun triggerWhatDidTheySay(): Boolean {
            val bridge = livePlayerBridge
            if (bridge != null) {
                withContext(Dispatchers.Main.immediate) {
                    bridge.triggerWhatDidTheySay()
                }
                return true
            }
            if (_currentRoute.value is HubRoute.Player) {
                _whatDidTheySayNonce.update { it + 1 }
                return true
            }
            return false
        }
    }

    val voiceController = VoiceSessionController(
        intentClient = openAiClient,
        delegate = voiceDelegate
    )
    val voiceState: StateFlow<VoiceSessionState> = voiceController.state

    init {
        val loadedProfiles = profileStore.getProfiles()
        val active = profileStore.getActiveProfile()
        _profiles.value = loadedProfiles
        _activeProfile.value = active
        watchProgressStore.setActiveProfileId(active.id)
        if (loadedProfiles.size > 1) {
            _showProfilePickerOnLaunch.value = true
            navigateTo(HubRoute.Profiles)
        }
        refreshHome()
        checkForAppUpdate(forceRefresh = false)
        // Keep Phone Companion / LAN server lightly reachable for /remote & /play
        startLanConfigServer()
    }

    // --- Navigation ---

    private fun cancelPlayerBackgroundJobs() {
        introDbJob?.cancel()
        playerMetadataJob?.cancel()
        onlineSubtitlesJob?.cancel()
        translateSubtitlesJob?.cancel()
        aiChaptersJob?.cancel()
        autoRescueSubJob?.cancel()
        _externalSkipSegments.value = emptyList()
        _onlineSubtitles.value = emptyList()
        _isSearchingOnlineSubtitles.value = false
        onlineSubtitleCandidates = emptyList()
    }

    fun navigateTo(route: HubRoute) {
        if (backStack.lastOrNull() == route) return
        if (backStack.lastOrNull() is HubRoute.Detail && route !is HubRoute.Player && route !is HubRoute.Detail) {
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
        _currentRoute.value = route
        when (route) {
            HubRoute.Home, HubRoute.Library -> refreshContinueWatchingAndCreds()
            is HubRoute.Detail -> loadDetails(route.meta)
            HubRoute.Cloud -> refreshCloudTorrents()
            HubRoute.Settings -> {
                refreshCredentials()
                checkAddonsHealth()
            }
            HubRoute.Profiles -> {
                _profiles.value = profileStore.getProfiles()
                _activeProfile.value = profileStore.getActiveProfile()
            }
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
        _showProfilePickerOnLaunch.value = false
        navigateTo(
            HubRoute.Detail(
                MediaItemMeta(
                    tmdbId = tmdbId,
                    mediaType = normalized,
                    title = "Loading..."
                )
            )
        )
    }

    // --- Multi-Profile, PIN Lock & Kids Mode ---

    fun dismissProfilePickerOnLaunch() {
        _showProfilePickerOnLaunch.value = false
        if (_currentRoute.value == HubRoute.Profiles) {
            if (!navigateBack()) {
                navigateTo(HubRoute.Home)
            }
        }
    }

    fun verifyProfilePin(profileId: String, pin: String): Boolean {
        val attempt = pin.trim()
        if (attempt.length != 4 || !attempt.all { it.isDigit() }) return false
        return profileStore.verifyPin(profileId, attempt)
    }

    private fun cancelProfileScopedJobs() {
        resolveJob?.cancel()
        providerLoadJob?.cancel()
        searchJob?.cancel()
        radarCheckJob?.cancel()
        episodeStreamJob?.cancel()
        tasteDnaJob?.cancel()
        cancelDetailWarmUp()
    }

    fun switchProfile(profileId: String, pinAttempt: String? = null): Boolean {
        val target = profileStore.getProfiles().firstOrNull { it.id == profileId } ?: return false
        if (target.hasPin) {
            val attempt = pinAttempt?.trim().orEmpty()
            if (attempt.length != 4 || !profileStore.verifyPin(target.id, attempt)) {
                return false
            }
        }
        val switched = profileStore.setActiveProfile(target.id) ?: return false
        profileGeneration.incrementAndGet()
        cancelProfileScopedJobs()
        watchProgressStore.setActiveProfileId(switched.id)
        realDebridClient.clearAllCaches()
        providerPicksCache.clear()
        shownSurpriseIds.clear()
        lastNewEpisodeCheckAtMs = 0L
        lastNewEpisodeCheckKey = ""
        lastTasteDnaProfileId = null
        warmedSubtitleCache.clear()
        clearNextEpisodePrefetchCaches()
        _watchedKeys.value = emptySet()
        _tasteDnaTitle.value = null
        _tasteDnaItems.value = emptyList()
        _rdAccountInfo.value = null
        _newEpisodeBadges.value = emptyMap()
        _profiles.value = profileStore.getProfiles()
        _activeProfile.value = switched
        _showProfilePickerOnLaunch.value = false
        _homeState.update {
            it.copy(
                trendingMovies = emptyList(),
                trendingShows = emptyList(),
                providerPicks = emptyList(),
                heroMeta = null,
                isOfflineCache = false
            )
        }
        navigateTo(HubRoute.Home)
        refreshHome()
        refreshCredentials()
        showToast("Switched to ${switched.name}")
        return true
    }

    fun createProfile(name: String, avatarColorHex: Long, isKids: Boolean): UserProfile {
        val created = profileStore.createProfile(name, avatarColorHex, isKids)
        _profiles.value = profileStore.getProfiles()
        showToast("Created profile: ${created.name}")
        return created
    }

    fun toggleProfileKidsMode(profileId: String, currentPin: String? = null): Boolean {
        val current = profileStore.getProfiles().firstOrNull { it.id == profileId } ?: return false
        if (current.hasPin && (current.isKids || currentPin != null)) {
            if (currentPin == null || !verifyProfilePin(current.id, currentPin)) {
                showToast("Enter 4-digit PIN to change Kids Mode")
                return false
            }
        }
        val updated = profileStore.updateProfile(profileId, isKids = !current.isKids) ?: return false
        _profiles.value = profileStore.getProfiles()
        if (_activeProfile.value.id == updated.id) {
            _activeProfile.value = updated
            providerPicksCache.clear()
            _homeState.update {
                it.copy(
                    trendingMovies = emptyList(),
                    trendingShows = emptyList(),
                    providerPicks = emptyList(),
                    heroMeta = null
                )
            }
            refreshHome()
        }
        showToast(if (updated.isKids) "${updated.name}: Kids Mode ON" else "${updated.name}: Kids Mode OFF")
        return true
    }

    fun setProfilePin(profileId: String, pin4Digits: String?, currentPin: String? = null): Boolean {
        val target = profileStore.getProfiles().firstOrNull { it.id == profileId }
        if (target != null && target.hasPin && (target.isKids || currentPin != null)) {
            if (currentPin == null || !verifyProfilePin(target.id, currentPin)) {
                showToast("Enter current 4-digit PIN first")
                return false
            }
        }
        if (pin4Digits.isNullOrBlank()) {
            profileStore.clearPin(profileId)
            showToast("Profile PIN cleared")
        } else {
            val saved = runCatching { profileStore.setPin(profileId, pin4Digits) }
                .onSuccess { showToast("4-digit PIN saved") }
                .onFailure { showToast(it.message ?: "PIN must be 4 digits") }
            if (saved.isFailure) return false
        }
        _profiles.value = profileStore.getProfiles()
        _activeProfile.value = profileStore.getActiveProfile()
        return true
    }

    fun deleteProfile(profileId: String, currentPin: String? = null): Boolean {
        val target = profileStore.getProfiles().firstOrNull { it.id == profileId }
        if (target != null && target.hasPin && (target.isKids || currentPin != null)) {
            if (currentPin == null || !verifyProfilePin(target.id, currentPin)) {
                showToast("Enter 4-digit PIN to delete this profile")
                return false
            }
        }
        val deleted = profileStore.deleteProfile(profileId)
        if (!deleted) {
            showToast("Main profile cannot be deleted")
            return false
        }
        profileGeneration.incrementAndGet()
        cancelProfileScopedJobs()
        val active = profileStore.getActiveProfile()
        watchProgressStore.setActiveProfileId(active.id)
        realDebridClient.clearAllCaches()
        providerPicksCache.clear()
        warmedSubtitleCache.clear()
        clearNextEpisodePrefetchCaches()
        _profiles.value = profileStore.getProfiles()
        _activeProfile.value = active
        refreshHome()
        refreshCredentials()
        showToast("Profile deleted · Active: ${active.name}")
        return true
    }

    // --- Hidden / Not Interested Items ---

    private fun isMetaHidden(meta: MediaItemMeta, hidden: Set<String>): Boolean {
        val key = "${meta.mediaType.lowercase()}_${meta.tmdbId}"
        return key in hidden
    }

    fun hideFromDiscovery(tmdbId: Int, mediaType: String) {
        scope.launch(Dispatchers.IO) {
            watchProgressStore.hideItem(tmdbId, mediaType)
            val updatedHidden = watchProgressStore.getHiddenKeys()
            withContext(Dispatchers.Main.immediate) {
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
                showToast("Hidden from discovery")
                if ((_currentRoute.value as? HubRoute.Detail)?.meta?.tmdbId == tmdbId) {
                    navigateBack()
                }
            }
        }
    }

    // --- Real-Debrid Account Expiry, Addon Health & GitHub Auto-Updater ---

    fun refreshRdAccountStatus(forceRefresh: Boolean = false) {
        rdAccountJob?.cancel()
        rdAccountJob = scope.launch(Dispatchers.IO) {
            val hasRd = keyStore.getCredentials().hasRdAuth
            if (!hasRd) {
                withContext(Dispatchers.Main.immediate) { _rdAccountInfo.value = null }
                return@launch
            }
            val result = realDebridClient.getAccountStatus(forceRefresh = forceRefresh)
            result.onSuccess { info ->
                withContext(Dispatchers.Main.immediate) { _rdAccountInfo.value = info }
            }
        }
    }

    fun checkAddonsHealth() {
        addonHealthJob?.cancel()
        addonHealthJob = scope.launch {
            val urls = withContext(Dispatchers.IO) { keyStore.getCredentials().scraperBaseUrls }
            if (urls.isEmpty()) {
                _addonHealth.value = emptyList()
                _isCheckingAddons.value = false
                return@launch
            }
            _isCheckingAddons.value = true
            val statuses = runCatching { scraperClient.checkAddonsHealth(urls) }.getOrDefault(emptyList())
            _addonHealth.value = statuses
            _isCheckingAddons.value = false
        }
    }

    fun testOpenAiKey() {
        openAiKeyTestJob?.cancel()
        openAiKeyTestJob = scope.launch {
            _isTestingOpenAiKey.value = true
            _openAiKeyTestStatus.value = "Testing OpenAI API key..."
            val result = withContext(Dispatchers.IO) {
                openAiClient.testApiKey()
            }
            _isTestingOpenAiKey.value = false
            result.onSuccess { msg ->
                _openAiKeyTestStatus.value = msg
                showToast(msg)
            }.onFailure { err ->
                val detail = err.message?.takeIf { it.isNotBlank() } ?: "OpenAI key verification failed."
                _openAiKeyTestStatus.value = detail
                showToast(detail, durationMs = 4_500L)
            }
        }
    }

    fun testWifiSpeed() {
        if (_isTestingWifiSpeed.value || wifiSpeedTestJob?.isActive == true) return
        wifiSpeedTestJob = scope.launch {
            _isTestingWifiSpeed.value = true
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (URL("https://speed.cloudflare.com/__down?bytes=2000000").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 5_000
                        readTimeout = 5_000
                        useCaches = false
                        setRequestProperty("Cache-Control", "no-cache")
                    }
                    try {
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            throw IllegalStateException("Speed test returned HTTP $code")
                        }
                        val maxBytes = 2 * 1024 * 1024
                        val buffer = ByteArray(16 * 1024)
                        var totalBytes = 0L
                        val startNs = System.nanoTime()
                        conn.inputStream.use { input ->
                            while (totalBytes < maxBytes) {
                                val remaining = (maxBytes - totalBytes).toInt().coerceAtMost(buffer.size)
                                val read = input.read(buffer, 0, remaining)
                                if (read <= 0) break
                                totalBytes += read
                            }
                        }
                        val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.01)
                        if (totalBytes < 16_384L) {
                            throw IllegalStateException("Speed test sample too small")
                        }
                        ((totalBytes * 8.0) / (elapsedSec * 1_000_000.0)).roundToInt().coerceIn(1, 5000)
                    } finally {
                        conn.disconnect()
                    }
                }.onFailure { if (it is CancellationException) throw it }
            }
            _isTestingWifiSpeed.value = false
            result.onSuccess { mbps ->
                playerPrefs.measuredWifiMbps = mbps
                _measuredWifiMbps.value = mbps
                val tier = when {
                    mbps >= 60 -> "Ready for 4K Cinema"
                    mbps >= 20 -> "Best on Balanced 4K"
                    else -> "Best on Fast HD"
                }
                showToast("Wi-Fi: $mbps Mbps · $tier")
            }.onFailure {
                showToast("Wi-Fi speed test failed — check internet connection")
            }
        }
    }

    fun checkForAppUpdate(forceRefresh: Boolean = false) {
        updateCheckJob?.cancel()
        updateCheckJob = scope.launch {
            _isCheckingUpdate.value = true
            val result = updateChecker.checkForUpdate(currentAppVersion, forceRefresh = forceRefresh)
            _isCheckingUpdate.value = false
            result.onSuccess { info ->
                _availableUpdate.value = info
                if (info != null) {
                    _updateDismissed.value = false
                    if (forceRefresh) showToast("Update available: v${info.versionName}")
                } else if (forceRefresh) {
                    showToast("GlassPlayer v$currentAppVersion is up to date")
                }
            }.onFailure { err ->
                if (forceRefresh) {
                    showToast(err.message ?: "Could not check for updates")
                }
            }
        }
    }

    fun dismissUpdateBanner() {
        _updateDismissed.value = true
    }

    fun downloadAndInstallUpdate(context: Context) {
        val info = _availableUpdate.value ?: return
        if (updateDownloadJob?.isActive == true) return
        updateDownloadJob = scope.launch {
            _updateDownloadProgress.value = 0
            val destFile = File(File(appContext.cacheDir, "updates"), "glassplayer-${info.versionName}.apk")
            val result = updateChecker.downloadApk(info.apkDownloadUrl, destFile) { progress ->
                _updateDownloadProgress.value = (progress * 100f).toInt().coerceIn(0, 100)
            }
            _updateDownloadProgress.value = null
            result.onSuccess { apkFile ->
                val signatureOk = withContext(Dispatchers.IO) {
                    updateChecker.verifyApkSignatureMatchesInstalled(appContext, apkFile)
                }
                if (!signatureOk) {
                    withContext(Dispatchers.IO) { runCatching { apkFile.delete() } }
                    showToast("Update verification failed — signature mismatch", 5_000L)
                    return@onSuccess
                }
                runCatching {
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        apkFile
                    )
                    val installIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(installIntent)
                }.onFailure { err ->
                    showToast("Installer error: ${err.message ?: "Allow unknown apps in Android TV Settings"}", 5_000L)
                }
            }.onFailure { err ->
                showToast(err.message ?: "Update download failed")
            }
        }
    }

    fun navigateBack(): Boolean {
        if (backStack.size <= 1) return false
        val popped = backStack.removeAt(backStack.lastIndex)
        if (popped is HubRoute.Player) {
            cancelPlayerBackgroundJobs()
        }
        if (popped is HubRoute.Detail) {
            collectionJob?.cancel()
            _collectionInfo.value = null
            cancelDetailWarmUp()
        }
        val top = backStack.last()
        _currentRoute.value = top
        when (top) {
            HubRoute.Home, HubRoute.Library -> refreshContinueWatchingAndCreds()
            is HubRoute.Detail -> {
                if (_detailState.value.meta?.tmdbId != top.meta.tmdbId) {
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
        scope.launch {
            delay(durationMs)
            if (_toastMessage.value == message) _toastMessage.value = null
        }
    }

    // --- Watchlist & Continue Watching ---

    fun toggleWatchlist(item: WatchlistItem) {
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
        scope.launch(Dispatchers.IO) {
            val exists = watchProgressStore.isInWatchlist(item.tmdbId, item.mediaType)
            if (exists) {
                watchProgressStore.removeFromWatchlist(item.tmdbId, item.mediaType)
            } else {
                watchProgressStore.addToWatchlist(item)
            }
            val updated = watchProgressStore.getWatchlist()
            withContext(Dispatchers.Main.immediate) {
                _watchlist.value = updated
                val detailMeta = _detailState.value.meta
                if (detailMeta != null &&
                    detailMeta.tmdbId == item.tmdbId &&
                    detailMeta.mediaType.equals(item.mediaType, ignoreCase = true)
                ) {
                    _detailState.update { it.copy(isInWatchlist = !exists) }
                }
                showToast(if (exists) "Removed from My List" else "Added to My List")
            }
        }
    }

    private fun computeWatchedKeys(): Set<String> {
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
        scope.launch(Dispatchers.IO) {
            watchProgressStore.removeTitleProgress(tmdbId, mediaType)
            WatchNextPublisher.removeWatchNext(appContext, tmdbId, mediaType)
            val cw = watchProgressStore.getContinueWatching()
            val watched = computeWatchedKeys()
            withContext(Dispatchers.Main.immediate) {
                _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw) }
                showToast("Removed from Continue Watching")
            }
        }
    }

    fun removeFromContinueWatching(meta: MediaItemMeta) {
        scope.launch(Dispatchers.IO) {
            watchProgressStore.removeTitleProgress(meta.tmdbId, meta.mediaType)
            WatchNextPublisher.removeWatchNext(appContext, meta.tmdbId, meta.mediaType)
            val cw = watchProgressStore.getContinueWatching()
            val watched = computeWatchedKeys()
            withContext(Dispatchers.Main.immediate) {
                _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw) }
                val detailMeta = _detailState.value.meta
                if (detailMeta != null &&
                    detailMeta.tmdbId == meta.tmdbId &&
                    detailMeta.mediaType.equals(meta.mediaType, ignoreCase = true)
                ) {
                    refreshDetailWatchlistAndProgress()
                }
                showToast("Removed from Continue Watching")
            }
        }
    }

    fun markAsWatched(meta: MediaItemMeta) {
        scope.launch(Dispatchers.IO) {
            watchProgressStore.markTitleWatched(meta)
            WatchNextPublisher.removeWatchNext(appContext, meta.tmdbId, meta.mediaType)
            val cw = watchProgressStore.getContinueWatching()
            val watched = computeWatchedKeys()
            withContext(Dispatchers.Main.immediate) {
                _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw) }
                val detailMeta = _detailState.value.meta
                if (detailMeta != null &&
                    detailMeta.tmdbId == meta.tmdbId &&
                    detailMeta.mediaType.equals(meta.mediaType, ignoreCase = true)
                ) {
                    refreshDetailWatchlistAndProgress()
                }
                showToast("Marked as watched")
            }
        }
    }

    // --- Home & Offline Cache ---

    fun refreshContinueWatchingAndCreds() {
        scope.launch(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            val cw = watchProgressStore.getContinueWatching()
            val wl = watchProgressStore.getWatchlist()
            val radar = watchProgressStore.getRadarItems()
            val hidden = watchProgressStore.getHiddenKeys()
            val watched = computeWatchedKeys()
            if (cw.isNotEmpty()) {
                WatchNextPublisher.syncAllContinueWatching(appContext, cw)
            }
            withContext(Dispatchers.Main.immediate) {
                _watchlist.value = wl
                _radarItems.value = radar
                _hiddenKeys.value = hidden
                _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw, credentials = creds) }
                _settingsState.update { it.copy(credentials = creds) }
                if (creds.hasRdAuth) refreshRdAccountStatus(forceRefresh = false)
            }
        }
    }

    // --- Quality Radar, New Episode Badges & Surprise Me ---

    fun toggleQualityRadar(
        detail: MediaDetailsResult,
        target: RadarTargetQuality = RadarTargetQuality.FOUR_K
    ) {
        val meta = detail.meta
        scope.launch(Dispatchers.IO) {
            val exists = watchProgressStore.isOnRadar(meta.tmdbId, meta.mediaType)
            if (exists) {
                watchProgressStore.removeRadarItem(meta.tmdbId, meta.mediaType)
            } else {
                watchProgressStore.addRadarItem(
                    QualityRadarItem(
                        tmdbId = meta.tmdbId,
                        mediaType = meta.mediaType,
                        title = meta.title,
                        posterPath = meta.posterPath,
                        year = meta.year,
                        imdbId = meta.imdbId,
                        targetQuality = target
                    )
                )
            }
            val updated = watchProgressStore.getRadarItems()
            withContext(Dispatchers.Main.immediate) {
                _radarItems.value = updated
                val detailMeta = _detailState.value.meta
                if (detailMeta != null &&
                    detailMeta.tmdbId == meta.tmdbId &&
                    detailMeta.mediaType.equals(meta.mediaType, ignoreCase = true)
                ) {
                    _detailState.update { it.copy(isOnRadar = !exists) }
                }
                showToast(
                    if (exists) "Removed from Quality Radar"
                    else "Watching for ${target.label} on Quality Radar"
                )
            }
        }
    }

    fun removeRadarItem(tmdbId: Int, mediaType: String) {
        scope.launch(Dispatchers.IO) {
            watchProgressStore.removeRadarItem(tmdbId, mediaType)
            val updated = watchProgressStore.getRadarItems()
            withContext(Dispatchers.Main.immediate) {
                _radarItems.value = updated
                val detailMeta = _detailState.value.meta
                if (detailMeta != null &&
                    detailMeta.tmdbId == tmdbId &&
                    detailMeta.mediaType.equals(mediaType, ignoreCase = true)
                ) {
                    _detailState.update { it.copy(isOnRadar = false) }
                }
                showToast("Removed from Quality Radar")
            }
        }
    }

    fun checkQualityRadar() {
        if (radarCheckJob?.isActive == true) return
        radarCheckJob = scope.launch(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            val now = System.currentTimeMillis()
            val pending = watchProgressStore.getRadarItems().filter { item ->
                !item.isReady && (now - item.lastCheckedAt) >= RADAR_CHECK_THROTTLE_MS
            }
            if (pending.isEmpty()) return@launch

            var anyChanged = false
            for (item in pending) {
                if (!isActive) break
                val imdbId = item.imdbId?.takeIf { it.isNotBlank() } ?: run {
                    if (!creds.hasTmdbKey) null
                    else runCatching { tmdbClient.getImdbId(item.mediaType, item.tmdbId) }.getOrNull()
                }
                val checkedAt = System.currentTimeMillis()
                if (imdbId.isNullOrBlank()) {
                    watchProgressStore.updateRadarStatus(
                        tmdbId = item.tmdbId,
                        mediaType = item.mediaType,
                        isReady = false,
                        foundBadge = null,
                        checkedAt = checkedAt
                    )
                    anyChanged = true
                    continue
                }
                val streams = runCatching {
                    if (item.mediaType.equals("tv", ignoreCase = true)) {
                        scraperClient.fetchAndRankEpisodeStreams(
                            imdbId = imdbId,
                            season = 1,
                            episode = 1,
                            tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                            hideCamStreams = creds.hideCamStreams,
                            preferredAudioLang = creds.preferredAudioLang
                        )
                    } else {
                        scraperClient.fetchAndRankMovieStreams(
                            imdbId = imdbId,
                            tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                            hideCamStreams = creds.hideCamStreams,
                            preferredAudioLang = creds.preferredAudioLang
                        )
                    }
                }.getOrDefault(emptyList())

                val foundBadge = StreamRanker.meetsTargetQuality(streams, item.targetQuality)
                val ready = foundBadge != null
                watchProgressStore.updateRadarStatus(
                    tmdbId = item.tmdbId,
                    mediaType = item.mediaType,
                    isReady = ready,
                    foundBadge = foundBadge,
                    checkedAt = checkedAt
                )
                anyChanged = true
                if (ready) {
                    val refreshed = watchProgressStore.getRadarItems()
                    withContext(Dispatchers.Main.immediate) {
                        _radarItems.value = refreshed
                        showToast("Now Available: ${item.title} ($foundBadge)", 5_000L)
                    }
                }
            }
            if (anyChanged) {
                val refreshed = watchProgressStore.getRadarItems()
                withContext(Dispatchers.Main.immediate) {
                    _radarItems.value = refreshed
                }
            }
        }
    }

    private fun checkNewEpisodesAsync(
        continueWatching: List<WatchProgressEntry>,
        watchlist: List<WatchlistItem>,
        hasTmdbKey: Boolean
    ) {
        if (!hasTmdbKey) return
        newEpisodeCheckJob?.cancel()
        newEpisodeCheckJob = scope.launch(Dispatchers.IO) {
            val tvProgressByShow = LinkedHashMap<Int, Pair<Int, Int>>()
            // Include completed episodes from full watch history so finishing S2E5 still detects newly aired S2E6
            val allHistory = watchProgressStore.getAllEntries()
            (continueWatching + allHistory)
                .filter { it.mediaType.equals("tv", ignoreCase = true) && it.season != null && it.episode != null }
                .forEach { entry ->
                    val current = tvProgressByShow[entry.tmdbId]
                    val candidate = entry.season!! to entry.episode!!
                    if (current == null ||
                        candidate.first > current.first ||
                        (candidate.first == current.first && candidate.second > current.second)
                    ) {
                        tvProgressByShow[entry.tmdbId] = candidate
                    }
                }

            val candidateShowIds = LinkedHashSet<Int>()
            candidateShowIds.addAll(tvProgressByShow.keys)
            watchlist
                .filter { it.mediaType.equals("tv", ignoreCase = true) }
                .forEach { candidateShowIds.add(it.tmdbId) }

            val showsToCheck = candidateShowIds
                .filter { it in tvProgressByShow }
                .take(MAX_NEW_EPISODE_CHECKS_PER_REFRESH)
            if (showsToCheck.isEmpty()) {
                withContext(Dispatchers.Main.immediate) { _newEpisodeBadges.value = emptyMap() }
                return@launch
            }

            val now = System.currentTimeMillis()
            val checkKey = showsToCheck.joinToString(",") { id ->
                val p = tvProgressByShow[id]
                "$id:${p?.first}x${p?.second}"
            }
            if (checkKey == lastNewEpisodeCheckKey &&
                (now - lastNewEpisodeCheckAtMs) < NEW_EPISODE_CHECK_THROTTLE_MS
            ) {
                return@launch
            }

            val badges = LinkedHashMap<Int, String>()
            for (tvId in showsToCheck) {
                if (!isActive) break
                val lastWatched = tvProgressByShow[tvId] ?: continue
                val latest = runCatching { tmdbClient.getLatestAiredEpisode(tvId) }.getOrNull() ?: continue
                val (latestS, latestE) = latest
                val (watchedS, watchedE) = lastWatched
                if (latestS > watchedS || (latestS == watchedS && latestE > watchedE)) {
                    badges[tvId] = "NEW S${latestS}E${latestE}"
                }
            }
            lastNewEpisodeCheckAtMs = now
            lastNewEpisodeCheckKey = checkKey
            withContext(Dispatchers.Main.immediate) {
                _newEpisodeBadges.value = badges
            }
        }
    }

    fun pickSurprise() {
        val state = _homeState.value
        val hidden = _hiddenKeys.value
        val watchedIds = state.continueWatching.mapTo(HashSet()) { it.tmdbId }
        val basePool = (state.trendingMovies + state.providerPicks.filter { it.isMovie })
            .filterNot { isMetaHidden(it, hidden) }
            .distinctBy { it.tmdbId }
            .ifEmpty { state.trendingShows.filterNot { isMetaHidden(it, hidden) }.distinctBy { it.tmdbId } }

        if (basePool.isEmpty()) {
            showToast("Catalog is still loading — try Surprise Me in a moment")
            return
        }

        val unwatched = basePool.filterNot { it.tmdbId in watchedIds }.ifEmpty { basePool }
        var candidates = unwatched.filterNot { it.tmdbId in shownSurpriseIds }
        if (candidates.isEmpty()) {
            shownSurpriseIds.clear()
            candidates = unwatched
        }
        val highRated = candidates.filter { it.rating >= 6.8 }
        val pool = highRated.ifEmpty { candidates }
        val pick = pool.randomOrNull() ?: return
        shownSurpriseIds.add(pick.tmdbId)
        _surprisePick.value = pick
    }

    fun dismissSurprisePick() {
        _surprisePick.value = null
    }

    fun refreshHome() {
        homeRefreshJob?.cancel()
        homeRefreshJob = scope.launch {
            // Hydrate credentials, Continue Watching, Watchlist, Quality Radar, and cached Home rails off Main thread
            val hydrated = withContext(Dispatchers.IO) {
                val creds = keyStore.getCredentials()
                val cw = watchProgressStore.getContinueWatching()
                val wl = watchProgressStore.getWatchlist()
                val radar = watchProgressStore.getRadarItems()
                val hidden = watchProgressStore.getHiddenKeys()
                val watched = computeWatchedKeys()
                val cached = if (_homeState.value.trendingMovies.isEmpty() && _homeState.value.trendingShows.isEmpty()) {
                    runCatching { watchProgressStore.loadHomeCache()?.let { decodeHomeCacheJson(it) } }.getOrNull()
                } else null
                Triple(creds to radar, (cw to wl) to cached, hidden to watched)
            }
            val (creds, radar) = hydrated.first
            val (cw, wl) = hydrated.second.first
            val cached = hydrated.second.second
            val (hidden, watched) = hydrated.third
            val isKids = _activeProfile.value.isKids

            _watchlist.value = wl
            _radarItems.value = radar
            _hiddenKeys.value = hidden
            _watchedKeys.value = watched
            _settingsState.update { it.copy(credentials = creds) }
            _homeState.update { state ->
                val base = state.copy(continueWatching = cw, credentials = creds)
                if (cached != null && (cached.movies.isNotEmpty() || cached.shows.isNotEmpty())) {
                    val cMovies = cached.movies.filterNot { isMetaHidden(it, hidden) }
                    val cShows = cached.shows.filterNot { isMetaHidden(it, hidden) }
                    base.copy(
                        trendingMovies = cMovies,
                        trendingShows = cShows,
                        heroMeta = base.heroMeta ?: cMovies.firstOrNull() ?: cShows.firstOrNull(),
                        isOfflineCache = true
                    )
                } else base
            }

            if (creds.hasRdAuth) {
                refreshRdAccountStatus(forceRefresh = false)
            }

            // Pull Trakt playback progress in background when Trakt is connected.
            if (creds.hasTraktAuth) {
                scope.launch(Dispatchers.IO) {
                    val pulled = runCatching { watchProgressStore.pullTraktPlaybackProgress(creds) }
                        .getOrDefault(emptyList())
                    if (pulled.isNotEmpty()) {
                        pulled.forEach { entry ->
                            val local = watchProgressStore.getEntry(
                                entry.tmdbId, entry.mediaType, entry.season, entry.episode
                            )
                            if (local == null || entry.updatedAtMs > local.updatedAtMs) {
                                watchProgressStore.upsertProgress(entry)
                            }
                        }
                        val mergedCw = watchProgressStore.getContinueWatching()
                        withContext(Dispatchers.Main.immediate) {
                            _homeState.update { it.copy(continueWatching = mergedCw) }
                        }
                    }
                }
            }

            _homeState.update { it.copy(isLoadingHome = true, hasNetworkError = false, errorMessage = null) }
            try {
                val moviesDeferred = async(Dispatchers.IO) { tmdbClient.trending("movie", "week", kidsMode = isKids) }
                val showsDeferred = async(Dispatchers.IO) { tmdbClient.trending("tv", "week", kidsMode = isKids) }
                val movies = moviesDeferred.await().filterNot { isMetaHidden(it, _hiddenKeys.value) }
                val shows = showsDeferred.await().filterNot { isMetaHidden(it, _hiddenKeys.value) }
                _homeState.update { state ->
                    state.copy(
                        trendingMovies = movies,
                        trendingShows = shows,
                        heroMeta = state.heroMeta ?: movies.firstOrNull() ?: shows.firstOrNull(),
                        isLoadingHome = false,
                        isOfflineCache = false,
                        hasNetworkError = false,
                        errorMessage = null
                    )
                }
                fetchHeroLogoIfNeeded(_homeState.value.heroMeta)
                launch(Dispatchers.IO) {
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val hasCachedContent = _homeState.value.trendingMovies.isNotEmpty() ||
                    _homeState.value.trendingShows.isNotEmpty()
                _homeState.update {
                    it.copy(
                        isLoadingHome = false,
                        hasNetworkError = true,
                        isOfflineCache = hasCachedContent,
                        errorMessage = if (hasCachedContent) {
                            "Offline mode · Showing cached catalog"
                        } else {
                            e.message ?: "Failed to load TMDB catalog"
                        }
                    )
                }
            }
        }
    }

    fun updateHeroSpotlight(meta: MediaItemMeta) {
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
            state.copy(heroMeta = updatedHero)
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
        providerLoadJob = scope.launch {
            val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
            if (!creds.hasTmdbKey) return@launch
            val mediaType = _homeState.value.providerMediaType
            val region = creds.watchRegion
            val isKids = _activeProfile.value.isKids
            val cacheKey = "${provider.name}_${mediaType}_${region}_kids$isKids"
            val cached = providerPicksCache[cacheKey]
            if (cached != null) {
                val visibleCached = cached.filterNot { isMetaHidden(it, _hiddenKeys.value) }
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
            val picks = fetchProviderPage(
                provider = provider,
                mediaType = mediaType,
                region = region,
                page = 1,
                kidsMode = isKids
            ).filterNot { isMetaHidden(it, _hiddenKeys.value) }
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
        kidsMode: Boolean
    ): List<MediaItemMeta> {
        if (mediaType == "all") {
            return coroutineScope {
                val moviesDeferred = async(Dispatchers.IO) {
                    runCatching {
                        tmdbClient.discoverByProvider(
                            provider = provider,
                            mediaType = "movie",
                            watchRegion = region,
                            page = page,
                            kidsMode = kidsMode
                        )
                    }.getOrDefault(emptyList())
                }
                val showsDeferred = async(Dispatchers.IO) {
                    runCatching {
                        tmdbClient.discoverByProvider(
                            provider = provider,
                            mediaType = "tv",
                            watchRegion = region,
                            page = page,
                            kidsMode = kidsMode
                        )
                    }.getOrDefault(emptyList())
                }
                interleaveMediaLists(moviesDeferred.await(), showsDeferred.await())
            }
        }
        return runCatching {
            tmdbClient.discoverByProvider(
                provider = provider,
                mediaType = mediaType,
                watchRegion = region,
                page = page,
                kidsMode = kidsMode
            )
        }.getOrDefault(emptyList())
    }

    fun loadMoreProviderPicks() {
        val state = _homeState.value
        val provider = state.selectedProvider
        if (provider == StreamingProvider.ALL || state.isLoadingProvider || state.isLoadingMoreProvider || !state.providerHasMore) {
            return
        }
        if (providerMoreJob?.isActive == true) return
        val nextPage = state.providerPage + 1
        if (nextPage > 10) {
            _homeState.update { it.copy(providerHasMore = false) }
            return
        }
        val mediaType = state.providerMediaType
        val region = state.credentials.watchRegion
        providerMoreJob = scope.launch {
            _homeState.update { it.copy(isLoadingMoreProvider = true) }
            val isKids = _activeProfile.value.isKids
            val more = fetchProviderPage(
                provider = provider,
                mediaType = mediaType,
                region = region,
                page = nextPage,
                kidsMode = isKids
            ).filterNot { isMetaHidden(it, _hiddenKeys.value) }
            _homeState.update { current ->
                if (current.selectedProvider != provider || current.providerMediaType != mediaType) {
                    return@update current.copy(isLoadingMoreProvider = false)
                }
                val merged = (current.providerPicks + more).distinctBy { "${it.mediaType}_${it.tmdbId}" }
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

    fun openProviderGrid(provider: StreamingProvider) {
        val home = _homeState.value
        val mediaType = home.providerMediaType
        val typeLabel = when (mediaType) {
            "tv" -> "TV Shows"
            "movie" -> "Movies"
            else -> "Top Picks"
        }
        val items = if (provider == StreamingProvider.ALL) {
            when (mediaType) {
                "tv" -> home.trendingShows
                "movie" -> home.trendingMovies
                else -> interleaveMediaLists(home.trendingMovies, home.trendingShows)
            }
        } else {
            home.providerPicks
        }
        val region = home.credentials.watchRegion
        navigateTo(
            HubRoute.PosterGrid(
                title = "${provider.displayName} $typeLabel",
                subtitle = "Region $region · Press OK for details",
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
        val provider = current.providerFilter ?: return
        if (provider == StreamingProvider.ALL || current.isLoadingMore || !current.hasMore) return
        if (posterGridMoreJob?.isActive == true) return
        val nextPage = current.page + 1
        if (nextPage > 10) {
            updateCurrentPosterGrid { it.copy(hasMore = false) }
            return
        }
        posterGridMoreJob = scope.launch {
            updateCurrentPosterGrid { it.copy(isLoadingMore = true) }
            val region = withContext(Dispatchers.IO) { keyStore.getWatchRegion() }
            val more = fetchProviderPage(
                provider = provider,
                mediaType = current.providerMediaType,
                region = region,
                page = nextPage,
                kidsMode = _activeProfile.value.isKids
            )
            updateCurrentPosterGrid { grid ->
                if (grid.routeKey != current.routeKey) return@updateCurrentPosterGrid grid
                val merged = (grid.items + more).distinctBy { "${it.mediaType}_${it.tmdbId}" }
                grid.copy(
                    items = merged,
                    page = nextPage,
                    hasMore = more.size >= 15,
                    isLoadingMore = false
                )
            }
        }
    }

    private fun updateCurrentPosterGrid(transform: (HubRoute.PosterGrid) -> HubRoute.PosterGrid) {
        val current = _currentRoute.value as? HubRoute.PosterGrid ?: return
        val updated = transform(current)
        if (backStack.lastOrNull() is HubRoute.PosterGrid) {
            backStack[backStack.lastIndex] = updated
        }
        _currentRoute.value = updated
    }

    fun openPersonCredits(person: CastMember) {
        personCreditsJob?.cancel()
        personCreditsJob = scope.launch {
            showToast("Loading filmography for ${person.name}...")
            val credits = runCatching { tmdbClient.getPersonCredits(person.personId) }
                .getOrDefault(emptyList())
            if (credits.isEmpty()) {
                showToast("No credits found for ${person.name}")
                return@launch
            }
            navigateTo(
                HubRoute.PosterGrid(
                    title = person.name,
                    subtitle = person.character?.takeIf { it.isNotBlank() }
                        ?.let { "Known for $it · ${credits.size} titles" }
                        ?: "Filmography · ${credits.size} titles",
                    items = credits,
                    routeKey = "person_${person.personId}",
                    page = 1,
                    hasMore = false
                )
            )
        }
    }

    // --- Manual TV Search (works with or without OpenAI key) ---

    fun searchManual(query: String) {
        _activeBrowseHeading.value = null
        _searchState.update { it.copy(query = query, activeChip = null, errorMessage = null) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.update { it.copy(results = emptyList(), isSearching = false) }
            return
        }
        searchJob = scope.launch {
            delay(320)
            _searchState.update { it.copy(isSearching = true, errorMessage = null) }
            try {
                val results = tmdbClient.searchMulti(trimmed, kidsMode = _activeProfile.value.isKids)
                _searchState.update { it.copy(results = results, isSearching = false) }
                // If user dictated or typed a natural-language request (e.g. "show me the hobbit
                // movies along with lord of the rings") and literal TMDB search returned nothing,
                // seamlessly route it through our OpenAI Smart Brain!
                if (results.isEmpty() &&
                    keyStore.getCredentials().hasOpenAiKey &&
                    trimmed.split(Regex("\\s+")).size >= 3
                ) {
                    processVoiceTranscript(trimmed, null)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.update {
                    it.copy(isSearching = false, errorMessage = e.message ?: "Search failed")
                }
            }
        }
    }

    /**
     * Explicit search submission (IME Search / Done on TV keyboard).
     * Routes natural-language queries straight to the OpenAI Smart Brain when an OpenAI key is configured;
     * otherwise runs TMDB search immediately and falls back to Smart Brain if 0 results for 3+ words.
     */
    fun submitSearch(query: String) {
        _activeBrowseHeading.value = null
        _searchState.update { it.copy(query = query, activeChip = null, errorMessage = null) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _searchState.update { it.copy(results = emptyList(), isSearching = false) }
            return
        }
        val creds = keyStore.getCredentials()
        if (isNaturalLanguageVoiceQuery(trimmed) && creds.hasOpenAiKey) {
            searchJob = scope.launch {
                _searchState.update { it.copy(isSearching = false, errorMessage = null) }
                processVoiceTranscript(trimmed, null)
            }
            return
        }
        searchJob = scope.launch {
            _searchState.update { it.copy(isSearching = true, errorMessage = null) }
            try {
                val results = tmdbClient.searchMulti(trimmed, kidsMode = _activeProfile.value.isKids)
                _searchState.update { it.copy(results = results, isSearching = false) }
                if (results.isEmpty() &&
                    creds.hasOpenAiKey &&
                    trimmed.split(Regex("\\s+")).size >= 3
                ) {
                    processVoiceTranscript(trimmed, null)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.update {
                    it.copy(isSearching = false, errorMessage = e.message ?: "Search failed")
                }
            }
        }
    }

    fun searchQuickChip(label: String, genreName: String? = null, mediaType: String = "movie") {
        searchJob?.cancel()
        _activeBrowseHeading.value = null
        _searchState.update { it.copy(query = "", activeChip = label, isSearching = true, errorMessage = null) }
        searchJob = scope.launch {
            try {
                val isKids = _activeProfile.value.isKids
                val results = if (genreName == null || !keyStore.getCredentials().hasTmdbKey) {
                    tmdbClient.trending(mediaType, "week", kidsMode = isKids)
                } else {
                    tmdbClient.discoverByProvider(
                        provider = StreamingProvider.ALL,
                        mediaType = mediaType,
                        watchRegion = keyStore.getWatchRegion(),
                        genreName = genreName,
                        kidsMode = isKids
                    )
                }
                _searchState.update { it.copy(results = results, isSearching = false) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.update {
                    it.copy(isSearching = false, errorMessage = e.message ?: "Could not load $label")
                }
            }
        }
    }

    fun browseByGenre(mediaType: String, genreId: Int, genreLabel: String) {
        searchJob?.cancel()
        _activeBrowseHeading.value = genreLabel
        _searchState.update {
            it.copy(
                query = "",
                activeChip = genreLabel,
                isSearching = true,
                errorMessage = null
            )
        }
        searchJob = scope.launch {
            try {
                val results = if (genreId <= 0) {
                    tmdbClient.trending(
                        mediaType = when (mediaType) {
                            "tv" -> "tv"
                            "movie" -> "movie"
                            else -> "all"
                        },
                        timeWindow = "week",
                        kidsMode = _activeProfile.value.isKids
                    )
                } else {
                    tmdbClient.discoverByGenre(
                        mediaType = mediaType,
                        genreId = genreId,
                        kidsMode = _activeProfile.value.isKids
                    )
                }
                _searchState.update { it.copy(results = results, isSearching = false) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.update {
                    it.copy(isSearching = false, errorMessage = e.message ?: "Could not load $genreLabel")
                }
            }
        }
    }

    fun browseByProviderInSearch(mediaType: String, provider: StreamingProvider) {
        searchJob?.cancel()
        val safeType = if (mediaType == "tv") "tv" else "movie"
        val typeLabel = if (safeType == "tv") "TV Shows" else "Movies"
        val heading = "${provider.displayName} $typeLabel"
        _activeBrowseHeading.value = heading
        _searchState.update {
            it.copy(
                query = "",
                activeChip = heading,
                selectedType = safeType,
                isSearching = true,
                errorMessage = null
            )
        }
        searchJob = scope.launch {
            try {
                val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
                val isKids = _activeProfile.value.isKids
                var results = tmdbClient.discoverByProvider(
                    provider = provider,
                    mediaType = safeType,
                    watchRegion = creds.watchRegion,
                    kidsMode = isKids
                )
                if (!creds.hasTmdbKey) {
                    if (results.isEmpty()) {
                        results = tmdbClient.trending(
                            mediaType = safeType,
                            timeWindow = "week",
                            kidsMode = isKids
                        )
                    }
                    _activeBrowseHeading.value = "Trending $typeLabel · Add TMDB key in Settings for ${provider.displayName}"
                }
                _searchState.update { it.copy(results = results, isSearching = false) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.update {
                    it.copy(isSearching = false, errorMessage = e.message ?: "Could not load $heading")
                }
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
    }

    fun clearSearch() {
        searchJob?.cancel()
        _activeBrowseHeading.value = null
        _searchState.update { HubSearchUiState(selectedType = it.selectedType) }
    }

    // --- Detail, Streams, AI Recap & Order Uncached ---

    private fun refreshDetailWatchlistAndProgress() {
        val current = _detailState.value
        val meta = current.meta ?: return
        scope.launch(Dispatchers.IO) {
            val inList = watchProgressStore.isInWatchlist(meta.tmdbId, meta.mediaType)
            val onRadar = watchProgressStore.isOnRadar(meta.tmdbId, meta.mediaType)
            val epMap = if (meta.isTv) {
                watchProgressStore.getEpisodeProgressMap(meta.tmdbId, current.selectedSeason)
            } else emptyMap()
            withContext(Dispatchers.Main.immediate) {
                _detailState.update {
                    it.copy(isInWatchlist = inList, isOnRadar = onRadar, episodeProgressMap = epMap)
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
        detailJob = scope.launch {
            try {
                val (region, initialFlags) = withContext(Dispatchers.IO) {
                    keyStore.getWatchRegion() to (
                        watchProgressStore.isInWatchlist(meta.tmdbId, meta.mediaType) to
                            watchProgressStore.isOnRadar(meta.tmdbId, meta.mediaType)
                        )
                }
                _detailState.update {
                    it.copy(isInWatchlist = initialFlags.first, isOnRadar = initialFlags.second)
                }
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
                val resolvedResult = if (resolvedMeta === result.meta) result else result.copy(meta = resolvedMeta)
                _detailState.update {
                    it.copy(
                        meta = resolvedMeta,
                        details = resolvedResult,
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
                _detailState.update {
                    it.copy(isLoadingDetails = false, errorMessage = e.message ?: "Failed to load details")
                }
            }
        }
    }

    private fun loadCollectionAsync(collectionId: Int, ownerTmdbId: Int) {
        collectionJob?.cancel()
        collectionJob = scope.launch(Dispatchers.IO) {
            val info = runCatching { tmdbClient.getCollection(collectionId) }.getOrNull()
            if (isActive && _detailState.value.meta?.tmdbId == ownerTmdbId) {
                withContext(Dispatchers.Main.immediate) {
                    _collectionInfo.value = info
                }
            }
        }
    }

    fun selectSeason(seasonNumber: Int) {
        val meta = _detailState.value.meta ?: return
        _detailState.update { it.copy(selectedSeason = seasonNumber, rankedStreams = emptyList()) }
        loadSeasonEpisodes(meta, seasonNumber, preferredEpisodeNum = null)
    }

    private fun loadSeasonEpisodes(
        meta: MediaItemMeta,
        seasonNumber: Int,
        preferredEpisodeNum: Int? = null
    ) {
        seasonJob?.cancel()
        seasonJob = scope.launch {
            val episodes = runCatching { tmdbClient.seasonEpisodes(meta.tmdbId, seasonNumber) }
                .getOrDefault(emptyList())
            val epMap = withContext(Dispatchers.IO) {
                watchProgressStore.getEpisodeProgressMap(meta.tmdbId, seasonNumber)
            }
            val selectedEp = preferredEpisodeNum?.let { num ->
                episodes.firstOrNull { it.episodeNumber == num }
            } ?: episodes.firstOrNull()
            _detailState.update {
                it.copy(
                    seasonEpisodes = episodes,
                    selectedEpisode = selectedEp,
                    episodeProgressMap = epMap
                )
            }
            if (selectedEp != null) {
                if (!meta.imdbId.isNullOrBlank()) {
                    loadStreamsForEpisode(meta.imdbId, selectedEp.seasonNumber, selectedEp.episodeNumber)
                }
                warmDetailReadOnly(meta, season = selectedEp.seasonNumber, episode = selectedEp.episodeNumber)
            }
        }
    }

    fun selectEpisode(episode: TvEpisodeMeta, debounceMs: Long = 0L) {
        val meta = _detailState.value.meta ?: return
        _detailState.update { it.copy(selectedEpisode = episode) }
        val imdbId = meta.imdbId ?: return
        episodeStreamJob?.cancel()
        episodeStreamJob = scope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            loadStreamsForEpisodeInternal(imdbId, episode.seasonNumber, episode.episodeNumber)
            warmDetailReadOnly(meta, season = episode.seasonNumber, episode = episode.episodeNumber)
        }
    }

    private fun warmMediaKey(meta: MediaItemMeta, season: Int?, episode: Int?): String =
        "${meta.mediaType}:${meta.tmdbId}:${season ?: 0}:${episode ?: 0}"

    private fun streamCandidateKey(ranked: RankedStream?): String? =
        ranked?.stream?.let { it.infoHash.lowercase().ifBlank { it.directUrl.orEmpty() } }?.takeIf { it.isNotBlank() }

    private fun cancelWarmedStreamResolve() {
        inFlightWarmResolve?.cancel()
        inFlightWarmResolve = null
        warmedStreamKey = null
        warmedStreamTopHash = null
        warmedStreamStartedAtMs = 0L
    }

    private fun cancelDetailWarmUp() {
        warmDetailReadOnlyJob?.cancel()
        warmDetailReadOnlyJob = null
        playFocusDwellJob?.cancel()
        playFocusDwellJob = null
        cancelWarmedStreamResolve()
    }

    /**
     * Zero-write background warm-up on Detail open:
     * 1. Fetches IMDb ID via lightweight 200-byte TMDB external_ids if missing.
     * 2. Pre-downloads the best subtitle into [warmedSubtitleCache] (5-min TTL).
     * Performs ZERO Real-Debrid writes.
     */
    private fun warmDetailReadOnly(meta: MediaItemMeta, season: Int?, episode: Int?) {
        warmDetailReadOnlyJob?.cancel()
        val key = warmMediaKey(meta, season, episode)
        warmDetailReadOnlyJob = scope.launch(Dispatchers.IO) {
            val effectiveImdbId = if (!meta.imdbId.isNullOrBlank()) {
                meta.imdbId
            } else {
                val fetched = runCatching { tmdbClient.getImdbId(meta.mediaType, meta.tmdbId) }.getOrNull()
                if (!fetched.isNullOrBlank()) {
                    withContext(Dispatchers.Main.immediate) {
                        val current = _detailState.value
                        val currentMeta = current.meta
                        if (currentMeta != null && currentMeta.tmdbId == meta.tmdbId && currentMeta.imdbId.isNullOrBlank()) {
                            val updatedMeta = currentMeta.copy(imdbId = fetched)
                            _detailState.update {
                                it.copy(
                                    meta = updatedMeta,
                                    details = it.details?.copy(meta = updatedMeta)
                                )
                            }
                            if (updatedMeta.isTv && season != null && episode != null && current.rankedStreams.isEmpty() && !current.isLoadingStreams) {
                                loadStreamsForEpisode(fetched, season, episode)
                            } else if (!updatedMeta.isTv && current.rankedStreams.isEmpty() && !current.isLoadingStreams) {
                                loadStreamsForMovie(updatedMeta)
                            }
                        }
                    }
                }
                fetched
            }

            val nowMs = System.currentTimeMillis()
            val cached = warmedSubtitleCache[key]
            if (cached != null && nowMs - cached.first < WARMED_SUBTITLE_TTL_MS && cached.second.exists()) {
                return@launch
            }
            val preferredLang = keyStore.getPreferredSubtitleLang()
            val downloaded = runCatching {
                subtitleClient.searchAndDownloadBestSubtitle(
                    imdbId = effectiveImdbId,
                    tmdbId = meta.tmdbId,
                    title = meta.title,
                    mediaType = meta.mediaType,
                    season = season,
                    episode = episode,
                    preferredLang = preferredLang
                )
            }.getOrNull()
            if (downloaded != null && downloaded.exists()) {
                warmedSubtitleCache[key] = System.currentTimeMillis() to downloaded
            }
        }
    }

    /**
     * Play-button dwell pre-warm: after 800ms of focus on Play, starts a single shared
     * Real-Debrid resolve for the top 2 ranked streams so clicking Play launches near-instantly.
     */
    fun onPlayButtonFocused(focused: Boolean, meta: MediaItemMeta, season: Int?, episode: Int?) {
        if (!focused) {
            playFocusDwellJob?.cancel()
            playFocusDwellJob = null
            return
        }
        playFocusDwellJob?.cancel()
        playFocusDwellJob = scope.launch {
            // If Play auto-focused on Detail open before addons returned streams, wait cleanly for
            // streams to arrive first; cancelled automatically if focus leaves Play.
            val readyDetail = withTimeoutOrNull(12_000L) {
                _detailState.first {
                    it.meta?.tmdbId == meta.tmdbId && it.rankedStreams.isNotEmpty()
                }
            } ?: return@launch
            delay(PLAY_FOCUS_DWELL_MS)
            val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
            if (!creds.hasRdAuth) return@launch
            val detail = _detailState.value
            if (detail.rankedStreams.isEmpty() || detail.isResolvingStream) return@launch
            if (detail.meta?.tmdbId != readyDetail.meta?.tmdbId) return@launch
            val effectiveSeason = if (meta.isTv) season ?: detail.selectedSeason else null
            val effectiveEpisode = if (meta.isTv) episode ?: detail.selectedEpisode?.episodeNumber else null
            val key = warmMediaKey(meta, effectiveSeason, effectiveEpisode)
            val topCandidates = detail.rankedStreams.take(2)
            val topHash = streamCandidateKey(topCandidates.firstOrNull()) ?: return@launch
            val existing = inFlightWarmResolve
            val isFresh = warmedStreamKey == key &&
                warmedStreamTopHash == topHash &&
                (System.currentTimeMillis() - warmedStreamStartedAtMs) < WARMED_STREAM_TTL_MS
            if (isFresh && existing != null && !existing.isCancelled) return@launch

            inFlightWarmResolve?.cancel()
            warmedStreamKey = key
            warmedStreamTopHash = topHash
            warmedStreamStartedAtMs = System.currentTimeMillis()
            inFlightWarmResolve = scope.async(Dispatchers.IO) {
                runCatching {
                    realDebridClient.resolveBestCachedStream(
                        rankedStreams = topCandidates,
                        maxAttempts = 2,
                        season = effectiveSeason,
                        episode = effectiveEpisode
                    )
                }.getOrNull()
            }
        }
    }

    private fun loadStreamsForMovie(meta: MediaItemMeta) {
        val imdbId = meta.imdbId ?: return
        streamsJob?.cancel()
        streamsJob = scope.launch {
            val (dvSupported, hideCam, audioLang) = withContext(Dispatchers.IO) {
                val creds = keyStore.getCredentials()
                Triple(
                    effectiveDolbyVisionSupport(creds),
                    creds.hideCamStreams,
                    creds.preferredAudioLang
                )
            }
            _detailState.update { it.copy(isLoadingStreams = true, uncachedOrderAvailable = false) }
            val ranked = runCatching {
                scraperClient.fetchAndRankMovieStreams(
                    imdbId,
                    tvSupportsDolbyVision = dvSupported,
                    hideCamStreams = hideCam,
                    preferredAudioLang = audioLang
                )
            }.getOrDefault(emptyList())
            _currentAvailableStreams.value = ranked.map { it.stream }
            _detailState.update {
                it.copy(
                    rankedStreams = ranked,
                    isLoadingStreams = false,
                    uncachedOrderAvailable = ranked.any { r -> r.stream.infoHash.isNotBlank() }
                )
            }
        }
    }

    private fun loadStreamsForEpisode(imdbId: String, season: Int, episode: Int) {
        episodeStreamJob?.cancel()
        episodeStreamJob = scope.launch {
            loadStreamsForEpisodeInternal(imdbId, season, episode)
        }
    }

    private suspend fun loadStreamsForEpisodeInternal(imdbId: String, season: Int, episode: Int) {
        val (dvSupported, hideCam, audioLang) = withContext(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            Triple(
                effectiveDolbyVisionSupport(creds),
                creds.hideCamStreams,
                creds.preferredAudioLang
            )
        }
        _detailState.update { it.copy(isLoadingStreams = true, uncachedOrderAvailable = false) }
        val ranked = runCatching {
            scraperClient.fetchAndRankEpisodeStreams(
                imdbId,
                season,
                episode,
                tvSupportsDolbyVision = dvSupported,
                hideCamStreams = hideCam,
                preferredAudioLang = audioLang
            )
        }.getOrDefault(emptyList())
        _currentAvailableStreams.value = ranked.map { it.stream }
        _detailState.update {
            it.copy(
                rankedStreams = ranked,
                isLoadingStreams = false,
                uncachedOrderAvailable = ranked.any { r -> r.stream.infoHash.isNotBlank() }
            )
        }
    }

    fun requestRecap(
        title: String,
        mediaType: String,
        season: Int? = null,
        episode: Int? = null,
        overview: String? = null
    ) {
        if (!keyStore.getCredentials().hasOpenAiKey) {
            showToast("Add your OpenAI API key in Settings (LAN QR) for AI Recap")
            return
        }
        scope.launch {
            _detailState.update {
                it.copy(isLoadingRecap = true, recapBullets = null, recapError = null)
            }
            val result = openAiClient.generateSpoilerFreeRecap(
                title = title,
                mediaType = mediaType,
                season = season,
                episode = episode,
                overview = overview
            )
            result.onSuccess { bullets ->
                _detailState.update {
                    it.copy(isLoadingRecap = false, recapBullets = bullets, recapError = null)
                }
            }.onFailure { err ->
                _detailState.update {
                    it.copy(
                        isLoadingRecap = false,
                        recapBullets = null,
                        recapError = err.message ?: "Unable to generate recap"
                    )
                }
            }
        }
    }

    fun dismissRecap() {
        _detailState.update { it.copy(isLoadingRecap = false, recapBullets = null, recapError = null) }
    }

    fun requestExplainEnding(
        title: String,
        mediaType: String,
        season: Int? = null,
        episode: Int? = null,
        overview: String? = null
    ) {
        explainEndingJob?.cancel()
        if (!keyStore.getCredentials().hasOpenAiKey) {
            val msg = "Add your OpenAI API key in Settings (LAN QR) for Explain Ending"
            _detailState.update {
                it.copy(isLoadingEnding = false, endingBullets = null, endingError = msg)
            }
            showToast(msg)
            return
        }
        explainEndingJob = scope.launch {
            _detailState.update {
                it.copy(isLoadingEnding = true, endingBullets = null, endingError = null)
            }
            val result = openAiClient.explainEnding(
                title = title,
                mediaType = mediaType,
                season = season,
                episode = episode,
                overview = overview
            )
            result.onSuccess { bullets ->
                _detailState.update {
                    it.copy(isLoadingEnding = false, endingBullets = bullets, endingError = null)
                }
            }.onFailure { err ->
                _detailState.update {
                    it.copy(
                        isLoadingEnding = false,
                        endingBullets = null,
                        endingError = err.message ?: "Unable to explain ending"
                    )
                }
            }
        }
    }

    fun dismissExplainEnding() {
        explainEndingJob?.cancel()
        _detailState.update { it.copy(isLoadingEnding = false, endingBullets = null, endingError = null) }
    }

    fun orderUncachedStream(stream: RankedStream) {
        if (!keyStore.getCredentials().hasRdAuth) {
            showToast("Connect Real-Debrid in Settings first")
            navigateTo(HubRoute.Settings)
            return
        }
        val hashOrMagnet = stream.stream.infoHash.trim()
        if (hashOrMagnet.isBlank()) {
            showToast("This stream does not have a magnet/infoHash to order")
            return
        }
        scope.launch {
            _detailState.update { it.copy(isOrderingStream = true) }
            val result = realDebridClient.orderMagnet(hashOrMagnet)
            _detailState.update { it.copy(isOrderingStream = false) }
            result.onSuccess { torrent ->
                val name = torrent.filename.ifBlank { stream.stream.filename ?: "Torrent" }
                if (torrent.status.equals("downloaded", ignoreCase = true)) {
                    showToast("Ready to Play: $name", 4_500L)
                } else {
                    trackedOrderingIds.add(torrent.id)
                    showToast("Ordered to RD Cloud: $name")
                    startCloudPollingIfNeeded()
                }
                refreshCloudTorrents(silent = true)
            }.onFailure { err ->
                showToast(err.message ?: "Failed to order torrent to RD Cloud")
            }
        }
    }

    // --- Smart Play, Cancelable Resolve & In-Player Source Hot-Swap ---

    fun cancelSmartPlay() {
        resolveJob?.cancel()
        resolveJob = null
        _detailState.update {
            it.copy(isResolvingStream = false, resolvingStatus = null)
        }
        showToast("Cancelled")
    }

    /**
     * 1-click Smart Play: resolves IMDb ID -> ranks streams for TV HDR profile ->
     * unrestricts best cached Real-Debrid stream -> downloads preferred subtitle -> launches Player.
     */
    fun smartPlay(
        meta: MediaItemMeta,
        season: Int? = null,
        episode: Int? = null,
        episodeTitle: String? = null,
        pendingSceneQuery: String? = null,
        forceInstant: Boolean = false,
        onFailure: (() -> Unit)? = null
    ) {
        val creds = keyStore.getCredentials()
        val homeCacheBaseUrl = HomeCacheClient.normalizeServerUrl(creds.homeCacheServerUrl)
        val checkLocalCache = homeCacheBaseUrl.isNotEmpty() && !meta.isTv && meta.tmdbId > 0
        if (!creds.hasRdAuth && !checkLocalCache) {
            showToast("Connect Real-Debrid in Settings to stream")
            navigateTo(HubRoute.Settings)
            return
        }

        if (!shouldAutoChooseBestStream(
                alwaysChooseSource = creds.alwaysChooseSource,
                forceInstant = forceInstant,
                pendingSceneQuery = pendingSceneQuery
            ) &&
            _currentRoute.value !is HubRoute.Detail &&
            _currentRoute.value !is HubRoute.Player
        ) {
            navigateTo(HubRoute.Detail(meta, focusSourcesOnOpen = true))
            return
        }

        resolveJob?.cancel()
        resolveJob = scope.launch {
            val dvSupported = effectiveDolbyVisionSupport(creds)
            val hdrLabel = if (dvSupported) "4K HDR / DV" else "4K HDR10+"
            _detailState.update {
                it.copy(
                    isResolvingStream = true,
                    resolvingStatus = if (checkLocalCache) "Checking Local Cache..." else "Finding best $hdrLabel stream...",
                    errorMessage = null
                )
            }
            if (!checkLocalCache) {
                showToast("Finding best $hdrLabel stream for ${meta.title}...")
            }
            try {
                if (checkLocalCache) {
                    val cachedStreamUrl = try {
                        withTimeoutOrNull(HOME_CACHE_LOOKUP_TIMEOUT_MS) {
                            homeCacheClient.findReadyStreamUrl(homeCacheBaseUrl, meta.tmdbId)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    if (!cachedStreamUrl.isNullOrBlank()) {
                        val localStream = ScraperStream(
                            infoHash = "local-cache-${meta.tmdbId}",
                            title = "$LOCAL_CACHE_SOURCE_LABEL · ${meta.title}",
                            source = LOCAL_CACHE_SOURCE_LABEL,
                            directUrl = cachedStreamUrl
                        )
                        val localRanked = RankedStream(
                            stream = localStream,
                            score = Int.MAX_VALUE,
                            badges = listOf(LOCAL_CACHE_SOURCE_LABEL)
                        )
                        val localResolved = ResolvedStreamResult(
                            rankedStream = localRanked,
                            unrestrictedLink = RdUnrestrictedLink(
                                id = "local-cache-${meta.tmdbId}",
                                filename = meta.title,
                                downloadUrl = cachedStreamUrl
                            )
                        )
                        val existingRanked = _detailState.value
                            .takeIf { it.meta?.tmdbId == meta.tmdbId }
                            ?.rankedStreams
                            .orEmpty()
                        showToast("Playing from $LOCAL_CACHE_SOURCE_LABEL")
                        resolveAndLaunch(
                            meta = meta,
                            candidates = listOf(localRanked),
                            allRankedForSwitching = listOf(localRanked) + existingRanked,
                            season = null,
                            episode = null,
                            episodeTitle = null,
                            pendingSceneQuery = pendingSceneQuery,
                            preResolvedStream = localResolved
                        )
                        return@launch
                    }
                    if (!creds.hasRdAuth) {
                        _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
                        showToast("Connect Real-Debrid in Settings to stream")
                        navigateTo(HubRoute.Settings)
                        return@launch
                    }
                    _detailState.update {
                        it.copy(resolvingStatus = "Finding best $hdrLabel stream...")
                    }
                    showToast("Finding best $hdrLabel stream for ${meta.title}...")
                }

                val resolvedMeta = ensureImdbId(meta)
                val imdbId = resolvedMeta.imdbId
                    ?: throw IllegalStateException("No IMDb ID found for ${resolvedMeta.title}")

                val targetSeason = if (resolvedMeta.isTv) season ?: 1 else null
                val targetEpisode = if (resolvedMeta.isTv) episode ?: 1 else null

                val currentDetail = _detailState.value
                val canReuseDetailStreams = currentDetail.rankedStreams.isNotEmpty() &&
                    currentDetail.meta?.tmdbId == resolvedMeta.tmdbId &&
                    (!resolvedMeta.isTv || (currentDetail.selectedSeason == targetSeason && currentDetail.selectedEpisode?.episodeNumber == targetEpisode))

                val ranked = if (canReuseDetailStreams) {
                    currentDetail.rankedStreams
                } else if (resolvedMeta.isTv && targetSeason != null && targetEpisode != null) {
                    scraperClient.fetchAndRankEpisodeStreams(
                        imdbId,
                        targetSeason,
                        targetEpisode,
                        tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                        hideCamStreams = creds.hideCamStreams,
                        preferredAudioLang = creds.preferredAudioLang
                    )
                } else {
                    scraperClient.fetchAndRankMovieStreams(
                        imdbId,
                        tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                        hideCamStreams = creds.hideCamStreams,
                        preferredAudioLang = creds.preferredAudioLang
                    )
                }
                if (ranked.isEmpty()) {
                    val emptyMsg = if (creds.scraperBaseUrls.isEmpty()) {
                        "No addons configured. Open Settings → Phone LAN Config to add an addon URL, or use Paste Magnet (QR)."
                    } else {
                        "No streams found from configured addons. Use Paste Magnet (QR) to send a magnet from your phone."
                    }
                    throw IllegalStateException(emptyMsg)
                }

                resolveAndLaunch(
                    meta = resolvedMeta,
                    candidates = ranked,
                    allRankedForSwitching = ranked,
                    season = targetSeason,
                    episode = targetEpisode,
                    episodeTitle = episodeTitle,
                    pendingSceneQuery = pendingSceneQuery
                )
            } catch (ce: CancellationException) {
                _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Unable to resolve stream"
                _detailState.update {
                    it.copy(
                        isResolvingStream = false,
                        resolvingStatus = null,
                        uncachedOrderAvailable = it.rankedStreams.any { r -> r.stream.infoHash.isNotBlank() },
                        errorMessage = msg
                    )
                }
                val toastDuration = if (e is RealDebridException && e.isSingleIpError) 7_500L else 3_200L
                showToast(msg, toastDuration)
                onFailure?.invoke()
            }
        }
    }

    fun playManualStream(
        meta: MediaItemMeta,
        rankedStream: RankedStream,
        season: Int? = null,
        episode: Int? = null,
        episodeTitle: String? = null
    ) {
        if (!keyStore.getCredentials().hasRdAuth) {
            showToast("Connect Real-Debrid in Settings to stream")
            navigateTo(HubRoute.Settings)
            return
        }
        resolveJob?.cancel()
        resolveJob = scope.launch {
            _detailState.update {
                it.copy(isResolvingStream = true, resolvingStatus = "Unrestricting selected stream...", errorMessage = null)
            }
            try {
                val allRanked = _detailState.value.rankedStreams.ifEmpty { listOf(rankedStream) }
                resolveAndLaunch(
                    meta = meta,
                    candidates = listOf(rankedStream),
                    allRankedForSwitching = allRanked,
                    season = season,
                    episode = episode,
                    episodeTitle = episodeTitle,
                    pendingSceneQuery = null
                )
            } catch (ce: CancellationException) {
                _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Stream resolution failed"
                _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null, errorMessage = msg) }
                val toastDuration = if (e is RealDebridException && e.isSingleIpError) 7_500L else 3_200L
                showToast(msg, toastDuration)
            }
        }
    }

    fun preloadBestToHomeServer(meta: MediaItemMeta) {
        val creds = keyStore.getCredentials()
        val baseUrl = HomeCacheClient.normalizeServerUrl(creds.homeCacheServerUrl)
        if (baseUrl.isEmpty()) {
            showToast("Configure Home Cache Server in Settings → Setup & QR")
            return
        }
        preloadJob?.cancel()
        preloadJob = scope.launch {
            showToast("Preloading ${meta.title} on Home Server...")
            try {
                val resolvedMeta = ensureImdbId(meta)
                val imdbId = resolvedMeta.imdbId
                    ?: throw IllegalStateException("No IMDb ID found for ${resolvedMeta.title}")

                val currentDetail = _detailState.value
                val matchingDetail = currentDetail.takeIf { it.meta?.tmdbId == resolvedMeta.tmdbId }
                val targetSeason = if (resolvedMeta.isTv) matchingDetail?.selectedSeason ?: 1 else null
                val targetEpisode = if (resolvedMeta.isTv) {
                    matchingDetail?.selectedEpisode?.episodeNumber ?: 1
                } else null

                val canReuseDetailStreams = matchingDetail != null &&
                    matchingDetail.rankedStreams.isNotEmpty() &&
                    (!resolvedMeta.isTv || (matchingDetail.selectedSeason == targetSeason &&
                        matchingDetail.selectedEpisode?.episodeNumber == targetEpisode))

                val ranked = if (canReuseDetailStreams) {
                    matchingDetail!!.rankedStreams
                } else if (resolvedMeta.isTv && targetSeason != null && targetEpisode != null) {
                    scraperClient.fetchAndRankEpisodeStreams(
                        imdbId = imdbId,
                        season = targetSeason,
                        episode = targetEpisode,
                        tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                        hideCamStreams = creds.hideCamStreams,
                        preferredAudioLang = creds.preferredAudioLang
                    )
                } else {
                    scraperClient.fetchAndRankMovieStreams(
                        imdbId = imdbId,
                        tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                        hideCamStreams = creds.hideCamStreams,
                        preferredAudioLang = creds.preferredAudioLang
                    )
                }
                if (ranked.isEmpty()) {
                    throw IllegalStateException("No streams found to preload for ${resolvedMeta.title}")
                }

                val streamUrl = if (creds.hasRdAuth) {
                    realDebridClient.resolveBestCachedStream(
                        rankedStreams = ranked,
                        season = targetSeason,
                        episode = targetEpisode
                    ).unrestrictedLink.downloadUrl
                } else {
                    ranked.firstNotNullOfOrNull { it.stream.directUrl?.takeIf { url -> url.isNotBlank() } }
                        ?: throw IllegalStateException("Connect Real-Debrid in Settings to resolve streams")
                }

                val displayTitle = if (resolvedMeta.isTv && targetSeason != null && targetEpisode != null) {
                    "${resolvedMeta.title} S${targetSeason}E${targetEpisode}"
                } else {
                    resolvedMeta.title
                }

                val result = homeCacheClient.startPreload(
                    baseUrl = baseUrl,
                    streamUrl = streamUrl,
                    title = displayTitle,
                    tmdbId = resolvedMeta.tmdbId
                )
                result.onSuccess { job ->
                    val statusLower = job.status.lowercase()
                    if (statusLower in setOf("ready", "completed", "complete", "done") || job.progress >= 99.0) {
                        showToast("Ready on Home Server!")
                    } else {
                        showToast("Preloading ${meta.title} on Home Server...")
                    }
                }.onFailure { err ->
                    showToast("Home Server preload failed: ${err.message ?: "unreachable"}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                showToast("Home Server preload failed: ${e.message ?: "unable to resolve stream"}")
            }
        }
    }

    fun setEngineHandoffProvider(provider: (() -> EngineHandoff)?) {
        engineHandoffProvider = provider
    }

    fun setLivePlayerBridge(bridge: LivePlayerBridge?) {
        livePlayerBridge = bridge
    }

    private suspend fun ensureActiveSrtFile(
        activeMovie: ActiveMovieContext?,
        session: HubPlaybackSession?
    ): File? {
        val existing = (activePlayerSrtPath ?: session?.subtitleSrtFilePath)
            ?.let { File(it) }
            ?.takeIf { it.exists() }
        if (existing != null) return existing

        val meta = session?.meta
        val title = activeMovie?.title?.takeIf { it.isNotBlank() }
            ?: meta?.title?.takeIf { it.isNotBlank() }
            ?: session?.request?.title
            ?: return null
        val tmdbId = activeMovie?.tmdbId ?: meta?.tmdbId
        val imdbId = meta?.imdbId
        val mediaType = when {
            activeMovie != null -> if (activeMovie.mediaType == MediaKind.TV) "tv" else "movie"
            meta != null -> meta.mediaType
            session?.season != null -> "tv"
            else -> "movie"
        }
        val season = activeMovie?.season ?: session?.season
        val episode = activeMovie?.episode ?: session?.episode
        val preferredLang = keyStore.getPreferredSubtitleLang()

        val downloaded = runCatching {
            subtitleClient.searchAndDownloadBestSubtitle(
                imdbId = imdbId,
                tmdbId = tmdbId,
                title = title,
                mediaType = mediaType,
                season = season,
                episode = episode,
                preferredLang = preferredLang
            )
        }.getOrNull()
        return downloaded?.takeIf { it.exists() }?.also { file ->
            activePlayerSrtPath = file.absolutePath
        }
    }

    fun translateSubtitlesForActiveSession(
        targetLang: String,
        onLoaded: (uri: String, label: String, lang: String) -> Unit
    ) {
        if (!keyStore.getCredentials().hasOpenAiKey) {
            showToast("Add an OpenAI API key in Settings to use AI subtitle translation")
            return
        }
        val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
        translateSubtitlesJob?.cancel()
        translateSubtitlesJob = scope.launch {
            _isTranslatingSubtitles.value = true
            showToast("Translating subtitles to $targetLang...")
            try {
                val langCode = mapLanguageNameToCode(targetLang)
                val translated = withContext(Dispatchers.IO) {
                    val sourceSrt = ensureActiveSrtFile(null, session)
                        ?: throw IllegalStateException("No source subtitles available to translate")
                    val outDir = File(appContext.cacheDir, "ai_subtitles").apply { mkdirs() }
                    val outputFile = File(outDir, "${sourceSrt.nameWithoutExtension}_ai_${langCode}.srt")
                    openAiClient.translateSrtFile(sourceSrt, targetLang, outputFile).getOrThrow()
                }
                if (translated.exists()) {
                    activePlayerSrtPath = translated.absolutePath
                    onLoaded(Uri.fromFile(translated).toString(), "AI · $targetLang", langCode)
                    showToast("AI $targetLang subtitles loaded")
                } else {
                    showToast("Subtitle translation produced no file")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                showToast(e.message ?: "AI subtitle translation failed")
            } finally {
                _isTranslatingSubtitles.value = false
            }
        }
    }

    fun generateAiChaptersForActiveSession() {
        if (!keyStore.getCredentials().hasOpenAiKey) {
            showToast("Add an OpenAI API key in Settings to generate AI chapters")
            return
        }
        val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
        aiChaptersJob?.cancel()
        aiChaptersJob = scope.launch {
            _isGeneratingAiChapters.value = true
            showToast("Generating AI chapters...")
            try {
                val chapters = withContext(Dispatchers.IO) {
                    val srtFile = ensureActiveSrtFile(null, session)
                        ?: throw IllegalStateException("No subtitle transcript available for AI chapters")
                    val durationSec = livePlayerBridge?.getDurationMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
                        ?: 7200.0
                    val compactTranscript = SceneJumpResolver.extractDialogueUpTo(srtFile, durationSec, 18_000)
                    val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
                    val generated = openAiClient.generateAiChapters(title, compactTranscript, durationSec).getOrThrow()
                    generated.mapIndexed { idx, ch ->
                        MediaChapter(
                            index = idx,
                            title = ch.title,
                            timeSec = ch.startSec
                        )
                    }
                }
                _aiChapters.value = chapters
                if (chapters.isNotEmpty()) {
                    showToast("${chapters.size} AI chapters ready")
                } else {
                    showToast("Could not generate chapters for this video")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                showToast(e.message ?: "AI chapter generation failed")
            } finally {
                _isGeneratingAiChapters.value = false
            }
        }
    }

    fun findNextSrtCueForActiveSession(positionSec: Double): Pair<Double, String>? {
        val session = (_currentRoute.value as? HubRoute.Player)?.session
        val srtFile = (activePlayerSrtPath ?: session?.subtitleSrtFilePath)
            ?.let { File(it) }
            ?.takeIf { it.exists() }
            ?: return null
        return runCatching { SceneJumpResolver.findNextCueAfter(srtFile, positionSec) }.getOrNull()
    }

    /**
     * Searches and downloads the top-ranked `.srt` subtitle for [langCode] (e.g. `"ar"` or `"en"`)
     * using [subtitleClient]. Returns the cached local [File] cleanly with zero crash if offline or no match.
     */
    suspend fun autoFetchPreferredSubtitle(
        session: HubPlaybackSession,
        langCode: String
    ): File? {
        val cleanLang = langCode.trim().lowercase()
        if (cleanLang.isBlank() || cleanLang == "off") return null
        val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
        val imdbId = session.meta?.imdbId?.takeIf { it.isNotBlank() }
        val tmdbId = session.meta?.tmdbId?.takeIf { it > 0 }
        if (imdbId == null && tmdbId == null && title.isBlank()) return null

        val file = withContext(Dispatchers.IO) {
            runCatching {
                subtitleClient.searchAndDownloadBestSubtitle(
                    imdbId = imdbId,
                    tmdbId = tmdbId,
                    title = title.takeIf { it.isNotBlank() },
                    mediaType = session.meta?.mediaType ?: if (session.season != null) "tv" else "movie",
                    season = session.season,
                    episode = session.episode,
                    language = cleanLang,
                    preferredLang = cleanLang
                )
            }.getOrNull()
        }
        if (file != null && file.exists() && file.length() > 0L) {
            activePlayerSrtPath = file.absolutePath
            return file
        }
        return null
    }

    fun autoRescueMissingSubtitles(
        preferredLang: String,
        onLoaded: (uri: String, label: String, lang: String?) -> Unit
    ) {
        val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
        val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
        if (title.isBlank()) return
        autoRescueSubJob?.cancel()
        autoRescueSubJob = scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    subtitleClient.searchAndDownloadBestSubtitle(
                        imdbId = session.meta?.imdbId,
                        tmdbId = session.meta?.tmdbId,
                        title = title,
                        mediaType = session.meta?.mediaType ?: if (session.season != null) "tv" else "movie",
                        season = session.season,
                        episode = session.episode,
                        preferredLang = preferredLang
                    )
                }.getOrNull()
            }
            if (file != null && file.exists()) {
                activePlayerSrtPath = file.absolutePath
                onLoaded(Uri.fromFile(file).toString(), "Auto · ${preferredLang.uppercase()}", preferredLang)
                showToast("Auto-loaded ${preferredLang.uppercase()} subtitles")
            }
        }
    }

    private fun refreshTasteDnaAsync(creds: HubCredentials) {
        if (!creds.hasOpenAiKey || !creds.hasTmdbKey) return
        val profileId = _activeProfile.value.id
        if (lastTasteDnaProfileId == profileId && _tasteDnaItems.value.isNotEmpty()) return
        val isKids = _activeProfile.value.isKids
        tasteDnaJob?.cancel()
        tasteDnaJob = scope.launch(Dispatchers.IO) {
            val allEntries = watchProgressStore.getAllEntries()
            val wl = watchProgressStore.getWatchlist()
            val hidden = watchProgressStore.getHiddenKeys()
            val finishedTitles = allEntries
                .filter { it.isCompleted || it.progressPercent >= 85f }
                .map { it.title }
                .filter { it.isNotBlank() }
                .distinct()
                .take(15)
            val abandonedTitles = allEntries
                .filter { !it.isCompleted && it.progressPercent in 5f..40f }
                .map { it.title }
                .filter { it.isNotBlank() }
                .distinct()
                .take(8)
            val watchlistTitles = wl
                .map { it.title }
                .filter { it.isNotBlank() }
                .distinct()
                .take(15)

            if (finishedTitles.size + watchlistTitles.size < 2) return@launch

            val dna = openAiClient.generateTasteDnaRecommendations(
                finishedTitles = finishedTitles,
                abandonedTitles = abandonedTitles,
                watchlistTitles = watchlistTitles,
                hiddenTitles = emptyList()
            ).getOrNull() ?: return@launch

            val resolved = coroutineScope {
                dna.titles.map { query ->
                    async {
                        val candidates = runCatching {
                            tmdbClient.searchMulti(query.title, kidsMode = isKids)
                        }.getOrDefault(emptyList())
                        candidates.firstOrNull { cand ->
                            val typeOk = when (query.mediaType.lowercase()) {
                                "movie" -> cand.isMovie
                                "tv" -> cand.isTv
                                else -> true
                            }
                            typeOk && (query.year == null || cand.year == null || kotlin.math.abs(cand.year - query.year) <= 1)
                        } ?: candidates.firstOrNull()
                    }
                }.awaitAll()
            }.filterNotNull()
                .filterNot { isMetaHidden(it, hidden) }
                .distinctBy { "${it.mediaType}:${it.tmdbId}" }

            if (resolved.isNotEmpty() && isActive) {
                lastTasteDnaProfileId = profileId
                _tasteDnaTitle.value = dna.rowTitle
                _tasteDnaItems.value = resolved
            }
        }
    }

    private fun mapLanguageNameToCode(targetLang: String): String = when (targetLang.trim().lowercase()) {
        "arabic", "ar" -> "ar"
        "english", "en" -> "en"
        "spanish", "es" -> "es"
        "french", "fr" -> "fr"
        "german", "de" -> "de"
        "japanese", "ja" -> "ja"
        "korean", "ko" -> "ko"
        "italian", "it" -> "it"
        "portuguese", "pt" -> "pt"
        "turkish", "tr" -> "tr"
        else -> targetLang.trim().take(2).lowercase().ifBlank { "en" }
    }

    private fun fetchExternalSkipSegmentsAsync(imdbId: String?, season: Int?, episode: Int?) {
        introDbJob?.cancel()
        _externalSkipSegments.value = emptyList()
        if (imdbId.isNullOrBlank() || season == null || episode == null) return
        introDbJob = scope.launch(Dispatchers.IO) {
            val intro = runCatching { introDbClient.getIntroSegment(imdbId, season, episode) }.getOrNull()
            if (intro != null && isActive) {
                _externalSkipSegments.value = listOf(
                    SkippableSegment(
                        chapterIndex = -1,
                        title = "Intro",
                        kind = SkipSegmentKind.INTRO,
                        startMs = intro.startMs,
                        endMs = intro.endMs
                    )
                )
            }
        }
    }

    fun searchOnlineSubtitlesForActiveSession(languageOverride: String? = null) {
        val session = (_currentRoute.value as? HubRoute.Player)?.session ?: return
        onlineSubtitlesJob?.cancel()
        onlineSubtitlesJob = scope.launch {
            _isSearchingOnlineSubtitles.value = true
            try {
                val (displayLang, isAllLanguages, candidates) = withContext(Dispatchers.IO) {
                    val requested = (languageOverride ?: keyStore.getPreferredSubtitleLang()).trim().lowercase()
                    val allLangs = requested.isBlank() || requested == "all"
                    val queryLang = if (allLangs) "en,ar,es,fr,de,tr,pt,it" else requested
                    val labelLang = if (allLangs) "ALL" else requested
                    val title = session.meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
                    val found = subtitleClient.searchSubtitlesList(
                        imdbId = session.meta?.imdbId,
                        title = title,
                        year = session.meta?.year,
                        season = session.season,
                        episode = session.episode,
                        language = queryLang,
                        limit = if (allLangs) 15 else 10
                    )
                    Triple(labelLang, allLangs, found)
                }
                onlineSubtitleCandidates = candidates
                _onlineSubtitles.value = candidates.map { c ->
                    OnlineSubtitleOption(
                        id = c.id,
                        label = c.releaseName.ifBlank { "${c.language.uppercase()} (${c.source})" },
                        language = c.language.ifBlank { if (isAllLanguages) "" else displayLang },
                        source = c.source,
                        isHearingImpaired = c.isHearingImpaired
                    )
                }
                if (candidates.isEmpty()) {
                    val toastMsg = if (isAllLanguages) {
                        "No online subtitles found"
                    } else {
                        "No online subtitles found for ${displayLang.uppercase()}"
                    }
                    showToast(toastMsg)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                showToast(e.message ?: "Online subtitle search failed")
            } finally {
                _isSearchingOnlineSubtitles.value = false
            }
        }
    }

    fun downloadOnlineSubtitle(
        option: OnlineSubtitleOption,
        onLoaded: (uri: String, label: String, lang: String?) -> Unit
    ) {
        val candidate = onlineSubtitleCandidates.firstOrNull { it.id == option.id }
        if (candidate == null) {
            showToast("Subtitle option expired — search again")
            return
        }
        val session = (_currentRoute.value as? HubRoute.Player)?.session
        scope.launch {
            showToast("Downloading ${option.language.uppercase()} subtitle...")
            val file = withContext(Dispatchers.IO) {
                val baseKey = session?.meta?.imdbId?.takeIf { it.isNotBlank() }
                    ?: session?.meta?.tmdbId?.toString()
                    ?: "live"
                val epSuffix = if (session?.season != null && session.episode != null) {
                    "_s${session.season}e${session.episode}"
                } else ""
                runCatching {
                    subtitleClient.downloadCandidate(candidate, "$baseKey$epSuffix")
                }.getOrNull()
            }
            if (file != null && file.exists()) {
                activePlayerSrtPath = file.absolutePath
                onLoaded(Uri.fromFile(file).toString(), option.label, option.language)
                showToast("Subtitle loaded (${option.language.uppercase()})")
            } else {
                showToast("Could not download selected subtitle")
            }
        }
    }

    /**
     * Resolves an alternative [ScraperStream] to a direct playable HTTP(S) URL for dual-stream
     * external audio merge without mutating active playback state or disrupting video playback.
     */
    suspend fun resolveExternalAudioUrl(stream: ScraperStream): String? {
        val direct = stream.directUrl?.trim()
        if (!direct.isNullOrBlank()) return direct
        if (stream.infoHash.isBlank()) return null
        if (!keyStore.getCredentials().hasRdAuth) return null

        val playerSession = (_currentRoute.value as? HubRoute.Player)?.session
        val detail = _detailState.value
        val season = playerSession?.season
            ?: detail.selectedSeason.takeIf { detail.meta?.isTv == true }
        val episode = playerSession?.episode
            ?: detail.selectedEpisode?.episodeNumber?.takeIf { detail.meta?.isTv == true }

        return try {
            val resolved = realDebridClient.resolveBestCachedStream(
                rankedStreams = listOf(RankedStream(stream = stream, score = 0)),
                maxAttempts = 1,
                season = season,
                episode = episode,
                onProgress = null
            )
            resolved.unrestrictedLink.downloadUrl.takeIf { it.isNotBlank() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    fun switchPlaybackSource(source: SwitchableSource, currentPositionMs: Long) {
        val currentSession = (_currentRoute.value as? HubRoute.Player)?.session ?: return
        val targetRanked = currentSession.rankedCandidates.firstOrNull { rankedSourceId(it) == source.id }
        if (targetRanked == null) {
            showToast("Selected source is no longer available")
            return
        }
        resolveJob?.cancel()
        resolveJob = scope.launch {
            showToast("Switching to ${source.qualityBadge} ${source.label.take(28)}...")
            try {
                val localDirectUrl = targetRanked.stream.directUrl?.takeIf {
                    targetRanked.stream.source == LOCAL_CACHE_SOURCE_LABEL && it.isNotBlank()
                }
                val resolved = if (localDirectUrl != null) {
                    ResolvedStreamResult(
                        rankedStream = targetRanked,
                        unrestrictedLink = RdUnrestrictedLink(
                            id = targetRanked.stream.infoHash,
                            filename = currentSession.request.title,
                            downloadUrl = localDirectUrl
                        )
                    )
                } else {
                    realDebridClient.resolveBestCachedStream(
                        rankedStreams = listOf(targetRanked),
                        season = currentSession.season,
                        episode = currentSession.episode
                    )
                }
                // Read live playback state AFTER stream resolution completes so position/speed/subDelay never jump backward
                val liveHandoff = engineHandoffProvider?.invoke()
                val livePositionMs = (liveHandoff?.positionMs ?: currentPositionMs).coerceAtLeast(0L)
                val updatedSession = currentSession.copy(
                    request = currentSession.request.copy(
                        url = resolved.unrestrictedLink.downloadUrl,
                        mimeType = resolved.unrestrictedLink.mimeType
                    ),
                    startPosMs = livePositionMs,
                    activeSourceId = source.id,
                    initialPlaybackSpeed = liveHandoff?.playbackSpeed ?: currentSession.initialPlaybackSpeed,
                    initialSubDelaySec = liveHandoff?.subDelaySec ?: currentSession.initialSubDelaySec
                )
                navigateTo(HubRoute.Player(updatedSession))
                showToast("Switched source (${source.qualityBadge})")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                showToast(e.message ?: "Could not switch to that source")
            }
        }
    }

    fun resumeContinueWatching(entry: WatchProgressEntry) {
        val meta = MediaItemMeta(
            tmdbId = entry.tmdbId,
            imdbId = entry.imdbId,
            mediaType = entry.mediaType,
            title = entry.title,
            posterPath = entry.posterPath,
            backdropPath = entry.backdropPath
        )
        smartPlay(
            meta = meta,
            season = entry.season,
            episode = entry.episode,
            episodeTitle = entry.episodeTitle
        )
    }

    private fun nextEpisodePrefetchKey(meta: MediaItemMeta, next: TvEpisodeMeta): String =
        "${meta.tmdbId}:s${next.seasonNumber}e${next.episodeNumber}"

    private fun clearNextEpisodePrefetchCaches() {
        prefetchedNextStreamJobs.values.forEach { it.cancel() }
        prefetchedNextStreamJobs.clear()
        prefetchedNextResolved.values.forEach { it.cancel() }
        prefetchedNextResolved.clear()
        prefetchedNextStreams.clear()
    }

    /**
     * 2-Stage Next-Episode Prefetch — Stage 1 (Read-Only):
     * At >= 88% playback of a >60s episode with a known [HubPlaybackSession.nextEpisode],
     * scrapes & ranks streams (and warms subtitles) once per episode key with ZERO Real-Debrid writes.
     */
    fun onPlaybackProgressTick(session: HubPlaybackSession, posMs: Long, durMs: Long) {
        val meta = session.meta ?: return
        val next = session.nextEpisode ?: return
        // Start read-only Stage 1 at 78% so streams are already scraped before the 82% credits-chapter Up Next trigger
        if (durMs <= 60_000L || posMs < (durMs * 0.78).toLong()) return
        val key = nextEpisodePrefetchKey(meta, next)
        if (prefetchedNextStreams.containsKey(key) || prefetchedNextStreamJobs[key]?.isActive == true) return
        // Store empty sentinel immediately so failed/empty scrapes never retry on every progress tick
        prefetchedNextStreams.putIfAbsent(key, emptyList())

        prefetchedNextStreamJobs[key] = scope.launch(Dispatchers.IO) {
            try {
                val resolvedMeta = ensureImdbId(meta)
                val imdbId = resolvedMeta.imdbId ?: return@launch
                val creds = keyStore.getCredentials()
                val ranked = runCatching {
                    scraperClient.fetchAndRankEpisodeStreams(
                        imdbId = imdbId,
                        season = next.seasonNumber,
                        episode = next.episodeNumber,
                        tvSupportsDolbyVision = effectiveDolbyVisionSupport(creds),
                        hideCamStreams = creds.hideCamStreams,
                        preferredAudioLang = creds.preferredAudioLang
                    )
                }.getOrDefault(emptyList())
                if (ranked.isNotEmpty()) {
                    prefetchedNextStreams[key] = ranked
                }

                val subKey = warmMediaKey(resolvedMeta, next.seasonNumber, next.episodeNumber)
                val existingSub = warmedSubtitleCache[subKey]
                val nowMs = System.currentTimeMillis()
                if (existingSub == null || nowMs - existingSub.first >= WARMED_SUBTITLE_TTL_MS || !existingSub.second.exists()) {
                    val subFile = runCatching {
                        subtitleClient.searchAndDownloadBestSubtitle(
                            imdbId = imdbId,
                            tmdbId = resolvedMeta.tmdbId,
                            title = resolvedMeta.title,
                            mediaType = resolvedMeta.mediaType,
                            season = next.seasonNumber,
                            episode = next.episodeNumber,
                            preferredLang = creds.preferredSubtitleLang
                        )
                    }.getOrNull()
                    if (subFile != null && subFile.exists()) {
                        warmedSubtitleCache[subKey] = System.currentTimeMillis() to subFile
                    }
                }
            } finally {
                prefetchedNextStreamJobs.remove(key)
            }
        }
    }

    /**
     * 2-Stage Next-Episode Prefetch — Stage 2 (Up Next card visible):
     * If Stage 1 already ranked streams for [HubPlaybackSession.nextEpisode] and no resolve is
     * in flight yet, pre-resolves the top cached stream (`maxAttempts = 2`) into [prefetchedNextResolved].
     */
    fun warmUpNextEpisodeStream(session: HubPlaybackSession) {
        val meta = session.meta ?: return
        val next = session.nextEpisode ?: return
        val key = nextEpisodePrefetchKey(meta, next)
        val existing = prefetchedNextResolved[key]
        if (existing != null && !existing.isCancelled) return
        val ranked = prefetchedNextStreams[key]
        if (ranked.isNullOrEmpty()) return
        if (!keyStore.getCredentials().hasRdAuth) return

        prefetchedNextResolved[key] = scope.async(Dispatchers.IO) {
            runCatching {
                realDebridClient.resolveBestCachedStream(
                    rankedStreams = ranked.take(2),
                    maxAttempts = 2,
                    season = next.seasonNumber,
                    episode = next.episodeNumber
                )
            }.getOrNull()
        }
    }

    fun playNextEpisode(currentSession: HubPlaybackSession, exitOnFailure: Boolean = false) {
        val meta = currentSession.meta ?: return
        val next = currentSession.nextEpisode ?: return
        val key = nextEpisodePrefetchKey(meta, next)
        val preResolvedDeferred = prefetchedNextResolved.remove(key)
        val preScraped = prefetchedNextStreams.remove(key)

        if (preResolvedDeferred != null || !preScraped.isNullOrEmpty()) {
            val creds = keyStore.getCredentials()
            if (!creds.hasRdAuth) {
                showToast("Connect Real-Debrid in Settings to stream")
                navigateTo(HubRoute.Settings)
                return
            }
            resolveJob?.cancel()
            resolveJob = scope.launch {
                try {
                    val resolvedMeta = ensureImdbId(meta)
                    val preResolved = preResolvedDeferred?.let { runCatching { it.await() }.getOrNull() }
                    val ranked = when {
                        !preScraped.isNullOrEmpty() -> preScraped
                        preResolved != null -> listOf(preResolved.rankedStream)
                        else -> emptyList()
                    }
                    if (preResolved != null) {
                        resolveAndLaunch(
                            meta = resolvedMeta,
                            candidates = ranked,
                            allRankedForSwitching = ranked,
                            season = next.seasonNumber,
                            episode = next.episodeNumber,
                            episodeTitle = next.title,
                            pendingSceneQuery = null,
                            preResolvedStream = preResolved
                        )
                        return@launch
                    }
                    if (ranked.isNotEmpty()) {
                        showToast("Loading next episode: S${next.seasonNumber}E${next.episodeNumber}...")
                        resolveAndLaunch(
                            meta = resolvedMeta,
                            candidates = ranked,
                            allRankedForSwitching = ranked,
                            season = next.seasonNumber,
                            episode = next.episodeNumber,
                            episodeTitle = next.title,
                            pendingSceneQuery = null
                        )
                        return@launch
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    val msg = e.message ?: "Unable to resolve next episode"
                    val toastDuration = if (e is RealDebridException && e.isSingleIpError) 7_500L else 3_200L
                    showToast(msg, toastDuration)
                    if (exitOnFailure) navigateBack()
                    return@launch
                }
                // Fallback to full smartPlay if prefetched data was empty/expired
                smartPlay(
                    meta = meta,
                    season = next.seasonNumber,
                    episode = next.episodeNumber,
                    episodeTitle = next.title,
                    forceInstant = true,
                    onFailure = if (exitOnFailure) ({ navigateBack() }) else null
                )
            }
            return
        }

        smartPlay(
            meta = meta,
            season = next.seasonNumber,
            episode = next.episodeNumber,
            episodeTitle = next.title,
            forceInstant = true,
            onFailure = if (exitOnFailure) ({ navigateBack() }) else null
        )
    }

    private suspend fun ensureImdbId(meta: MediaItemMeta): MediaItemMeta {
        if (!meta.imdbId.isNullOrBlank()) return meta
        val imdbId = tmdbClient.getImdbId(meta.mediaType, meta.tmdbId)
        return if (!imdbId.isNullOrBlank()) meta.copy(imdbId = imdbId) else meta
    }

    private suspend fun computeNextEpisode(
        meta: MediaItemMeta,
        season: Int,
        episode: Int
    ): TvEpisodeMeta? {
        val detail = _detailState.value
        val cachedEps = detail.seasonEpisodes.takeIf {
            it.isNotEmpty() && detail.meta?.tmdbId == meta.tmdbId && detail.selectedSeason == season
        }
        val eps = cachedEps
            ?: runCatching { tmdbClient.seasonEpisodes(meta.tmdbId, season) }.getOrDefault(emptyList())
        val sameSeasonNext = eps.firstOrNull { it.episodeNumber == episode + 1 }
        if (sameSeasonNext != null) return sameSeasonNext

        // Cross-season advance: check if season + 1 exists via TmdbDetail.seasons
        val seasons = detail.details?.takeIf { detail.meta?.tmdbId == meta.tmdbId }?.seasons
            ?: runCatching { tmdbClient.tvDetails(meta.tmdbId, keyStore.getWatchRegion()).seasons }
                .getOrDefault(emptyList())
        val nextSeasonSummary = seasons
            .filter { it.seasonNumber > season && it.episodeCount > 0 }
            .minByOrNull { it.seasonNumber }
            ?: return null
        val nextSeasonEps = runCatching {
            tmdbClient.seasonEpisodes(meta.tmdbId, nextSeasonSummary.seasonNumber)
        }.getOrDefault(emptyList())
        return nextSeasonEps.firstOrNull { it.episodeNumber == 1 } ?: nextSeasonEps.firstOrNull()
    }

    private suspend fun resolveAndLaunch(
        meta: MediaItemMeta,
        candidates: List<RankedStream>,
        allRankedForSwitching: List<RankedStream>,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
        pendingSceneQuery: String?,
        preResolvedStream: ResolvedStreamResult? = null
    ) {
        playFocusDwellJob?.cancel()
        playFocusDwellJob = null

        val mediaKey = warmMediaKey(meta, season, episode)
        val cachedSub = warmedSubtitleCache[mediaKey]
            ?.takeIf { System.currentTimeMillis() - it.first < WARMED_SUBTITLE_TTL_MS && it.second.exists() }
            ?.second

        // Launch subtitle search on viewModel scope (NOT a child of coroutineScope) so a slow
        // blocking OkHttp call never stalls player launch, Cancel, or error reporting beyond 1.5s.
        val subDeferred = if (cachedSub != null) {
            null
        } else {
            scope.async(Dispatchers.IO) {
                val preferredLang = keyStore.getPreferredSubtitleLang()
                runCatching {
                    subtitleClient.searchAndDownloadBestSubtitle(
                        imdbId = meta.imdbId,
                        tmdbId = meta.tmdbId,
                        title = meta.title,
                        mediaType = meta.mediaType,
                        season = season,
                        episode = episode,
                        preferredLang = preferredLang
                    )
                }.getOrNull()?.also { file ->
                    if (file.exists()) {
                        warmedSubtitleCache[mediaKey] = System.currentTimeMillis() to file
                    }
                }
            }
        }
        val (resolved, subFile) = try {
            val rdResult = if (preResolvedStream != null) {
                preResolvedStream
            } else {
                val topHash = streamCandidateKey(candidates.firstOrNull())
                val warmDeferred = inFlightWarmResolve
                val canReuseWarm = warmDeferred != null &&
                    !warmDeferred.isCancelled &&
                    warmedStreamKey == mediaKey &&
                    topHash != null &&
                    warmedStreamTopHash == topHash &&
                    (System.currentTimeMillis() - warmedStreamStartedAtMs) < WARMED_STREAM_TTL_MS
                val reused = if (canReuseWarm) {
                    inFlightWarmResolve = null
                    warmedStreamKey = null
                    warmedStreamTopHash = null
                    warmedStreamStartedAtMs = 0L
                    runCatching { warmDeferred.await() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                } else {
                    null
                }
                reused ?: realDebridClient.resolveBestCachedStream(
                    rankedStreams = candidates,
                    season = season,
                    episode = episode,
                    onProgress = { status ->
                        _detailState.update { it.copy(resolvingStatus = status) }
                    }
                )
            }
            val downloadedSub = cachedSub ?: if (subDeferred != null) {
                val awaited = withTimeoutOrNull(1_500L) { subDeferred.await() }
                if (awaited == null) {
                    subDeferred.cancel()
                }
                awaited
            } else {
                null
            }
            rdResult to downloadedSub
        } catch (t: Throwable) {
            subDeferred?.cancel()
            throw t
        }

        val subDelayKey = subtitleDelayMediaKey(meta, season, episode)
        val (ioTriple, savedSubDelaySec) = withContext(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            val triple = Triple(
                watchProgressStore.getEntry(meta.tmdbId, meta.mediaType, season, episode),
                watchProgressStore.getShowTrackPreference(meta.tmdbId),
                effectiveDolbyVisionSupport(creds)
            )
            val delaySec = subDelayKey?.let { watchProgressStore.getSubtitleDelay(it) } ?: 0.0
            triple to delaySec
        }
        val (saved, showTrackPref, tvSupportsDv) = ioTriple
        val resumeMs = if (saved != null && !saved.isCompleted && saved.positionMs > 15_000L) {
            saved.positionMs
        } else 0L

        val detailSnapshot = _detailState.value
        val cachedNextEp = if (meta.isTv && season != null && episode != null) {
            detailSnapshot.seasonEpisodes
                .takeIf { it.isNotEmpty() && detailSnapshot.meta?.tmdbId == meta.tmdbId && detailSnapshot.selectedSeason == season }
                ?.firstOrNull { it.episodeNumber == episode + 1 }
        } else null

        val cachedCast = detailSnapshot
            .takeIf { it.meta?.tmdbId == meta.tmdbId }
            ?.details?.cast
            ?.takeIf { it.isNotEmpty() }
            .orEmpty()
        val xRayCast = cachedCast.take(12).map { member ->
            XRayCastMember(
                name = member.name,
                character = member.character,
                photoUrl = member.profileUrl("w185")
            )
        }

        val displayTitle = if (meta.isTv && season != null && episode != null) {
            val epSuffix = episodeTitle?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            "${meta.title} S${season}E${episode}$epSuffix"
        } else {
            meta.title
        }

        _currentAvailableStreams.value = allRankedForSwitching.map { it.stream }
        val topRanked = allRankedForSwitching.take(10)
        val switchableSources = topRanked.map { it.toSwitchableSource(tvSupportsDv) }
        val activeSourceId = rankedSourceId(resolved.rankedStream)

        val externalSubs = subFile?.takeIf { it.exists() }?.let { listOf(Uri.fromFile(it).toString()) }.orEmpty()
        activePlayerSrtPath = subFile?.absolutePath
        onlineSubtitleCandidates = emptyList()
        _onlineSubtitles.value = emptyList()
        _isSearchingOnlineSubtitles.value = false
        aiChaptersJob?.cancel()
        _aiChapters.value = emptyList()
        _isGeneratingAiChapters.value = false
        translateSubtitlesJob?.cancel()
        _isTranslatingSubtitles.value = false
        autoRescueSubJob?.cancel()
        val session = HubPlaybackSession(
            request = MediaRequest(
                url = resolved.unrestrictedLink.downloadUrl,
                title = displayTitle,
                mimeType = resolved.unrestrictedLink.mimeType,
                externalSubtitles = externalSubs
            ),
            startPosMs = resumeMs,
            meta = meta,
            season = season,
            episode = episode,
            episodeTitle = episodeTitle,
            nextEpisode = cachedNextEp,
            pendingSceneQuery = pendingSceneQuery,
            subtitleSrtFilePath = subFile?.absolutePath,
            availableSources = switchableSources,
            activeSourceId = activeSourceId,
            rankedCandidates = topRanked,
            initialSubDelaySec = savedSubDelaySec,
            castMembers = xRayCast,
            preferredShowAudioLang = showTrackPref?.audioLang,
            preferredShowSubLang = showTrackPref?.subtitleLang,
            preferredShowSubsOff = showTrackPref?.subtitlesOff ?: false
        )

        // Non-blocking IntroDB fetch in background (0ms startup delay)
        fetchExternalSkipSegmentsAsync(meta.imdbId, season, episode)

        _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
        navigateTo(HubRoute.Player(session))

        // Non-blocking next-episode & X-Ray cast enrichment after launch (0ms startup delay)
        fetchPlayerMetadataAsync(
            session = session,
            needNextEpisode = meta.isTv && season != null && episode != null && cachedNextEp == null,
            needCast = xRayCast.isEmpty()
        )
    }

    private fun fetchPlayerMetadataAsync(
        session: HubPlaybackSession,
        needNextEpisode: Boolean,
        needCast: Boolean
    ) {
        playerMetadataJob?.cancel()
        if (!needNextEpisode && !needCast) return
        val meta = session.meta ?: return
        val season = session.season
        val episode = session.episode
        val sessionUrl = session.request.url
        playerMetadataJob = scope.launch(Dispatchers.IO) {
            val nextEpDeferred = if (needNextEpisode && meta.isTv && season != null && episode != null) {
                async {
                    runCatching { computeNextEpisode(meta, season, episode) }.getOrNull()
                }
            } else null
            val castDeferred = if (needCast) {
                async<List<XRayCastMember>> {
                    val creds = keyStore.getCredentials()
                    if (!creds.hasTmdbKey) emptyList()
                    else runCatching {
                        val castList = if (meta.isTv) {
                            tmdbClient.tvDetails(meta.tmdbId, creds.watchRegion).cast
                        } else {
                            tmdbClient.movieDetails(meta.tmdbId, creds.watchRegion).cast
                        }
                        castList.take(12).map { member ->
                            XRayCastMember(
                                name = member.name,
                                character = member.character,
                                photoUrl = member.profileUrl("w185")
                            )
                        }
                    }.getOrDefault(emptyList())
                }
            } else null

            val fetchedNextEp = nextEpDeferred?.await()
            val fetchedCast = castDeferred?.await().orEmpty()
            if (!isActive || (fetchedNextEp == null && fetchedCast.isEmpty())) return@launch

            withContext(Dispatchers.Main.immediate) {
                val currentRoute = _currentRoute.value as? HubRoute.Player ?: return@withContext
                val currentSession = currentRoute.session
                if (currentSession.meta?.tmdbId != meta.tmdbId ||
                    currentSession.season != season ||
                    currentSession.episode != episode
                ) return@withContext

                val updatedSession = currentSession.copy(
                    nextEpisode = fetchedNextEp ?: currentSession.nextEpisode,
                    castMembers = if (fetchedCast.isNotEmpty()) fetchedCast else currentSession.castMembers
                )
                if (updatedSession != currentSession) {
                    val updatedRoute = HubRoute.Player(updatedSession)
                    if (backStack.lastOrNull() is HubRoute.Player) {
                        backStack[backStack.lastIndex] = updatedRoute
                    }
                    _currentRoute.value = updatedRoute
                }
            }
        }
    }

    fun recordPlaybackProgress(
        session: HubPlaybackSession,
        positionMs: Long,
        durationMs: Long,
        ended: Boolean
    ) {
        val meta = session.meta ?: return
        if (durationMs <= 0L) return
        val effectivePos = if (ended) durationMs else positionMs
        // Never wipe a saved resume position with 00:00 if the user exited during initial buffering
        // or before the player's resume seek settled.
        if (!ended && session.startPosMs > 15_000L && effectivePos < 10_000L) {
            return
        }
        val entry = WatchProgressEntry(
            tmdbId = meta.tmdbId,
            imdbId = meta.imdbId,
            mediaType = meta.mediaType,
            title = meta.title,
            posterPath = meta.posterPath,
            backdropPath = meta.backdropPath,
            season = session.season,
            episode = session.episode,
            episodeTitle = session.episodeTitle,
            positionMs = effectivePos,
            durationMs = durationMs,
            updatedAtMs = System.currentTimeMillis()
        )
        scope.launch(Dispatchers.IO) {
            watchProgressStore.upsertProgress(entry)
            if (entry.isCompleted || ended) {
                WatchNextPublisher.removeWatchNext(appContext, entry.tmdbId, entry.mediaType)
            } else {
                WatchNextPublisher.publishWatchNext(appContext, entry)
            }
            val cw = watchProgressStore.getContinueWatching()
            val watched = computeWatchedKeys()
            val creds = keyStore.getCredentials()
            withContext(Dispatchers.Main.immediate) {
                _watchedKeys.value = watched
                _homeState.update { it.copy(continueWatching = cw, credentials = creds) }
            }
            if (creds.hasTraktAuth) {
                watchProgressStore.scrobbleToTrakt(
                    action = if (ended) "stop" else "pause",
                    entry = entry,
                    creds = creds
                )
            }
        }
    }

    private fun subtitleDelayMediaKey(meta: MediaItemMeta?, season: Int?, episode: Int?): String? {
        if (meta == null) return null
        return if (meta.isTv && season != null && episode != null) {
            "tv_${meta.tmdbId}_s${season}e${episode}"
        } else {
            "${meta.mediaType.lowercase()}_${meta.tmdbId}"
        }
    }

    fun saveSubtitleDelay(session: HubPlaybackSession, delaySec: Double) {
        val key = subtitleDelayMediaKey(session.meta, session.season, session.episode) ?: return
        scope.launch(Dispatchers.IO) {
            watchProgressStore.saveSubtitleDelay(key, delaySec)
        }
    }

    // --- Real-Debrid Cloud, Season-Pack File Picker & Live Download Polling ---

    fun refreshCloudTorrents(silent: Boolean = false) {
        scope.launch {
            val hasRd = withContext(Dispatchers.IO) { keyStore.getCredentials().hasRdAuth }
            if (!hasRd) {
                if (!silent) {
                    _cloudState.value = RdCloudUiState(errorMessage = "Real-Debrid is not connected. Link it in Settings.")
                }
                return@launch
            }
            if (!silent) _cloudState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val list = realDebridClient.getTorrents(limit = 50, forceRefresh = !silent)
                _cloudState.update { it.copy(torrents = list, isLoading = false, errorMessage = null) }
                val hasActiveDownloads = list.any { isTorrentInProgress(it.status) }
                if (hasActiveDownloads || trackedOrderingIds.isNotEmpty()) {
                    startCloudPollingIfNeeded()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (!silent) {
                    _cloudState.update {
                        it.copy(isLoading = false, errorMessage = e.message ?: "Failed to load Real-Debrid cloud")
                    }
                }
            }
        }
    }

    private fun isTorrentInProgress(status: String): Boolean {
        val s = status.lowercase()
        return s == "downloading" || s == "queued" || s == "magnet_conversion" || s == "compressing" || s == "uploading"
    }

    private fun startCloudPollingIfNeeded() {
        if (cloudOrderPollJob?.isActive == true) return
        cloudOrderPollJob = scope.launch {
            while (isActive) {
                val inPlayer = _currentRoute.value is HubRoute.Player
                val onCloud = _currentRoute.value == HubRoute.Cloud
                val pollIntervalMs = when {
                    onCloud -> 5_000L
                    inPlayer && trackedOrderingIds.isEmpty() -> 30_000L
                    else -> 20_000L
                }
                delay(pollIntervalMs)
                if (inPlayer && trackedOrderingIds.isEmpty()) continue
                if (!withContext(Dispatchers.IO) { keyStore.getCredentials().hasRdAuth }) break
                val limit = if (onCloud) 50 else 20
                val list = runCatching { realDebridClient.getTorrents(limit = limit, forceRefresh = true) }.getOrNull() ?: continue
                _cloudState.update { it.copy(torrents = list) }

                val completedNow = trackedOrderingIds.filter { id ->
                    list.any { it.id == id && it.status.equals("downloaded", ignoreCase = true) }
                }
                completedNow.forEach { id ->
                    trackedOrderingIds.remove(id)
                    val torrent = list.firstOrNull { it.id == id }
                    val name = torrent?.filename?.takeIf { it.isNotBlank() } ?: "Your torrent"
                    showToast("Ready to Play: $name", 5_500L)
                }

                // Clean up IDs that disappeared or errored out
                trackedOrderingIds.removeAll { id ->
                    val t = list.firstOrNull { it.id == id }
                    t == null || t.status.equals("error", true) || t.status.equals("dead", true) || t.status.equals("virus", true)
                }

                val anyStillActive = list.any { isTorrentInProgress(it.status) } || trackedOrderingIds.isNotEmpty()
                if (!anyStillActive) break
            }
        }
    }

    fun loadTorrentDetails(torrent: RdTorrent) {
        scope.launch {
            _cloudState.update {
                it.copy(
                    activeDetailsTorrent = torrent,
                    activeTorrentDetails = null,
                    isLoadingDetails = true
                )
            }
            val result = realDebridClient.getTorrentDetails(torrent.id)
            result.onSuccess { details ->
                _cloudState.update {
                    it.copy(activeTorrentDetails = details, isLoadingDetails = false)
                }
            }.onFailure { err ->
                _cloudState.update {
                    it.copy(activeDetailsTorrent = null, activeTorrentDetails = null, isLoadingDetails = false)
                }
                showToast(err.message ?: "Failed to load torrent files")
            }
        }
    }

    fun dismissTorrentDetails() {
        _cloudState.update {
            it.copy(activeDetailsTorrent = null, activeTorrentDetails = null, isLoadingDetails = false)
        }
    }

    fun playTorrentFile(torrent: RdTorrent, file: RdTorrentFile, details: RdTorrentDetails) {
        scope.launch {
            _cloudState.update { it.copy(resolvingTorrentId = torrent.id) }
            try {
                val linkIdx = file.linkIndex
                val hosterLink = when {
                    linkIdx != null && linkIdx in details.links.indices -> details.links[linkIdx]
                    details.links.size == 1 -> details.links.first()
                    else -> throw IllegalStateException("File is not downloadable yet (${details.status}).")
                }
                val directUrl = realDebridClient.unrestrictDirectLink(hosterLink).getOrThrow()
                val displayName = file.path.substringAfterLast('/').ifBlank { torrent.filename }
                val session = HubPlaybackSession(
                    request = MediaRequest(
                        url = directUrl,
                        title = displayName
                    )
                )
                _cloudState.update {
                    it.copy(
                        resolvingTorrentId = null,
                        activeDetailsTorrent = null,
                        activeTorrentDetails = null
                    )
                }
                navigateTo(HubRoute.Player(session))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Could not play selected file"
                _cloudState.update { it.copy(resolvingTorrentId = null) }
                showToast(msg)
            }
        }
    }

    fun playRdTorrent(torrent: RdTorrent) {
        // Multi-file downloaded torrents open the Season-Pack File Picker so the user can pick any episode.
        if (torrent.links.size > 1) {
            loadTorrentDetails(torrent)
            return
        }
        scope.launch {
            _cloudState.update { it.copy(resolvingTorrentId = torrent.id, errorMessage = null) }
            try {
                val info = if (torrent.links.isNotEmpty()) torrent else realDebridClient.getTorrentInfo(torrent.id)
                if (info.links.size > 1) {
                    _cloudState.update { it.copy(resolvingTorrentId = null) }
                    loadTorrentDetails(info)
                    return@launch
                }
                val firstLink = info.links.firstOrNull()
                    ?: throw IllegalStateException("Torrent has no downloadable links yet (${info.status}).")
                val unrestricted = realDebridClient.unrestrictLink(firstLink)
                val session = HubPlaybackSession(
                    request = MediaRequest(
                        url = unrestricted.downloadUrl,
                        title = unrestricted.filename.ifBlank { info.filename },
                        mimeType = unrestricted.mimeType
                    )
                )
                _cloudState.update { it.copy(resolvingTorrentId = null) }
                navigateTo(HubRoute.Player(session))
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Could not play cloud torrent"
                _cloudState.update { it.copy(resolvingTorrentId = null, errorMessage = msg) }
                showToast(msg)
            }
        }
    }

    fun deleteRdTorrent(torrent: RdTorrent) {
        scope.launch {
            realDebridClient.deleteTorrent(torrent.id)
            trackedOrderingIds.remove(torrent.id)
            _cloudState.update { state ->
                state.copy(torrents = state.torrents.filterNot { it.id == torrent.id })
            }
            showToast("Deleted from Real-Debrid")
        }
    }

    // --- Settings, QR Onboarding & LAN Config ---

    fun refreshCredentials() {
        scope.launch(Dispatchers.IO) {
            val creds = keyStore.getCredentials()
            withContext(Dispatchers.Main.immediate) {
                _settingsState.update { it.copy(credentials = creds) }
                _homeState.update { it.copy(credentials = creds) }
                if (creds.hasRdAuth) {
                    refreshRdAccountStatus(forceRefresh = false)
                } else {
                    _rdAccountInfo.value = null
                }
            }
        }
    }

    private suspend fun handleRemotePlayFromPhone(rawQuery: String): Result<String> {
        val query = rawQuery.trim()
        if (query.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter a movie/show title, IMDb ID, or TMDB link."))
        }
        val creds = withContext(Dispatchers.IO) { keyStore.getCredentials() }
        val region = creds.watchRegion
        val isKids = _activeProfile.value.isKids

        // Support direct TMDB URLs: themoviedb.org/movie/12345 or /tv/12345
        val tmdbUrlMatch = Regex("themoviedb\\.org/(movie|tv)/(\\d+)", RegexOption.IGNORE_CASE).find(query)
        val imdbMatch = Regex("\\b(tt\\d{6,10})\\b", RegexOption.IGNORE_CASE).find(query)

        val matchedMeta: MediaItemMeta? = when {
            tmdbUrlMatch != null -> {
                val type = tmdbUrlMatch.groupValues[1].lowercase()
                val id = tmdbUrlMatch.groupValues[2].toIntOrNull()
                if (id != null) {
                    runCatching {
                        if (type == "tv") tmdbClient.tvDetails(id, region).meta
                        else tmdbClient.movieDetails(id, region).meta
                    }.getOrNull()
                } else null
            }
            imdbMatch != null -> {
                val imdbId = imdbMatch.groupValues[1].lowercase()
                runCatching { tmdbClient.findByImdbId(imdbId) }.getOrNull()
                    ?: runCatching { tmdbClient.searchMulti(imdbId, kidsMode = isKids).firstOrNull() }.getOrNull()
            }
            else -> {
                runCatching {
                    tmdbClient.searchMulti(query, kidsMode = isKids).firstOrNull()
                }.getOrNull()
            }
        }

        if (matchedMeta == null) {
            return Result.failure(IllegalStateException("No match found for \"$query\"."))
        }

        withContext(Dispatchers.Main.immediate) {
            showToast("Sent from phone: ${matchedMeta.title}", 4_000L)
            if (!matchedMeta.isTv && creds.hasRdAuth && creds.scraperBaseUrls.isNotEmpty()) {
                if (creds.alwaysChooseSource) {
                    navigateTo(HubRoute.Detail(matchedMeta, focusSourcesOnOpen = true))
                } else {
                    navigateTo(HubRoute.Detail(matchedMeta))
                    smartPlay(matchedMeta)
                }
            } else {
                navigateTo(HubRoute.Detail(matchedMeta))
            }
        }
        return Result.success("Sent to TV: ${matchedMeta.title}")
    }

    fun startLanConfigServer() {
        if (lanConfigServer?.isRunning == true || lanServerJob?.isActive == true) {
            lanConfigServer?.localUrl()?.let { url ->
                _settingsState.update { it.copy(lanServerUrl = url, lanServerError = null) }
            }
            return
        }
        _settingsState.update { it.copy(lanServerError = null) }
        lanServerJob = scope.launch(Dispatchers.IO) {
            val server = LanConfigServer(
                keyStore = keyStore,
                onOrderMagnet = { magnet, titleHint ->
                    if (!keyStore.getCredentials().hasRdAuth) {
                        Result.failure(IllegalStateException("Connect Real-Debrid on your TV first."))
                    } else {
                        val ordered = realDebridClient.orderMagnet(magnet)
                        ordered.map { torrent ->
                            val label = torrent.filename.ifBlank { titleHint ?: torrent.hash }
                            scope.launch {
                                if (torrent.status.equals("downloaded", ignoreCase = true)) {
                                    showToast("Ready to Play: $label", 5_000L)
                                } else {
                                    trackedOrderingIds.add(torrent.id)
                                    showToast("Ordered to RD Cloud: $label")
                                    startCloudPollingIfNeeded()
                                }
                                refreshCloudTorrents(silent = true)
                            }
                            "Ordered: $label (${torrent.status})"
                        }
                    }
                },
                onConfigSaved = { updated ->
                    scope.launch {
                        _settingsState.update { it.copy(credentials = updated) }
                        _homeState.update { it.copy(credentials = updated) }
                        showToast("Settings saved from phone!")
                        if (updated.hasRdAuth) {
                            refreshRdAccountStatus(forceRefresh = true)
                        } else {
                            _rdAccountInfo.value = null
                        }
                        refreshHome()
                        checkAddonsHealth()
                    }
                },
                onRemotePlayRequest = { query -> handleRemotePlayFromPhone(query) },
                nowPlayingProvider = {
                    val playerRoute = _currentRoute.value as? HubRoute.Player
                    val bridge = livePlayerBridge
                    if (playerRoute != null && bridge != null) {
                        val s = playerRoute.session
                        val meta = s.meta
                        val subtitle = if (meta?.isTv == true && s.season != null && s.episode != null) {
                            val ep = s.episodeTitle?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                            "S${s.season}E${s.episode}$ep"
                        } else {
                            meta?.year?.toString().orEmpty()
                        }
                        val detailCast = _detailState.value
                            .takeIf { it.meta?.tmdbId == meta?.tmdbId }
                            ?.details?.cast
                            ?.takeIf { it.isNotEmpty() }
                            ?: s.castMembers.mapIndexed { idx, x ->
                                CastMember(
                                    personId = idx,
                                    name = x.name,
                                    character = x.character,
                                    profilePath = x.photoUrl
                                )
                            }
                        NowPlayingSnapshot(
                            title = meta?.title?.takeIf { it.isNotBlank() } ?: s.request.title,
                            subtitle = subtitle,
                            positionMs = bridge.getPositionMs(),
                            durationMs = bridge.getDurationMs(),
                            isPaused = bridge.isPaused(),
                            nightMode = bridge.isNightMode(),
                            cast = detailCast
                        )
                    } else null
                },
                onRemoteCommand = { cmd, value ->
                    when (cmd.lowercase()) {
                        "play_pause" -> {
                            val bridge = livePlayerBridge
                            if (bridge == null) {
                                Result.failure(IllegalStateException("Nothing is playing on TV"))
                            } else {
                                withContext(Dispatchers.Main.immediate) { bridge.togglePause() }
                                Result.success("Toggled playback")
                            }
                        }
                        "seek_rel" -> {
                            val bridge = livePlayerBridge
                            val deltaSec = value?.toLongOrNull() ?: 0L
                            if (bridge == null) {
                                Result.failure(IllegalStateException("Nothing is playing on TV"))
                            } else {
                                withContext(Dispatchers.Main.immediate) { bridge.seekRelativeMs(deltaSec * 1000L) }
                                val sign = if (deltaSec >= 0) "+" else ""
                                Result.success("Seeked ${sign}${deltaSec}s")
                            }
                        }
                        "what_said" -> {
                            val bridge = livePlayerBridge
                            if (bridge == null) {
                                Result.failure(IllegalStateException("Nothing is playing on TV"))
                            } else {
                                withContext(Dispatchers.Main.immediate) { bridge.triggerWhatDidTheySay() }
                                Result.success("Rewound 10s with temp subtitles")
                            }
                        }
                        "night_mode" -> {
                            val bridge = livePlayerBridge
                            if (bridge == null) {
                                Result.failure(IllegalStateException("Nothing is playing on TV"))
                            } else {
                                withContext(Dispatchers.Main.immediate) { bridge.toggleNightMode() }
                                Result.success("Toggled Night Mode")
                            }
                        }
                        "ask_ai" -> {
                            val q = value?.trim().orEmpty()
                            if (q.isBlank()) {
                                Result.failure(IllegalArgumentException("Enter a question or command"))
                            } else {
                                withContext(Dispatchers.Main.immediate) {
                                    handleFallbackSpeechTranscript(q)
                                }
                                Result.success("Sent to GlassPlayer AI: \"$q\"")
                            }
                        }
                        else -> Result.failure(IllegalArgumentException("Unknown command: $cmd"))
                    }
                },
                pickCatalogProvider = {
                    val wl = _watchlist.value.map {
                        MediaItemMeta(
                            tmdbId = it.tmdbId,
                            mediaType = it.mediaType,
                            title = it.title,
                            year = it.year?.toIntOrNull(),
                            posterPath = it.posterPath
                        )
                    }
                    (wl + _homeState.value.trendingMovies).distinctBy { it.tmdbId }.take(16)
                },
                onPickPlayOnTv = { picked ->
                    scope.launch(Dispatchers.Main.immediate) {
                        showToast("Movie Night Match: ${picked.title}!")
                        navigateTo(HubRoute.Detail(picked))
                    }
                },
                watchPartyStatusProvider = { _watchPartyState.value },
                onWatchPartyCommand = { action, code ->
                    when (action) {
                        "host" -> {
                            val hosted = hostWatchParty(null)
                            Result.success("Hosted Watch Party: $hosted")
                        }
                        "join" -> {
                            val clean = WatchPartyClient.normalizeRoomCode(code)
                            if (clean.isEmpty()) {
                                Result.failure(IllegalArgumentException("Enter a valid 8-char room code (e.g. GP-ABCD-1234)"))
                            } else {
                                val joined = hostWatchParty(clean)
                                Result.success("Joined Watch Party: $joined")
                            }
                        }
                        "leave" -> {
                            leaveWatchParty()
                            Result.success("Left Watch Party")
                        }
                        else -> Result.failure(IllegalArgumentException("Unsupported Watch Party action"))
                    }
                },
                requireSessionToken = true
            )
            try {
                val url = server.start()
                if (!isActive) {
                    server.stop()
                    return@launch
                }
                lanConfigServer = server
                _settingsState.update { it.copy(lanServerUrl = url, lanServerError = null) }
            } catch (ce: CancellationException) {
                server.stop()
                throw ce
            } catch (e: Throwable) {
                server.stop()
                _settingsState.update {
                    it.copy(
                        lanServerUrl = null,
                        lanServerError = "Unable to start local server on port ${LanConfigServer.DEFAULT_PORT}: ${e.message ?: e.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    fun stopLanConfigServer() {
        lanServerJob?.cancel()
        lanServerJob = null
        lanConfigServer?.stop()
        lanConfigServer = null
        _settingsState.update { it.copy(lanServerUrl = null, lanServerError = null) }
    }

    fun startRdDeviceAuth() {
        rdPollJob?.cancel()
        rdPollJob = scope.launch {
            _settingsState.update { it.copy(isPollingRd = true, rdStatusMessage = "Requesting Real-Debrid code...") }
            try {
                val code = realDebridClient.requestDeviceCode()
                _settingsState.update {
                    it.copy(
                        rdDeviceCode = code,
                        rdStatusMessage = "Scan QR or visit ${code.verificationUrl} and enter ${code.userCode}"
                    )
                }
                val deadline = System.currentTimeMillis() + (code.expiresInSec * 1000L)
                while (isActive && System.currentTimeMillis() < deadline) {
                    delay(code.intervalSec * 1000L)
                    val credsPair = runCatching { realDebridClient.pollCredentials(code.deviceCode) }.getOrNull()
                    if (credsPair != null) {
                        realDebridClient.exchangeToken(credsPair.first, credsPair.second, code.deviceCode)
                        refreshCredentials()
                        _settingsState.update {
                            it.copy(
                                rdDeviceCode = null,
                                isPollingRd = false,
                                rdStatusMessage = "Real-Debrid connected!"
                            )
                        }
                        showToast("Real-Debrid connected!")
                        return@launch
                    }
                }
                _settingsState.update {
                    it.copy(isPollingRd = false, rdStatusMessage = "Code expired. Start again.")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _settingsState.update {
                    it.copy(isPollingRd = false, rdStatusMessage = e.message ?: "Real-Debrid auth failed")
                }
            }
        }
    }

    fun disconnectRd() {
        rdPollJob?.cancel()
        cloudOrderPollJob?.cancel()
        realDebridClient.clearAllCaches()
        keyStore.clearRdAuth()
        refreshCredentials()
        _cloudState.value = RdCloudUiState()
        _settingsState.update {
            it.copy(rdDeviceCode = null, isPollingRd = false, rdStatusMessage = "Disconnected")
        }
    }

    fun startTraktDeviceAuth() {
        val creds = keyStore.getCredentials()
        if (!creds.hasTraktClientCreds) {
            _settingsState.update {
                it.copy(traktStatusMessage = "Set Trakt Client ID & Secret first via Phone LAN Config QR.")
            }
            return
        }
        traktPollJob?.cancel()
        traktPollJob = scope.launch {
            _settingsState.update { it.copy(isPollingTrakt = true, traktStatusMessage = "Requesting Trakt code...") }
            try {
                val code = watchProgressStore.requestTraktDeviceCode(creds)
                _settingsState.update {
                    it.copy(
                        traktDeviceCode = code,
                        traktStatusMessage = "Scan QR or visit ${code.verificationUrl} and enter ${code.userCode}"
                    )
                }
                val deadline = System.currentTimeMillis() + (code.expiresInSec * 1000L)
                while (isActive && System.currentTimeMillis() < deadline) {
                    delay(code.intervalSec * 1000L)
                    val token = runCatching {
                        watchProgressStore.pollTraktDeviceToken(creds, code.deviceCode)
                    }.getOrNull()
                    if (token != null) {
                        keyStore.saveTraktTokens(token.accessToken, token.refreshToken, token.expiresInSec)
                        refreshCredentials()
                        _settingsState.update {
                            it.copy(
                                traktDeviceCode = null,
                                isPollingTrakt = false,
                                traktStatusMessage = "Trakt connected!"
                            )
                        }
                        showToast("Trakt connected!")
                        return@launch
                    }
                }
                _settingsState.update {
                    it.copy(isPollingTrakt = false, traktStatusMessage = "Trakt code expired. Try again.")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _settingsState.update {
                    it.copy(isPollingTrakt = false, traktStatusMessage = e.message ?: "Trakt auth failed")
                }
            }
        }
    }

    fun disconnectTrakt() {
        traktPollJob?.cancel()
        keyStore.clearTraktAuth()
        refreshCredentials()
        _settingsState.update {
            it.copy(traktDeviceCode = null, isPollingTrakt = false, traktStatusMessage = "Disconnected")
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
        scope.launch(Dispatchers.IO) {
            keyStore.setWatchRegion(region)
            val provider = _homeState.value.selectedProvider
            if (provider != StreamingProvider.ALL) {
                withContext(Dispatchers.Main.immediate) {
                    selectProvider(provider)
                }
            }
        }
    }

    fun setPreferredSubtitleLang(lang: String) {
        val clean = lang.trim().lowercase()
        if (clean.length == 2 && clean.all { it in 'a'..'z' }) {
            updateCredentialsOptimistically { it.copy(preferredSubtitleLang = clean) }
        }
        showToast("Subtitle language: ${lang.uppercase()}")
        scope.launch(Dispatchers.IO) {
            keyStore.setPreferredSubtitleLang(lang)
        }
    }

    fun setPreferredAudioLang(lang: String) {
        val clean = lang.trim().lowercase()
        if (clean.length == 2 && clean.all { it in 'a'..'z' }) {
            updateCredentialsOptimistically { it.copy(preferredAudioLang = clean) }
        }
        showToast("Audio language: ${lang.uppercase()}")
        scope.launch(Dispatchers.IO) {
            keyStore.setPreferredAudioLang(lang)
        }
    }

    fun saveShowTrackPreference(
        tmdbId: Int,
        audioLang: String?,
        subLang: String?,
        subsOff: Boolean
    ) {
        scope.launch(Dispatchers.IO) {
            watchProgressStore.saveShowTrackPreference(
                ShowTrackPreference(
                    tmdbId = tmdbId,
                    audioLang = audioLang,
                    subtitleLang = subLang,
                    subtitlesOff = subsOff
                )
            )
        }
    }

    fun setTvSupportsDolbyVision(supported: Boolean) {
        updateCredentialsOptimistically { it.copy(tvSupportsDolbyVision = supported) }
        showToast(if (supported) "HDR Profile: Dolby Vision TV" else "HDR Profile: Samsung HDR10+")
        scope.launch(Dispatchers.IO) {
            keyStore.setTvSupportsDolbyVision(supported)
        }
    }

    fun setHideCamStreams(hide: Boolean) {
        updateCredentialsOptimistically { it.copy(hideCamStreams = hide) }
        showToast(if (hide) "CAM / Screener streams hidden" else "Showing all streams (CAMs labeled)")
        scope.launch(Dispatchers.IO) {
            keyStore.setHideCamStreams(hide)
        }
    }

    fun setAlwaysChooseSource(enabled: Boolean) {
        updateCredentialsOptimistically { it.copy(alwaysChooseSource = enabled) }
        showToast(if (enabled) "Play Button: Always Choose Source" else "Play Button: Instant Best")
        scope.launch(Dispatchers.IO) {
            keyStore.setAlwaysChooseSource(enabled)
        }
    }

    fun setThemeMode(mode: String) {
        val normalized = mode.trim().lowercase().ifEmpty { "oled" }
        updateCredentialsOptimistically { it.copy(themeMode = normalized) }
        val label = HubThemeMode.fromKey(normalized).label
        showToast("Theme: $label")
        scope.launch(Dispatchers.IO) {
            keyStore.setThemeMode(normalized)
        }
    }

    fun setHomeLayout(layout: String) {
        val normalized = layout.trim().lowercase().ifEmpty { "left_rail" }
        updateCredentialsOptimistically { it.copy(homeLayout = normalized) }
        val label = HubHomeLayout.fromKey(normalized).label
        showToast("Home Layout: $label")
        scope.launch(Dispatchers.IO) {
            keyStore.setHomeLayout(normalized)
        }
    }

    fun setAmbientScreensaverEnabled(enabled: Boolean) {
        updateCredentialsOptimistically { it.copy(ambientScreensaverEnabled = enabled) }
        showToast(if (enabled) "4K Ambient Screensaver: On" else "4K Ambient Screensaver: Off")
        scope.launch(Dispatchers.IO) {
            keyStore.setAmbientScreensaverEnabled(enabled)
        }
    }

    fun setAutoDayNightTheme(enabled: Boolean) {
        updateCredentialsOptimistically { it.copy(autoDayNightTheme = enabled) }
        showToast(if (enabled) "Auto Day/Night Theme: On" else "Auto Day/Night Theme: Off")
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
        showToast(if (parsed == HdrMode.AUTO) "HDR: Auto (${detected.label})" else "HDR: ${parsed.label}")
        scope.launch(Dispatchers.IO) {
            keyStore.setHdrMode(parsed.key)
            keyStore.setTvSupportsDolbyVision(effectiveDv)
        }
    }

    fun setCinemaClarity(clarity: String) {
        val parsed = CinemaClarity.fromKey(clarity)
        updateCredentialsOptimistically { it.copy(cinemaClarity = parsed.key) }
        showToast("Cinema Clarity: ${parsed.label}")
        scope.launch(Dispatchers.IO) {
            keyStore.setCinemaClarity(parsed.key)
        }
    }

    fun hostWatchParty(customRoomCode: String? = null): String {
        val relay = keyStore.getWatchPartyRelayUrl()
        val code = watchPartyClient.startRoom(
            scope = scope,
            roomCode = customRoomCode ?: WatchPartyClient.generateRoomCode(),
            relayBaseUrl = relay,
            onEvent = { ev ->
                scope.launch(Dispatchers.Main.immediate) {
                    suppressWatchPartyBroadcastUntilMs = System.currentTimeMillis() + 1_500L
                    if (ev.action == "open" && ev.tmdbId > 0) {
                        showToast("Watch Party: Opening ${ev.title.ifBlank { "movie" }}...")
                        navigateTo(
                            HubRoute.Detail(
                                MediaItemMeta(
                                    tmdbId = ev.tmdbId,
                                    mediaType = ev.mediaType,
                                    title = ev.title.ifBlank { "Shared Title" }
                                )
                            )
                        )
                        return@launch
                    }
                    val bridge = livePlayerBridge ?: return@launch
                    val localPosMs = bridge.getPositionMs()
                    val localPosSec = localPosMs / 1000.0
                    when (ev.action) {
                        "play" -> {
                            if (WatchPartyClient.shouldApplyRemoteSeek(localPosSec, ev.positionSec)) {
                                bridge.seekRelativeMs(((ev.positionSec * 1000.0) - localPosMs).toLong())
                            }
                            if (bridge.isPaused()) bridge.togglePause()
                        }
                        "pause" -> {
                            if (!bridge.isPaused()) bridge.togglePause()
                        }
                        "seek" -> {
                            if (WatchPartyClient.shouldApplyRemoteSeek(localPosSec, ev.positionSec)) {
                                bridge.seekRelativeMs(((ev.positionSec * 1000.0) - localPosMs).toLong())
                            }
                        }
                        "join" -> showToast("Friend joined Watch Party!")
                    }
                }
            },
            onConnectionChanged = { connected ->
                _watchPartyState.update {
                    it.copy(
                        isConnected = connected,
                        lastStatus = if (connected) "Live" else "Reconnecting..."
                    )
                }
            }
        )
        _watchPartyState.value = WatchPartyState(roomCode = code, isConnected = false, lastStatus = "Connecting...")
        watchPartyClient.sendEvent(scope, "join")
        showToast("Watch Party Room: $code", 5_000L)
        return code
    }

    fun broadcastWatchPartyPlayback(
        action: String,
        positionSec: Double = 0.0,
        title: String = "",
        tmdbId: Int = 0,
        mediaType: String = "movie"
    ) {
        if (action == "play" || action == "pause" || action == "stop") {
            triggerSmartLights(action, title)
        }
        if (!_watchPartyState.value.isActive) return
        if (System.currentTimeMillis() < suppressWatchPartyBroadcastUntilMs) return
        watchPartyClient.sendEvent(
            scope = scope,
            action = action,
            positionSec = positionSec,
            title = title,
            tmdbId = tmdbId,
            mediaType = mediaType
        )
    }

    fun leaveWatchParty() {
        if (_watchPartyState.value.isActive) {
            watchPartyClient.sendEvent(scope, "leave")
        }
        watchPartyClient.stop()
        _watchPartyState.value = WatchPartyState()
        showToast("Left Watch Party")
    }

    fun triggerSmartLights(event: String, title: String = "") {
        SmartHomeWebhook.triggerAsync(scope, keyStore.getSmartLightsWebhookUrl(), event, title)
    }

    // --- Voice & Scene Jumping ---

    private fun resolveLiveVoiceContext(
        activeMovie: ActiveMovieContext?,
        chapters: List<MediaChapter>,
        srtPath: String?
    ): Triple<ActiveMovieContext?, List<MediaChapter>, String?> {
        val playerRoute = _currentRoute.value as? HubRoute.Player
        val bridge = livePlayerBridge
        val resolvedMovie = when {
            activeMovie != null -> {
                val livePos = activeMovie.currentPositionSec
                    ?: bridge?.getPositionMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
                val liveDur = activeMovie.durationSec
                    ?: bridge?.getDurationMs()?.takeIf { it > 0L }?.let { it / 1000.0 }
                activeMovie.copy(currentPositionSec = livePos, durationSec = liveDur)
            }
            playerRoute != null && bridge != null -> {
                val session = playerRoute.session
                val meta = session.meta
                val title = meta?.title?.takeIf { it.isNotBlank() } ?: session.request.title
                ActiveMovieContext(
                    title = title,
                    year = meta?.year,
                    tmdbId = meta?.tmdbId,
                    durationSec = bridge.getDurationMs().takeIf { it > 0L }?.let { it / 1000.0 },
                    currentPositionSec = bridge.getPositionMs().takeIf { it > 0L }?.let { it / 1000.0 },
                    mediaType = if (meta?.isTv == true || session.season != null) MediaKind.TV else MediaKind.MOVIE,
                    season = session.season,
                    episode = session.episode
                )
            }
            else -> null
        }
        val resolvedChapters = chapters.ifEmpty {
            if (playerRoute != null) bridge?.getChapters().orEmpty() else emptyList()
        }
        val resolvedSrt = srtPath
            ?: activePlayerSrtPath
            ?: playerRoute?.session?.subtitleSrtFilePath
        return Triple(resolvedMovie, resolvedChapters, resolvedSrt)
    }

    fun startVoiceCapture(
        activeMovie: ActiveMovieContext? = null,
        chapters: List<MediaChapter> = emptyList(),
        srtPath: String? = null
    ) {
        val (resolvedMovie, resolvedChapters, resolvedSrt) = resolveLiveVoiceContext(activeMovie, chapters, srtPath)
        lastVoiceMovieContext = resolvedMovie
        if (resolvedMovie == null) {
            activePlayerChapters = emptyList()
        } else if (resolvedChapters.isNotEmpty()) {
            activePlayerChapters = resolvedChapters
        }
        if (resolvedSrt != null) activePlayerSrtPath = resolvedSrt

        voiceCaptureJob?.cancel()

        val hasOpenAiKey = keyStore.getCredentials().hasOpenAiKey
        if (!hasOpenAiKey || preferSystemSpeechRecognizer) {
            launchHeadlessSpeechFallback()
            return
        }

        voiceController.startListening()
        _voiceAmplitude.value = 0.1f

        voiceCaptureJob = scope.launch {
            val captureResult = voiceAudioCapture.capture { rms ->
                val normalized = ((rms / 4500.0).toFloat()).coerceIn(0.08f, 1f)
                _voiceAmplitude.value = normalized
            }
            _voiceAmplitude.value = 0f

            when (captureResult) {
                is VoiceAudioCapture.CaptureResult.AudioWav -> {
                    val transcript = runCatching {
                        openAiClient.transcribeAudio(captureResult.wavBytes)
                    }.getOrElse { err ->
                        showToast(err.message ?: "Voice transcription failed")
                        voiceController.reset()
                        return@launch
                    }
                    if (tryExecuteLocalVoiceCommand(transcript)) {
                        return@launch
                    }
                    processVoiceTranscript(transcript, resolvedMovie)
                }
                is VoiceAudioCapture.CaptureResult.FallbackToSpeechRecognizer -> {
                    preferSystemSpeechRecognizer = true
                    launchHeadlessSpeechFallback()
                }
                is VoiceAudioCapture.CaptureResult.Failed -> {
                    showToast(captureResult.message)
                    voiceController.reset()
                }
            }
        }
    }

    fun prepareAndLaunchSystemVoice(
        activeMovie: ActiveMovieContext? = null,
        chapters: List<MediaChapter> = emptyList(),
        srtPath: String? = null
    ) {
        // Always try OpenAI Audio (gpt-4o-mini-transcribe) first; automatically falls back to
        // headless Android SpeechRecognizer if the BLE remote mic delivers zero AudioRecord frames.
        startVoiceCapture(activeMovie = activeMovie, chapters = chapters, srtPath = srtPath)
    }

    private fun launchHeadlessSpeechFallback() {
        // Headless Android SpeechRecognizer fallback with generous 3s silence patience so our
        // Minimal Glass VoiceOverlay stays clean (zero white Google Katniss box).
        scope.launch(Dispatchers.Main.immediate) {
            destroyAndroidSpeechRecognizer()
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                _speechFallbackNonce.update { it + 1 }
                return@launch
            }
            val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
            if (recognizer == null) {
                _speechFallbackNonce.update { it + 1 }
                return@launch
            }
            androidSpeechRecognizer = recognizer
            voiceController.startListening()
            _voiceAmplitude.value = 0.15f
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _voiceAmplitude.value = 0.25f
                }
                override fun onBeginningOfSpeech() {
                    _voiceAmplitude.value = 0.45f
                }
                override fun onRmsChanged(rmsdB: Float) {
                    _voiceAmplitude.value = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
                }
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    _voiceAmplitude.value = 0f
                }
                override fun onError(error: Int) {
                    destroyAndroidSpeechRecognizer()
                    _voiceAmplitude.value = 0f
                    if (error != SpeechRecognizer.ERROR_CLIENT) {
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't hear anything — click Ask and speak into your remote."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow microphone permission in Settings to use Voice."
                            else -> "Voice mic couldn't listen (code $error) — try again."
                        }
                        showToast(msg)
                    }
                    voiceController.reset()
                }
                override fun onResults(results: Bundle?) {
                    val transcript = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    destroyAndroidSpeechRecognizer()
                    _voiceAmplitude.value = 0f
                    if (transcript.isNotBlank()) {
                        handleFallbackSpeechTranscript(transcript)
                    } else {
                        showToast("Didn't catch that — try speaking again.")
                        voiceController.reset()
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2_200L)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }
            runCatching { recognizer.startListening(intent) }.onFailure {
                destroyAndroidSpeechRecognizer()
                _voiceAmplitude.value = 0f
                voiceController.reset()
                _speechFallbackNonce.update { it + 1 }
            }
        }
    }

    private fun destroyAndroidSpeechRecognizer() {
        val current = androidSpeechRecognizer
        androidSpeechRecognizer = null
        if (current != null) {
            runCatching { current.cancel() }
            runCatching { current.destroy() }
        }
    }

    fun retryVoiceCapture() {
        val isAndroidTv = appContext.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        if (isAndroidTv) {
            prepareAndLaunchSystemVoice(
                activeMovie = lastVoiceMovieContext,
                chapters = activePlayerChapters,
                srtPath = activePlayerSrtPath
            )
            return
        }
        startVoiceCapture(
            activeMovie = lastVoiceMovieContext,
            chapters = activePlayerChapters,
            srtPath = activePlayerSrtPath
        )
    }

    fun stopVoiceCapture() {
        voiceAudioCapture.stop()
        scope.launch(Dispatchers.Main.immediate) {
            runCatching { androidSpeechRecognizer?.stopListening() }
        }
    }

    fun handleFallbackSpeechTranscript(
        transcript: String,
        activeMovie: ActiveMovieContext? = null,
        chapters: List<MediaChapter> = emptyList()
    ) {
        val (resolvedMovie, resolvedChapters, resolvedSrt) = resolveLiveVoiceContext(
            activeMovie ?: lastVoiceMovieContext,
            chapters,
            activePlayerSrtPath
        )
        if (resolvedChapters.isNotEmpty()) activePlayerChapters = resolvedChapters
        if (resolvedSrt != null) activePlayerSrtPath = resolvedSrt
        if (tryExecuteLocalVoiceCommand(transcript)) {
            return
        }
        if (!keyStore.getCredentials().hasOpenAiKey) {
            voiceController.reset()
            return
        }
        scope.launch {
            processVoiceTranscript(transcript, resolvedMovie)
        }
    }

    private fun tryExecuteLocalVoiceCommand(transcript: String): Boolean {
        val cmd = LocalVoiceCommandParser.parse(
            transcript = transcript,
            isInPlayer = livePlayerBridge != null,
            hasOpenAiKey = keyStore.getCredentials().hasOpenAiKey
        ) ?: return false

        voiceController.reset()
        when (cmd) {
            LocalVoiceCommand.Pause -> {
                livePlayerBridge?.let { bridge ->
                    if (!bridge.isPaused()) bridge.togglePause()
                    showToast("Paused")
                }
            }
            LocalVoiceCommand.Resume -> {
                livePlayerBridge?.let { bridge ->
                    if (bridge.isPaused()) bridge.togglePause()
                    showToast("Resumed")
                }
            }
            is LocalVoiceCommand.SeekRelative -> {
                livePlayerBridge?.let { bridge ->
                    bridge.seekRelativeMs(cmd.deltaSec * 1000L)
                    if (bridge.isPaused()) bridge.togglePause()
                    val label = if (cmd.deltaSec >= 0) {
                        "Skipped +${cmd.deltaSec}s"
                    } else {
                        "Rewound ${-cmd.deltaSec}s"
                    }
                    showToast(label)
                }
            }
            is LocalVoiceCommand.SetSubtitles -> {
                livePlayerBridge?.let { bridge ->
                    bridge.setSubtitlesEnabled(cmd.enabled)
                    if (bridge.isPaused()) bridge.togglePause()
                }
                showToast(if (cmd.enabled) "Subtitles ON" else "Subtitles OFF")
            }
            LocalVoiceCommand.WhatDidTheySay -> {
                val bridge = livePlayerBridge
                if (bridge != null) {
                    bridge.triggerWhatDidTheySay()
                    if (bridge.isPaused()) bridge.togglePause()
                    showToast("Rewinding 10s with subtitles")
                } else if (_currentRoute.value is HubRoute.Player) {
                    _whatDidTheySayNonce.update { it + 1 }
                    showToast("Rewinding 10s with subtitles")
                }
            }
            is LocalVoiceCommand.SetNightMode -> {
                livePlayerBridge?.let { bridge ->
                    if (bridge.isNightMode() != cmd.enabled) bridge.toggleNightMode()
                    if (bridge.isPaused()) bridge.togglePause()
                    showToast(if (cmd.enabled) "Night Mode ON" else "Night Mode OFF")
                }
            }
            LocalVoiceCommand.OpenHome -> {
                navigateTo(HubRoute.Home)
                showToast("Home")
            }
            LocalVoiceCommand.OpenLibrary -> {
                navigateTo(HubRoute.Library)
                showToast("Library")
            }
            LocalVoiceCommand.OpenSettings -> {
                navigateTo(HubRoute.Settings)
                showToast("Settings")
            }
            LocalVoiceCommand.OpenSearch -> {
                navigateTo(HubRoute.Search)
                showToast("Search")
            }
            is LocalVoiceCommand.SearchQuery -> {
                _activeBrowseHeading.value = null
                navigateTo(HubRoute.Search)
                submitSearch(cmd.query)
                showToast("Searching \"${cmd.query}\"")
            }
            is LocalVoiceCommand.PlayTitle -> {
                _activeBrowseHeading.value = null
                navigateTo(HubRoute.Search)
                executeVoicePlayTitle(cmd.query)
            }
        }
        return true
    }

    private fun executeVoicePlayTitle(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        searchJob?.cancel()
        _searchState.update {
            it.copy(query = trimmed, activeChip = null, isSearching = true, errorMessage = null)
        }
        showToast("Finding \"$trimmed\"...")
        searchJob = scope.launch {
            try {
                val results = tmdbClient.searchMulti(trimmed, kidsMode = _activeProfile.value.isKids)
                _searchState.update { it.copy(results = results, isSearching = false) }
                val normQuery = normalizeTitleForCloudMatch(trimmed)
                val clearTopMatch = when {
                    results.isEmpty() -> null
                    results.size == 1 -> results.first()
                    else -> results.firstOrNull { normalizeTitleForCloudMatch(it.title) == normQuery }
                        ?: results.firstOrNull()?.takeIf {
                            normalizeTitleForCloudMatch(it.title).startsWith(normQuery)
                        }
                }
                if (clearTopMatch != null) {
                    showToast("Playing ${clearTopMatch.title}")
                    smartPlay(clearTopMatch)
                } else if (results.isNotEmpty()) {
                    showToast("Showing results for \"$trimmed\"")
                } else {
                    showToast("No results for \"$trimmed\"")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _searchState.update {
                    it.copy(isSearching = false, errorMessage = e.message ?: "Search failed")
                }
            }
        }
    }

    fun dismissVoice() {
        voiceAudioCapture.stop()
        voiceCaptureJob?.cancel()
        scope.launch(Dispatchers.Main.immediate) { destroyAndroidSpeechRecognizer() }
        _voiceAmplitude.value = 0f
        voiceController.reset()
    }

    fun selectDisambiguationCandidate(index: Int) {
        val next = voiceController.selectCandidate(index)
        handleVoiceResolution(next)
    }

    fun selectSceneCandidate(candidate: SceneCandidate) {
        _pendingSceneSeekSec.value = candidate.timestampSec
        voiceController.reset()
    }

    fun consumePendingSceneSeek() {
        _pendingSceneSeekSec.value = null
    }

    fun triggerPendingSceneJumpIfNeeded(
        session: HubPlaybackSession,
        durationSec: Double,
        chapters: List<MediaChapter>
    ) {
        val query = session.pendingSceneQuery?.takeIf { it.isNotBlank() } ?: return
        val meta = session.meta ?: return
        activePlayerChapters = chapters
        activePlayerSrtPath = session.subtitleSrtFilePath
        scope.launch {
            val candidates = voiceDelegate.resolveSceneInActiveMovie(
                sceneQuery = query,
                activeMovie = ActiveMovieContext(
                    title = meta.title,
                    year = meta.year,
                    tmdbId = meta.tmdbId,
                    durationSec = durationSec,
                    mediaType = if (meta.isTv) MediaKind.TV else MediaKind.MOVIE,
                    season = session.season,
                    episode = session.episode
                )
            )
            val best = selectBestSceneCandidate(candidates)
            if (best != null) {
                _pendingSceneSeekSec.value = best.timestampSec
                showToast("Jumped to: ${best.label}")
            }
        }
    }

    private suspend fun processVoiceTranscript(
        transcript: String,
        activeMovie: ActiveMovieContext?
    ) {
        val nextState = voiceController.handleTranscript(transcript, activeMovie)
        handleVoiceResolution(nextState)
    }

    private fun handleVoiceResolution(state: VoiceSessionState) {
        when (state) {
            is VoiceSessionState.ResolvedPlay -> {
                val c = state.candidate
                val meta = MediaItemMeta(
                    tmdbId = c.tmdbId,
                    mediaType = if (c.mediaType == MediaKind.TV) "tv" else "movie",
                    title = c.title,
                    year = c.year,
                    overview = c.overview,
                    posterPath = c.posterUrl
                )
                voiceController.reset()
                smartPlay(
                    meta = meta,
                    pendingSceneQuery = state.sceneQuery,
                    forceInstant = !state.sceneQuery.isNullOrBlank()
                )
            }
            is VoiceSessionState.ResolvedRecommendations -> {
                val items = state.results.map { it.toMediaItemMeta() }
                voiceController.reset()
                navigateTo(
                    HubRoute.PosterGrid(
                        title = "Similar to ${state.referenceTitle}",
                        subtitle = buildFilterSummary(state.filters),
                        items = items,
                        referenceTitle = state.referenceTitle
                    )
                )
            }
            is VoiceSessionState.ResolvedCuratedList -> {
                val inCloud = lastCuratedInCloudKeys
                voiceController.reset()
                val cloudCount = state.items.count { "${it.mediaType}:${it.tmdbId}" in inCloud }
                val sub = buildString {
                    append("${state.items.size} titles")
                    if (cloudCount > 0) append(" · $cloudCount in RD Cloud")
                    if (state.onlyInCloud && cloudCount == 0) append(" · None in RD Cloud (showing all)")
                }
                navigateTo(
                    HubRoute.PosterGrid(
                        title = state.heading,
                        subtitle = sub,
                        items = state.items,
                        inCloudKeys = inCloud
                    )
                )
            }
            is VoiceSessionState.ResolvedDiscovery -> {
                val items = state.results.map { it.toMediaItemMeta() }
                val provider = StreamingProvider.fromName(state.providerName)
                voiceController.reset()
                navigateTo(
                    HubRoute.PosterGrid(
                        title = "${provider?.displayName ?: state.providerName} Picks",
                        subtitle = listOfNotNull(
                            state.genre,
                            state.minYear?.let { "$it+" },
                            state.maxYear?.let { "≤$it" },
                            state.originalLanguage?.uppercase(),
                            state.maxRuntimeMin?.let { "Under ${it}m" }
                        ).joinToString(" · ").ifBlank { "Press OK for instant Smart Play" },
                        items = items,
                        providerFilter = provider
                    )
                )
            }
            is VoiceSessionState.ResolvedSceneJump -> {
                val top = state.candidates.firstOrNull()
                if (state.candidates.size == 1 && top != null && top.confidence >= 0.80) {
                    _pendingSceneSeekSec.value = top.timestampSec
                    showToast("Jumping to ${top.label} (${formatSecondsClock(top.timestampSec)})")
                    voiceController.reset()
                }
            }
            is VoiceSessionState.ResolvedRecap -> {
                // Rendered directly in VoiceOverlay as a 3-bullet spoiler-free glass card.
            }
            is VoiceSessionState.ResolvedMovieAnswer -> {
                // Rendered directly in VoiceOverlay as a Zero-Spoiler Answer Card.
            }
            else -> Unit
        }
    }

    private fun buildFilterSummary(filters: RecommendationFilters): String =
        listOfNotNull(
            filters.genre,
            filters.minYear?.let { "$it+" },
            filters.maxYear?.let { "≤$it" },
            filters.originalLanguage?.uppercase(),
            filters.maxRuntimeMin?.let { "Under ${it}m" },
            filters.providerName
        ).joinToString(" · ").ifBlank { "Ask a follow-up to filter · Press OK to Smart Play" }

    fun onAppBackground() {
        dismissVoice()
        stopLanConfigServer()
    }

    fun close() {
        cloudOrderPollJob?.cancel()
        homeRefreshJob?.cancel()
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
        personCreditsJob?.cancel()
        collectionJob?.cancel()
        radarCheckJob?.cancel()
        newEpisodeCheckJob?.cancel()
        rdAccountJob?.cancel()
        addonHealthJob?.cancel()
        updateCheckJob?.cancel()
        updateDownloadJob?.cancel()
        resolveJob?.cancel()
        stopLanConfigServer()
        destroyAndroidSpeechRecognizer()
        watchPartyClient.stop()
        voiceAudioCapture.stop()
        scope.cancel()
    }

    // --- Mapping & Cache JSON Helpers ---

    private fun rankedSourceId(ranked: RankedStream): String =
        "${ranked.stream.infoHash}:${ranked.stream.fileIdx ?: -1}:${ranked.stream.source}"

    private fun RankedStream.toSwitchableSource(tvSupportsDv: Boolean): SwitchableSource {
        val s = stream
        if (s.source == LOCAL_CACHE_SOURCE_LABEL) {
            return SwitchableSource(
                id = rankedSourceId(this),
                label = LOCAL_CACHE_SOURCE_LABEL,
                qualityBadge = "LAN",
                sizeBadge = "",
                audioBadge = ""
            )
        }
        val (headline, secondary) = StreamRanker.formatStreamHeadline(this, tvSupportsDv)
        val quality = listOfNotNull(
            s.resolution?.uppercase(),
            s.hdrTag?.takeIf { it.isNotBlank() }
        ).joinToString(" ").ifBlank { badges.firstOrNull() ?: "HD" }
        return SwitchableSource(
            id = rankedSourceId(this),
            label = headline.ifBlank { secondary.ifBlank { s.title.replace("\n", " · ") } },
            qualityBadge = quality,
            sizeBadge = formatFileSize(s.sizeBytes),
            audioBadge = s.audioTag.orEmpty()
        )
    }

    private fun MediaItemMeta.toVoiceCandidate(popularityRank: Double): VoiceMediaCandidate =
        VoiceMediaCandidate(
            tmdbId = tmdbId,
            title = title,
            year = year,
            mediaType = if (isTv) MediaKind.TV else MediaKind.MOVIE,
            isAnimated = genres.any { it.equals("Animation", ignoreCase = true) },
            posterUrl = posterUrl("w342"),
            overview = overview,
            popularity = (rating * 10.0) + popularityRank,
            voteCount = if (rating > 0.0) 100 else 10,
            subtitle = listOfNotNull(year?.toString(), if (isTv) "TV Series" else "Movie").joinToString(" · ")
        )

    private fun VoiceMediaCandidate.toMediaItemMeta(): MediaItemMeta =
        MediaItemMeta(
            tmdbId = tmdbId,
            mediaType = if (mediaType == MediaKind.TV) "tv" else "movie",
            title = title,
            year = year,
            overview = overview,
            posterPath = posterUrl
        )

    private fun encodeHomeCacheJson(snapshot: HomeCacheSnapshot): String {
        val root = JSONObject()
        root.put("cachedAtMs", snapshot.cachedAtMs)
        root.put("movies", encodeMediaList(snapshot.movies))
        root.put("shows", encodeMediaList(snapshot.shows))
        return root.toString()
    }

    private fun decodeHomeCacheJson(raw: String): HomeCacheSnapshot? {
        val root = JSONObject(raw)
        val movies = decodeMediaList(root.optJSONArray("movies"))
        val shows = decodeMediaList(root.optJSONArray("shows"))
        return HomeCacheSnapshot(
            movies = movies,
            shows = shows,
            cachedAtMs = root.optLong("cachedAtMs", 0L)
        )
    }

    private fun encodeMediaList(items: List<MediaItemMeta>): JSONArray {
        val arr = JSONArray()
        items.take(24).forEach { item ->
            arr.put(
                JSONObject()
                    .put("tmdbId", item.tmdbId)
                    .put("mediaType", item.mediaType)
                    .put("title", item.title)
                    .put("year", item.year ?: JSONObject.NULL)
                    .put("overview", item.overview)
                    .put("rating", item.rating)
                    .put("runtimeMin", item.runtimeMin ?: JSONObject.NULL)
                    .put("posterPath", item.posterPath ?: JSONObject.NULL)
                    .put("backdropPath", item.backdropPath ?: JSONObject.NULL)
            )
        }
        return arr
    }

    private fun decodeMediaList(arr: JSONArray?): List<MediaItemMeta> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    MediaItemMeta(
                        tmdbId = obj.optInt("tmdbId"),
                        mediaType = obj.optString("mediaType", "movie"),
                        title = obj.optString("title", ""),
                        year = if (obj.isNull("year")) null else obj.optInt("year"),
                        overview = obj.optString("overview", ""),
                        rating = obj.optDouble("rating", 0.0),
                        runtimeMin = if (obj.isNull("runtimeMin")) null else obj.optInt("runtimeMin"),
                        posterPath = obj.optString("posterPath").takeIf { it.isNotBlank() && it != "null" },
                        backdropPath = obj.optString("backdropPath").takeIf { it.isNotBlank() && it != "null" }
                    )
                )
            }
        }
    }

    companion object {
        private const val RADAR_CHECK_THROTTLE_MS = 6L * 60L * 60L * 1000L // 6 hours per item
        private const val NEW_EPISODE_CHECK_THROTTLE_MS = 30L * 60L * 1000L // 30 min cooldown
        private const val MAX_NEW_EPISODE_CHECKS_PER_REFRESH = 6
        private const val WARMED_SUBTITLE_TTL_MS = 5L * 60L * 1000L // 5 minutes
        private const val WARMED_STREAM_TTL_MS = 4L * 60L * 1000L // 4 minutes
        private const val PLAY_FOCUS_DWELL_MS = 800L
        private const val HOME_CACHE_LOOKUP_TIMEOUT_MS = 1_500L
        private const val LOCAL_CACHE_SOURCE_LABEL = "Local Cache"
    }
}

private val NATURAL_LANGUAGE_PATTERNS: List<Regex> = listOf(
    Regex("^(show me|find me|give me|recommend|suggest|catch me up|explain|jump to|skip to)\\b"),
    Regex("^play\\b.+\\b(and jump|and go|and skip|scene|from|with)\\b"),
    Regex("\\b(all the|parts of|along with|movies like|shows like|films like|similar to|in my cloud|catch me up)\\b"),
    Regex("\\bwhat\\b.+\\bdo i have\\b"),
    Regex("\\bbest\\b.+\\b(from|minute|min|under|movies|shows|thrillers|comedies|sci-fi|action|horror|drama)\\b")
)

/**
 * Returns `true` when [HubViewModel.smartPlay] should immediately auto-play the #1 Best stream
 * rather than opening the source picker. Any request with a non-blank [pendingSceneQuery] or
 * [forceInstant] always bypasses `alwaysChooseSource` for hands-free playback.
 */
fun shouldAutoChooseBestStream(
    alwaysChooseSource: Boolean,
    forceInstant: Boolean,
    pendingSceneQuery: String?
): Boolean {
    if (forceInstant) return true
    if (!pendingSceneQuery.isNullOrBlank()) return true
    return !alwaysChooseSource
}

/**
 * Deterministically selects the #1 highest-confidence [SceneCandidate] for hands-free auto-jump.
 *
 * Tie-breaking order when confidence scores are equal:
 * 1. Grounded source priority: [SceneSource.CHAPTER] > [SceneSource.SUBTITLE] > [SceneSource.ESTIMATE].
 * 2. Earlier timestamp (`timestampSec` ascending) for deterministic landing.
 */
fun selectBestSceneCandidate(candidates: List<SceneCandidate>): SceneCandidate? {
    if (candidates.isEmpty()) return null
    return candidates.minWithOrNull(
        compareByDescending<SceneCandidate> { it.confidence }
            .thenBy { sceneSourcePriority(it.source) }
            .thenBy { it.timestampSec }
    )
}

private fun sceneSourcePriority(source: SceneSource): Int = when (source) {
    SceneSource.CHAPTER -> 0
    SceneSource.SUBTITLE -> 1
    SceneSource.ESTIMATE -> 2
}

/**
 * Pure-Kotlin classifier that distinguishes natural-language AI requests
 * (e.g. "show me the hobbit movies along with lord of the rings", "all the parts of dune",
 * "movies like interstellar") from short literal title lookups ("Interstellar", "Dune Part Two").
 */
fun isNaturalLanguageVoiceQuery(query: String): Boolean {
    val normalized = query.trim().lowercase().replace(Regex("\\s+"), " ")
    if (normalized.isEmpty()) return false
    if (NATURAL_LANGUAGE_PATTERNS.any { it.containsMatchIn(normalized) }) return true
    val words = normalized.split(' ')
    return words.size >= 5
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
