package com.glassplayer.tv.hub.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.TvProfile
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.data.matchMediaItemsInCloud
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import com.glassplayer.tv.hub.voice.VoiceSessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Returns true if [keyCode] is a dedicated TV remote voice/assistant key that never
 * collides with text-field typing (`KEYCODE_VOICE_ASSIST`, `KEYCODE_ASSIST`, `KEYCODE_BOOKMARK`,
 * Google TV Streamer Star/Favorite `KEYCODE_MACRO_1`).
 */
fun isDedicatedVoiceHardwareKeyCode(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_VOICE_ASSIST,
    KeyEvent.KEYCODE_ASSIST,
    KeyEvent.KEYCODE_BOOKMARK,
    KeyEvent.KEYCODE_MACRO_1,
    KeyEvent.KEYCODE_MACRO_2,
    KeyEvent.KEYCODE_MACRO_3,
    KeyEvent.KEYCODE_MACRO_4,
    KeyEvent.KEYCODE_SEARCH -> true
    else -> false
}

/**
 * Pure-Kotlin helper identifying TV remote buttons that invoke GlassPlayer Voice AI:
 * Star / Favorite (`KEYCODE_MACRO_1` on Google TV Streamer, `KEYCODE_STAR`, `KEYCODE_BOOKMARK`),
 * Voice Assist (`KEYCODE_VOICE_ASSIST`, `KEYCODE_ASSIST`), Search (`KEYCODE_SEARCH`), Menu, Info, and Guide.
 */
fun isVoiceShortcutKeyCode(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_SEARCH,
    KeyEvent.KEYCODE_STAR,
    KeyEvent.KEYCODE_MACRO_1,
    KeyEvent.KEYCODE_MACRO_2,
    KeyEvent.KEYCODE_MACRO_3,
    KeyEvent.KEYCODE_MACRO_4,
    KeyEvent.KEYCODE_VOICE_ASSIST,
    KeyEvent.KEYCODE_ASSIST,
    KeyEvent.KEYCODE_BOOKMARK,
    KeyEvent.KEYCODE_MENU,
    KeyEvent.KEYCODE_INFO,
    KeyEvent.KEYCODE_GUIDE -> true
    else -> false
}

fun isVoiceShortcutKey(key: Key): Boolean = isVoiceShortcutKeyCode(key.nativeKeyCode)

/**
 * Determines whether a hardware key press should invoke Voice, ensuring keys that can
 * occur while typing in a text field (e.g. `KEYCODE_STAR` or `KEYCODE_SEARCH`) are never
 * hijacked when text input is active.
 */
fun shouldHandleVoiceShortcutKey(
    keyCode: Int,
    isTextInputActive: Boolean
): Boolean {
    if (!isVoiceShortcutKeyCode(keyCode)) return false
    if (isDedicatedVoiceHardwareKeyCode(keyCode)) return true
    return !isTextInputActive
}

private fun isTextInputActiveForRoute(
    route: HubRoute,
    context: Context,
    view: View
): Boolean {
    if (route != HubRoute.Search && route != HubRoute.Profiles) return false
    val imeVisible = ViewCompat.getRootWindowInsets(view)
        ?.isVisible(WindowInsetsCompat.Type.ime()) == true
    if (imeVisible) return true
    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
    if (imm?.isAcceptingText == true) return true
    return false
}

private fun routeSpokenTranscript(
    viewModel: HubViewModel,
    transcript: String,
    activeMovie: ActiveMovieContext?,
    chapters: List<MediaChapter>
) {
    val clean = transcript.trim()
    if (clean.isEmpty()) {
        viewModel.dismissVoice()
        return
    }
    if (viewModel.currentRoute.value == HubRoute.Search) {
        val parsedPerson = TmdbClient.parsePersonQuery(clean)
        val query = if (parsedPerson.isExplicitPersonIntent) {
            clean
        } else {
            LocalVoiceCommandParser.extractSearchQuery(clean).ifEmpty { clean }
        }
        viewModel.dismissVoice()
        viewModel.submitSearch(query)
        val toastLabel = if (parsedPerson.isExplicitPersonIntent) {
            listOfNotNull(parsedPerson.personName, parsedPerson.timeframeLabel).joinToString(" · ")
        } else {
            query
        }
        viewModel.showToast("Searching \"$toastLabel\"")
        return
    }
    // Instant local routing for explicit actor/director filmography + timeframe queries
    // (works with or without OpenAI key, e.g. "Show me Daniel Radcliffe movies in the last 4 years").
    val parsedPerson = TmdbClient.parsePersonQuery(clean)
    if (parsedPerson.isExplicitPersonIntent && viewModel.currentRoute.value !is HubRoute.Player) {
        viewModel.dismissVoice()
        viewModel.navigateTo(HubRoute.Search)
        viewModel.submitSearch(clean)
        val toastLabel = listOfNotNull(parsedPerson.personName, parsedPerson.timeframeLabel).joinToString(" · ")
        viewModel.showToast("Searching \"$toastLabel\"")
        return
    }
    if (!viewModel.openAiUsable()) {
        val isInPlayer = viewModel.currentRoute.value is HubRoute.Player
        val cmd = LocalVoiceCommandParser.parse(
            transcript = clean,
            isInPlayer = isInPlayer,
            hasOpenAiKey = false
        )
        if (cmd == null) {
            val query = LocalVoiceCommandParser.extractSearchQuery(clean).ifEmpty { clean }
            viewModel.dismissVoice()
            viewModel.navigateTo(HubRoute.Search)
            viewModel.submitSearch(query)
            viewModel.showToast("Searching \"$query\"")
            return
        }
    }
    viewModel.handleFallbackSpeechTranscript(
        transcript = clean,
        activeMovie = activeMovie,
        chapters = chapters
    )
}

/**
 * Stable transition key for non-Player Hub routes so `AnimatedContent` crossfades
 * between distinct screens (including Detail A -> Detail B) without re-triggering
 * a transition on in-place `PosterGrid` pagination updates.
 */
private fun hubRouteTransitionKey(route: HubRoute): Any = when (route) {
    HubRoute.Home -> "home"
    HubRoute.Library -> "library"
    HubRoute.Search -> "search"
    is HubRoute.Detail -> "detail_${route.meta.mediaType}_${route.meta.tmdbId}"
    is HubRoute.PosterGrid -> "poster_grid_${route.routeKey}"
    HubRoute.Cloud -> "cloud"
    HubRoute.Settings -> "settings"
    HubRoute.Profiles -> "profiles"
    is HubRoute.Player -> "player"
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
    val onUpNextVisible: () -> Unit = {},
    val onPlaybackNetworkError: (streamUrl: String, errorCode: Int, positionMs: Long) -> Unit = { _, _, _ -> }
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
    initialVoiceLaunch: Boolean = false,
    onConsumeVoiceLaunch: () -> Unit = {},
    voiceAliasLaunchAllowed: () -> Boolean = { true },
    onRegisterVoiceLauncher: ((() -> Unit)?) -> Unit = {},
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
    val view = LocalView.current
    // Only root-level navigation & theme/layout flows are collected here.
    // All per-route and high-frequency flows (voiceAmplitude, voiceState, toastMessage,
    // updateDownloadProgress, etc.) are isolated into leaf/route host composables below
    // so fast ticks never trigger root or Home recomposition storms.
    val route by viewModel.currentRoute.collectAsState()
    val settingsState by viewModel.settingsState.collectAsState()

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

    val speechFallbackLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val pending = pendingVoiceContext
        pendingVoiceContext = null
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val transcript = matches?.firstOrNull()?.trim().orEmpty()
            if (transcript.isNotBlank()) {
                routeSpokenTranscript(
                    viewModel = viewModel,
                    transcript = transcript,
                    activeMovie = pending?.first,
                    chapters = pending?.second.orEmpty()
                )
            } else {
                viewModel.dismissVoice()
            }
        } else {
            viewModel.dismissVoice()
        }
    }

    var requestMicPermissionForVoice: ((ActiveMovieContext?, List<MediaChapter>) -> Unit)? = null

    fun launchSystemSpeechRecognizer(
        activeMovie: ActiveMovieContext? = null,
        chapters: List<MediaChapter> = emptyList(),
        allowHeadlessFallback: Boolean = true
    ) {
        pendingVoiceContext = activeMovie to chapters
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a movie, show, or command...")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        val launched = runCatching {
            speechFallbackLauncher.launch(intent)
            true
        }.getOrDefault(false)
        if (!launched) {
            val activeSession = (viewModel.currentRoute.value as? HubRoute.Player)?.session
            val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (allowHeadlessFallback && SpeechRecognizer.isRecognitionAvailable(context)) {
                if (micGranted) {
                    pendingVoiceContext = null
                    viewModel.startVoiceCapture(
                        activeMovie = activeMovie,
                        chapters = chapters,
                        srtPath = activeSession?.subtitleSrtFilePath
                    )
                } else {
                    requestMicPermissionForVoice?.invoke(activeMovie, chapters)
                }
            } else {
                pendingVoiceContext = null
                viewModel.dismissVoice()
                viewModel.showToast("Voice recognition unavailable on this device")
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingVoiceContext
        pendingVoiceContext = null
        if (granted) {
            val activeSession = (viewModel.currentRoute.value as? HubRoute.Player)?.session
            viewModel.startVoiceCapture(
                activeMovie = pending?.first,
                chapters = pending?.second.orEmpty(),
                srtPath = activeSession?.subtitleSrtFilePath
            )
        } else {
            // Even when RECORD_AUDIO is denied, Google TV / Android's ACTION_RECOGNIZE_SPEECH
            // activity owns the remote mic and does not require RECORD_AUDIO in the calling app.
            launchSystemSpeechRecognizer(
                activeMovie = pending?.first,
                chapters = pending?.second.orEmpty(),
                allowHeadlessFallback = false
            )
        }
    }

    requestMicPermissionForVoice = { activeMovie, chapters ->
        pendingVoiceContext = activeMovie to chapters
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun launchVoice(activeMovie: ActiveMovieContext? = null, chapters: List<MediaChapter> = emptyList()) {
        viewModel.bingeGuard.onUserInput()
        // When an OpenAI API key is configured, capture raw 16 kHz PCM from the remote mic via
        // VoiceAudioCapture and transcribe with OpenAI (gpt-transcribe) for much higher
        // accent & movie-title accuracy. If the BLE remote ever fails to deliver audio frames,
        // startVoiceCapture automatically falls back to Google TV's ACTION_RECOGNIZE_SPEECH.
        if (viewModel.settingsState.value.credentials.hasOpenAiKey) {
            val activeSession = (viewModel.currentRoute.value as? HubRoute.Player)?.session
            val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (micGranted) {
                viewModel.startVoiceCapture(
                    activeMovie = activeMovie,
                    chapters = chapters,
                    srtPath = activeSession?.subtitleSrtFilePath
                )
            } else {
                requestMicPermissionForVoice?.invoke(activeMovie, chapters)
            }
            return
        }
        launchSystemSpeechRecognizer(
            activeMovie = activeMovie,
            chapters = chapters,
            allowHeadlessFallback = true
        )
    }

    val latestLaunchVoice by rememberUpdatedState(newValue = { launchVoice() })
    DisposableEffect(onRegisterVoiceLauncher) {
        onRegisterVoiceLauncher { latestLaunchVoice() }
        onDispose { onRegisterVoiceLauncher(null) }
    }

    LaunchedEffect(initialVoiceLaunch) {
        if (initialVoiceLaunch) {
            onConsumeVoiceLaunch()
            // Alias cold start: skip while the (PIN) profile picker is up or the app is not visible.
            if (voiceAliasLaunchAllowed()) latestLaunchVoice()
        }
    }

    // Pop Hub navigation stack on non-Player screens; VoiceOverlayHost's BackHandler is
    // composed after all screens so Back always dismisses VoiceOverlay first when visible.
    BackHandler(enabled = route != HubRoute.Home && route !is HubRoute.Player) {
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
                if (viewModel.voiceState.value == VoiceSessionState.Idle &&
                    route !is HubRoute.Player &&
                    keyEvent.type == KeyEventType.KeyDown &&
                    keyEvent.nativeKeyEvent.repeatCount == 0 &&
                    shouldHandleVoiceShortcutKey(
                        keyCode = keyEvent.nativeKeyEvent.keyCode,
                        isTextInputActive = isTextInputActiveForRoute(route, context, view)
                    )
                ) {
                    launchVoice()
                    return@onPreviewKeyEvent true
                }
                false
            }
    ) {
        val activePlayerRoute = route as? HubRoute.Player
        if (activePlayerRoute != null) {
            // Instant zero-delay switch straight into PlayerScreen (TheatricalLaunchOverlay
            // crossfades directly from the cached backdrop into Frame 1 with zero black flash).
            PlayerRouteHost(
                viewModel = viewModel,
                current = activePlayerRoute,
                preferredSubtitleLang = settingsState.credentials.preferredSubtitleLang,
                onLaunchVoice = ::launchVoice,
                renderPlayer = renderPlayer
            )
        } else {
            // Seamless "One Sheet of Glass" crossfade over shared activePalette.canvas
            AnimatedContent(
                targetState = route,
                transitionSpec = {
                    (fadeIn(tween(170)) togetherWith fadeOut(tween(130)))
                        .using(SizeTransform(clip = false))
                },
                contentKey = ::hubRouteTransitionKey,
                modifier = Modifier.fillMaxSize(),
                label = "hub_route_transition"
            ) { current ->
                when (current) {
                    HubRoute.Home -> {
                        HomeRouteHost(
                            viewModel = viewModel,
                            context = context,
                            homeListState = homeListState,
                            onLaunchVoice = { launchVoice() },
                            onToggleWatchlistMeta = ::toggleWatchlistMeta
                        )
                    }

                    HubRoute.Library -> {
                        LibraryRouteHost(
                            viewModel = viewModel,
                            onToggleWatchlistMeta = ::toggleWatchlistMeta
                        )
                    }

                    HubRoute.Search -> {
                        SearchRouteHost(
                            viewModel = viewModel,
                            searchGridState = searchGridState,
                            onLaunchVoice = { launchVoice() }
                        )
                    }

                    is HubRoute.Detail -> {
                        DetailRouteHost(
                            viewModel = viewModel,
                            current = current,
                            settingsState = settingsState,
                            detectedHdrMode = detectedHdrMode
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
                        CloudRouteHost(
                            viewModel = viewModel,
                            settingsState = settingsState
                        )
                    }

                    HubRoute.Settings -> {
                        SettingsRouteHost(
                            viewModel = viewModel,
                            context = context,
                            settingsState = settingsState,
                            detectedHdrMode = detectedHdrMode
                        )
                    }

                    HubRoute.Profiles -> {
                        ProfilesRouteHost(viewModel = viewModel)
                    }

                    is HubRoute.Player -> Unit
                }
            }
        }

        // Isolated leaf host for VoiceOverlay, voiceAmplitude (60Hz), voiceState, and speech fallback
        VoiceOverlayHost(
            viewModel = viewModel,
            onLaunchSystemSpeech = {
                launchSystemSpeechRecognizer(allowHeadlessFallback = false)
            }
        )

        // On-TV confirmation for LAN API-key export (hidden unless a phone requested keys)
        LanKeyExportBanner(
            viewModel = viewModel,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp)
        )

        // Isolated leaf host for Top-Center Glass Toast
        ToastOverlayHost(
            viewModel = viewModel,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 26.dp)
        )
    }
    }
}

@Composable
private fun HomeRouteHost(
    viewModel: HubViewModel,
    context: Context,
    homeListState: androidx.compose.foundation.lazy.LazyListState,
    onLaunchVoice: () -> Unit,
    onToggleWatchlistMeta: (MediaItemMeta) -> Unit
) {
    val homeState by viewModel.homeState.collectAsState()
    val watchlist by viewModel.watchlist.collectAsState()
    val radarItems by viewModel.radarItems.collectAsState()
    val newEpisodeBadges by viewModel.newEpisodeBadges.collectAsState()
    val surprisePick by viewModel.surprisePick.collectAsState()
    val activeProfile by viewModel.activeProfile.collectAsState()
    val rdAccountInfo by viewModel.rdAccountInfo.collectAsState()
    val availableUpdate by viewModel.availableUpdate.collectAsState()
    val updateDismissed by viewModel.updateDismissed.collectAsState()
    val tasteDnaTitle by viewModel.tasteDnaTitle.collectAsState()
    val tasteDnaItems by viewModel.tasteDnaItems.collectAsState()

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
        updateDownloadProgressFlow = viewModel.updateDownloadProgress,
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
        onVoiceClick = onLaunchVoice,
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
        onToggleWatchlist = onToggleWatchlistMeta,
        onRemoveContinueWatching = viewModel::removeFromContinueWatching,
        onMarkWatched = viewModel::markAsWatched,
        onRefresh = viewModel::refreshHome,
        onWarmHomeItem = { meta ->
            // Detail opens with its backdrop already in the image cache.
            prefetchBackdrop(context, meta.backdropUrl("w1280"))
            // Theatrical launch overlay renders this exact full-bleed key, so Play starts with a warm hit.
            prefetchBackdrop(context, meta.backdropUrl("w1280"), fullBleed = true)
            val cwEntry = viewModel.homeState.value.continueWatching.firstOrNull {
                it.tmdbId == meta.tmdbId && it.mediaType.equals(meta.mediaType, ignoreCase = true)
            }
            viewModel.warmDetailReadOnly(
                meta = meta,
                season = cwEntry?.season,
                episode = cwEntry?.episode
            )
        },
        onLoadMoreTrending = viewModel::loadMoreTrending,
        onLoadSpatialDeck = viewModel::loadSpatialDeck,
        onOpenSpatialDeckGrid = viewModel::openSpatialDeckGrid,
        onMoreLikeThis = viewModel::openMoreLikeThis,
        onSpatialNavStateChanged = viewModel::setSpatialNavigationState
    )
}

@Composable
private fun LibraryRouteHost(
    viewModel: HubViewModel,
    onToggleWatchlistMeta: (MediaItemMeta) -> Unit
) {
    val homeState by viewModel.homeState.collectAsState()
    val watchlist by viewModel.watchlist.collectAsState()
    val watchedKeys by viewModel.watchedKeys.collectAsState()
    val cloudState by viewModel.cloudState.collectAsState()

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

    HubLibraryScreen(
        watchlist = libraryWatchlist,
        continueWatching = libraryContinueWatching,
        inCloudKeys = libraryInCloudKeys,
        watchedKeys = watchedKeys,
        onOpenItem = { meta -> viewModel.navigateTo(HubRoute.Detail(meta)) },
        onPlayItem = { meta -> viewModel.smartPlay(meta) },
        onToggleWatchlist = onToggleWatchlistMeta,
        onRemoveContinueWatching = viewModel::removeFromContinueWatching,
        onMarkWatched = viewModel::markAsWatched,
        onBack = { viewModel.navigateBack() }
    )
}

@Composable
private fun SearchRouteHost(
    viewModel: HubViewModel,
    searchGridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    onLaunchVoice: () -> Unit
) {
    val searchState by viewModel.searchState.collectAsState()
    val activeBrowseHeading by viewModel.activeBrowseHeading.collectAsState()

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
        onVoiceClick = onLaunchVoice,
        onBrowseByGenre = viewModel::browseByGenre,
        onBrowseByProvider = viewModel::browseByProviderInSearch,
        onBrowseByVibe = viewModel::browseByVibeInSearch,
        onLoadMore = viewModel::loadMoreSearchResults,
        activeBrowseHeading = activeBrowseHeading
    )
}

@Composable
private fun DetailRouteHost(
    viewModel: HubViewModel,
    current: HubRoute.Detail,
    settingsState: HubSettingsUiState,
    detectedHdrMode: HdrMode
) {
    val detailState by viewModel.detailState.collectAsState()
    val measuredWifiMbps by viewModel.measuredWifiMbps.collectAsState()
    val collectionInfo by viewModel.collectionInfo.collectAsState()

    val resumeEntry by rememberResumeEntry(
        store = viewModel.watchProgressStore,
        meta = detailState.meta,
        episode = if (detailState.meta?.isTv == true) detailState.selectedEpisode else null,
        refreshKey = detailState.episodeProgressMap
    )
    val startOverScope = androidx.compose.runtime.rememberCoroutineScope()

    HubDetailScreen(
        state = detailState,
        resumeEntry = resumeEntry,
        onStartOver = {
            val m = detailState.meta ?: current.meta
            val ep = if (m.isTv) detailState.selectedEpisode else null
            startOverScope.launch {
                // Existing store API: drop this title's saved position so playback begins at 0:00.
                withContext(Dispatchers.IO) {
                    runCatching {
                        viewModel.watchProgressStore.removeEntry(
                            m.tmdbId, m.mediaType, ep?.seasonNumber, ep?.episodeNumber
                        )
                    }
                }
                viewModel.smartPlay(m, ep?.seasonNumber, ep?.episodeNumber, ep?.title)
            }
        },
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
        onRetryStreams = { viewModel.loadDetails(current.meta) },
        onOpenSettings = { viewModel.navigateTo(HubRoute.Settings) },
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

@Composable
private fun CloudRouteHost(
    viewModel: HubViewModel,
    settingsState: HubSettingsUiState
) {
    val cloudState by viewModel.cloudState.collectAsState()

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

@Composable
private fun SettingsRouteHost(
    viewModel: HubViewModel,
    context: Context,
    settingsState: HubSettingsUiState,
    detectedHdrMode: HdrMode
) {
    val profiles by viewModel.profiles.collectAsState()
    val activeProfile by viewModel.activeProfile.collectAsState()
    val rdAccountInfo by viewModel.rdAccountInfo.collectAsState()
    val addonHealth by viewModel.addonHealth.collectAsState()
    val isCheckingAddons by viewModel.isCheckingAddons.collectAsState()
    val availableUpdate by viewModel.availableUpdate.collectAsState()
    val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsState()
    val updateDownloadProgress by viewModel.updateDownloadProgress.collectAsState()
    val openAiKeyTestStatus by viewModel.openAiKeyTestStatus.collectAsState()
    val isTestingOpenAiKey by viewModel.isTestingOpenAiKey.collectAsState()
    val measuredWifiMbps by viewModel.measuredWifiMbps.collectAsState()
    val isTestingWifiSpeed by viewModel.isTestingWifiSpeed.collectAsState()
    val watchPartyState by viewModel.watchPartyState.collectAsState()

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
        onSyncTraktNow = viewModel::syncTraktNow,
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
        detectedHdrLabel = TvProfile.current(context).hdrLabel,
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
        onSetActiveProfilePin = { pin, currentPin ->
            viewModel.setProfilePin(activeProfile.id, pin, currentPin)
        },
        onVerifyActiveProfilePin = { pin -> viewModel.verifyProfilePin(activeProfile.id, pin) },
        activeProfilePinLockoutMs = { viewModel.pinLockoutRemainingMs(activeProfile.id) },
        onDeleteActiveProfile = { currentPin -> viewModel.deleteProfile(activeProfile.id, currentPin) },
        onRecheckAddons = viewModel::checkAddonsHealth,
        onCheckForUpdate = { viewModel.checkForAppUpdate(forceRefresh = true) },
        onInstallUpdate = { viewModel.downloadAndInstallUpdate(context) }
    )
}

@Composable
private fun ProfilesRouteHost(viewModel: HubViewModel) {
    val profiles by viewModel.profiles.collectAsState()
    val activeProfile by viewModel.activeProfile.collectAsState()

    HubProfileScreen(
        profiles = profiles,
        activeProfile = activeProfile,
        onSelectProfile = viewModel::switchProfile,
        onCreateProfile = { name, colorHex, isKids ->
            val created = viewModel.createProfile(name, colorHex, isKids)
            viewModel.switchProfile(created.id, null)
        },
        onClose = { viewModel.dismissProfilePickerOnLaunch() },
        continueRequiresPin = { viewModel.continueRequiresPin() },
        onUnlockActive = { pin -> viewModel.unlockActiveProfile(pin) },
        pinLockoutRemainingMs = { id -> viewModel.pinLockoutRemainingMs(id) }
    )
}

@Composable
private fun PlayerRouteHost(
    viewModel: HubViewModel,
    current: HubRoute.Player,
    preferredSubtitleLang: String,
    onLaunchVoice: (ActiveMovieContext?, List<MediaChapter>) -> Unit,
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
    val voiceOverlayVisible by remember(viewModel) {
        viewModel.voiceState
            .map { it != VoiceSessionState.Idle }
            .distinctUntilChanged()
    }.collectAsState(initial = viewModel.voiceState.value != VoiceSessionState.Idle)
    val pendingSceneSeekSec by viewModel.pendingSceneSeekSec.collectAsState()
    val externalSkipSegments by viewModel.externalSkipSegments.collectAsState()
    val onlineSubtitles by viewModel.onlineSubtitles.collectAsState()
    val isSearchingOnlineSubtitles by viewModel.isSearchingOnlineSubtitles.collectAsState()
    val whatDidTheySayNonce by viewModel.whatDidTheySayNonce.collectAsState()
    val isTranslatingSubtitles by viewModel.isTranslatingSubtitles.collectAsState()
    val aiChapters by viewModel.aiChapters.collectAsState()
    val isGeneratingAiChapters by viewModel.isGeneratingAiChapters.collectAsState()

    key(current.session.request.url, current.session.activeSourceId) {
        renderPlayer(
            current.session,
            voiceOverlayVisible,
            pendingSceneSeekSec,
            externalSkipSegments,
            onlineSubtitles,
            isSearchingOnlineSubtitles,
            viewModel::consumePendingSceneSeek,
            { activeMovie, chapters -> onLaunchVoice(activeMovie, chapters) },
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
                current.session.meta?.let { m ->
                    viewModel.saveShowTrackPreference(m.tmdbId, audioLang, subLang, subsOff, m.mediaType)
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
                preferredSubtitleLang = preferredSubtitleLang,
                onLivePlayerBridgeChanged = viewModel::setLivePlayerBridge,
                onSearchOnlineSubtitlesForLang = { langCode ->
                    viewModel.searchOnlineSubtitlesForActiveSession(langCode)
                },
                onUpNextVisible = {
                    viewModel.warmUpNextEpisodeStream(current.session)
                },
                onPlaybackNetworkError = { url, code, positionMs ->
                    viewModel.onPlaybackNetworkError(current.session.playbackId, url, code, positionMs)
                }
            ),
            { viewModel.navigateBack() }
        )
    }
}

/**
 * Isolated leaf composable for high-frequency voice state & mic amplitude updates
 * so 30-60Hz waveform ticks never recompose [GlassHubNavHost] or any active screen.
 */
@Composable
private fun VoiceOverlayHost(
    viewModel: HubViewModel,
    onLaunchSystemSpeech: () -> Unit
) {
    val voiceState by viewModel.voiceState.collectAsState()
    val voiceAmplitude by viewModel.voiceAmplitude.collectAsState()
    val speechFallbackNonce by viewModel.speechFallbackNonce.collectAsState()
    val latestOnLaunchSystemSpeech by rememberUpdatedState(onLaunchSystemSpeech)

    LaunchedEffect(speechFallbackNonce) {
        if (speechFallbackNonce > 0) {
            latestOnLaunchSystemSpeech()
        }
    }

    // VoiceOverlay BackHandler composed AFTER PlayerScreen so Back always dismisses VoiceOverlay first
    BackHandler(enabled = voiceState != VoiceSessionState.Idle) {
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
}

/**
 * Isolated leaf composable for transient glass toast messages so toast show/hide
 * never recomposes [GlassHubNavHost] or any active screen.
 */
@Composable
private fun ToastOverlayHost(
    viewModel: HubViewModel,
    modifier: Modifier = Modifier
) {
    val toastMessage by viewModel.toastMessage.collectAsState()

    AnimatedVisibility(
        visible = !toastMessage.isNullOrBlank(),
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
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
