package com.glassplayer.tv

import android.app.Activity
import android.app.PictureInPictureParams
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Rational
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.glassplayer.tv.hub.data.FamilySkipEngine
import com.glassplayer.tv.hub.data.FamilySkipRange
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.NowPlayingSnapshot
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.data.SkipAction
import com.glassplayer.tv.hub.data.SkipCategory
import com.glassplayer.tv.hub.data.StreamRanker
import java.io.File
import com.glassplayer.tv.hub.ui.GlassHubNavHost
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.MediaKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private var activeEngine: PlayerEngine? = null
    private var activeHubViewModel: HubViewModel? = null
    private var activeHubProgressFlush: (() -> Unit)? = null
    private var pendingSourceSwitchHandoff: Pair<String, EngineHandoff>? = null
    private val pendingDeepLinkState = mutableStateOf<Pair<String, Int>?>(null)
    private var isInPipMode by mutableStateOf(false)
    private val prefs by lazy { PlayerPrefs(this) }

    // Adaptive Cinema Glass: tiny PixelCopy samples run off the main thread, only while chrome is visible
    private val samplerThread = HandlerThread("GlassMoodSampler").apply { start() }
    private val samplerHandler = Handler(samplerThread.looper)

    // Audio focus for MPV only (Media3 owns focus itself). Pause on loss, resume only after a transient loss.
    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var pausedForTransientLoss = false
    private val audioFocusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { change ->
                val engine = activeEngine?.takeUnless { it.handlesAudioFocus } ?: return@setOnAudioFocusChangeListener
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        pausedForTransientLoss = false
                        engine.setPaused(true)
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        pausedForTransientLoss = !engine.state.value.isPaused
                        engine.setPaused(true)
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        if (pausedForTransientLoss) engine.setPaused(false)
                        pausedForTransientLoss = false
                    }
                }
            }
            .build()
    }

    /** One engine lifetime. A new id means a new engine AND a new SurfaceView (no shared BufferQueue). */
    private data class EngineSession(val id: Int, val kind: String, val handoff: EngineHandoff)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()
        renderIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.dataString?.startsWith("glassplayer://voice", ignoreCase = true) == true) {
            activeHubViewModel?.prepareAndLaunchSystemVoice()
            return
        }
        val deepLink = parseGlassDeepLink(intent.dataString)
        if (deepLink != null && activeHubViewModel != null) {
            pendingDeepLinkState.value = deepLink
            return
        }
        pendingSourceSwitchHandoff = null
        activeEngine?.release()
        activeEngine = null
        renderIntent(intent)
    }

    private fun hideSystemUi() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun isBlockedInternalFileUri(rawUri: String?): Boolean {
        if (rawUri.isNullOrBlank()) return false
        val parsed = runCatching { Uri.parse(rawUri.trim()) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase()
        if (scheme != null && scheme != "file") return false
        val path = parsed.path?.takeIf { it.isNotBlank() } ?: return false
        val dataDirPath = runCatching {
            java.io.File(applicationInfo.dataDir).canonicalPath
        }.getOrNull() ?: return true
        val targetPath = runCatching {
            java.io.File(path).canonicalPath
        }.getOrNull() ?: return true
        return targetPath == dataDirPath || targetPath.startsWith(dataDirPath + java.io.File.separator)
    }

    private fun renderIntent(intent: Intent?) {
        val isVoiceDeepLink = intent?.dataString?.startsWith("glassplayer://voice", ignoreCase = true) == true
        val deepLink = parseGlassDeepLink(intent?.dataString)
        if (deepLink != null) {
            pendingDeepLinkState.value = deepLink
        }
        val rawMediaUrl = if (deepLink == null && !isVoiceDeepLink) intent?.data?.toString().orEmpty() else ""
        val mediaUrl = if (isBlockedInternalFileUri(rawMediaUrl)) {
            android.util.Log.w("GlassPlayerIntent", "Blocked internal file URI in ACTION_VIEW")
            ""
        } else {
            rawMediaUrl
        }

        android.util.Log.i("GlassPlayerIntent", "Extra keys: ${intent?.extras?.keySet().orEmpty()}")

        val title = listOf(
            intent?.getStringExtra("title"),
            intent?.getStringExtra(Intent.EXTRA_TITLE),
            intent?.getStringExtra("name"),
            intent?.getStringExtra("filename"),
            intent?.getStringExtra("video_title"),
            intent?.getStringExtra("org.videolan.vlc.title")
        ).map { cleanTitle(it) }.firstOrNull { it.isNotBlank() }.orEmpty()

        @Suppress("DEPRECATION")
        val startPosMs = (intent?.extras?.get("position") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

        val subs = mutableListOf<String>()
        intent?.getStringExtra("subtitles_location")?.let { subs.add(it) }
        intent?.getStringArrayExtra("subs")?.let { subs.addAll(it) }
        @Suppress("DEPRECATION")
        intent?.getParcelableArrayExtra("subs")?.forEach { item ->
            if (item is Uri) subs.add(item.toString())
        }
        val safeSubs = subs.distinct().filterNot { isBlockedInternalFileUri(it) }
        val mimeType = intent?.type

        val launchKey = Any()
        setContent {
            key(launchKey) {
                if (mediaUrl.isNotBlank()) {
                    // External Player Mode (Stremio, Kodi, File Managers via ACTION_VIEW) — 100% intact
                    val request = remember(mediaUrl) {
                        MediaRequest(mediaUrl, title, mimeType, safeSubs)
                    }
                    val extBridgeRef = remember(mediaUrl) {
                        java.util.concurrent.atomic.AtomicReference<LivePlayerBridge?>(null)
                    }
                    DisposableEffect(mediaUrl) {
                        val existingHub = activeHubViewModel
                        val server = if (existingHub == null) {
                            runCatching {
                                LanConfigServer(
                                    keyStore = SecureKeyStore(applicationContext),
                                    requireSessionToken = true,
                                    nowPlayingProvider = {
                                        val b = extBridgeRef.get() ?: return@LanConfigServer null
                                        NowPlayingSnapshot(
                                            title = b.getTitle().ifBlank { title.ifBlank { "Playing" } },
                                            subtitle = "External Stream",
                                            positionMs = b.getPositionMs().coerceAtLeast(0L),
                                            durationMs = b.getDurationMs().coerceAtLeast(0L),
                                            isPaused = b.isPaused(),
                                            nightMode = b.isNightMode()
                                        )
                                    },
                                    onRemoteCommand = { cmd, value ->
                                        val b = extBridgeRef.get() ?: return@LanConfigServer Result.failure(
                                            IllegalStateException("Nothing is playing on TV")
                                        )
                                        when (cmd.lowercase()) {
                                            "play_pause" -> {
                                                withContext(Dispatchers.Main.immediate) { b.togglePause() }
                                                Result.success("Toggled playback")
                                            }
                                            "seek_rel" -> {
                                                val deltaSec = value?.toLongOrNull() ?: 0L
                                                withContext(Dispatchers.Main.immediate) { b.seekRelativeMs(deltaSec * 1000L) }
                                                Result.success("Seeked ${if (deltaSec >= 0) "+" else ""}${deltaSec}s")
                                            }
                                            "what_said" -> {
                                                withContext(Dispatchers.Main.immediate) { b.triggerWhatDidTheySay() }
                                                Result.success("Rewound 10s with subtitles")
                                            }
                                            "night_mode" -> {
                                                withContext(Dispatchers.Main.immediate) { b.toggleNightMode() }
                                                Result.success("Toggled Night Mode")
                                            }
                                            else -> Result.failure(IllegalArgumentException("Unsupported command: $cmd"))
                                        }
                                    }
                                ).also { it.start() }
                            }.getOrNull()
                        } else {
                            null
                        }
                        onDispose {
                            extBridgeRef.set(null)
                            existingHub?.setLivePlayerBridge(null)
                            server?.stop()
                        }
                    }
                    PlayerScreen(
                        request = request,
                        startPosMs = startPosMs,
                        onLivePlayerBridgeChanged = { bridge ->
                            extBridgeRef.set(bridge)
                            activeHubViewModel?.setLivePlayerBridge(bridge)
                        },
                        onExitEngine = { engine -> finishWithProgress(engine) }
                    )
                } else {
                    // TV Launcher Mode — Minimal Glass TV Hub
                    val initialDeepLink by remember { pendingDeepLinkState }
                    LaunchedEffect(initialDeepLink) {
                        if (initialDeepLink != null) {
                            android.util.Log.i("GlassPlayerDeepLink", "Pending Watch Next deep link: $initialDeepLink")
                        }
                    }
                    val hubViewModel = remember { HubViewModel(applicationContext) }
                    DisposableEffect(hubViewModel) {
                        activeHubViewModel = hubViewModel
                        onDispose {
                            if (activeHubViewModel === hubViewModel) activeHubViewModel = null
                            hubViewModel.close()
                        }
                    }
                    GlassHubNavHost(
                        viewModel = hubViewModel,
                        initialDeepLink = initialDeepLink,
                        onConsumeDeepLink = { pendingDeepLinkState.value = null },
                        renderPlayer = { session, voiceOverlayVisible, pendingSceneSeekSec, externalSkipSegments, onlineSubtitles, isSearchingOnlineSubtitles, onConsumeSceneSeek, onVoiceFromPlayer, onProgressSnapshot, onSwitchSource, onPlayNextEpisode, onSearchOnlineSubtitles, onSelectOnlineSubtitle, onUserTrackChoiceChanged, onEngineHandoffProvider, onSubDelayChanged, superpowers, onExitPlayer ->
                            PlayerScreen(
                                request = session.request,
                                startPosMs = session.startPosMs,
                                hubSession = session,
                                voiceOverlayVisible = voiceOverlayVisible,
                                pendingSceneSeekSec = pendingSceneSeekSec,
                                onConsumeSceneSeek = onConsumeSceneSeek,
                                onTriggerPendingSceneQuery = { durSec, chapters ->
                                    hubViewModel.triggerPendingSceneJumpIfNeeded(session, durSec, chapters)
                                },
                                onVoiceFromPlayer = onVoiceFromPlayer,
                                onProgressSnapshot = onProgressSnapshot,
                                availableSources = session.availableSources,
                                activeSourceId = session.activeSourceId,
                                onSwitchSource = onSwitchSource,
                                nextEpisodeLabel = session.upNextLabel,
                                onPlayNextEpisode = if (session.nextEpisode != null) ({ onPlayNextEpisode(false) }) else null,
                                externalSkipSegments = externalSkipSegments,
                                onlineSubtitles = onlineSubtitles,
                                isSearchingOnlineSubtitles = isSearchingOnlineSubtitles,
                                onSearchOnlineSubtitles = onSearchOnlineSubtitles,
                                onSearchOnlineSubtitlesForLang = superpowers.onSearchOnlineSubtitlesForLang,
                                onSelectOnlineSubtitle = onSelectOnlineSubtitle,
                                initialPlaybackSpeed = session.initialPlaybackSpeed,
                                initialSubDelaySec = session.initialSubDelaySec,
                                castMembers = session.castMembers,
                                preferredShowAudioLang = session.preferredShowAudioLang,
                                preferredShowSubLang = session.preferredShowSubLang,
                                preferredShowSubsOff = session.preferredShowSubsOff,
                                onUserTrackChoiceChanged = onUserTrackChoiceChanged,
                                onEngineHandoffProvider = onEngineHandoffProvider,
                                onSubDelayChanged = onSubDelayChanged,
                                whatDidTheySayNonce = superpowers.whatDidTheySayNonce,
                                onRequestNextSrtCue = superpowers.onRequestNextSrtCue,
                                isTranslatingSubtitles = superpowers.isTranslatingSubtitles,
                                onTranslateSubtitles = superpowers.onTranslateSubtitles,
                                aiChapters = superpowers.aiChapters,
                                isGeneratingAiChapters = superpowers.isGeneratingAiChapters,
                                onGenerateAiChapters = superpowers.onGenerateAiChapters,
                                onAutoRescueMissingSubtitles = superpowers.onAutoRescueMissingSubtitles,
                                preferredSubtitleLang = superpowers.preferredSubtitleLang,
                                onLivePlayerBridgeChanged = superpowers.onLivePlayerBridgeChanged,
                                onUpNextVisible = superpowers.onUpNextVisible,
                                onExitEngine = { engine ->
                                    onProgressSnapshot(
                                        engine.getPositionMs(),
                                        engine.getDurationMs(),
                                        engine.state.value.hasEnded
                                    )
                                    onExitPlayer()
                                }
                            )
                        }
                    )
                }
            }
        }
    }

    @Composable
    private fun PlayerScreen(
        request: MediaRequest,
        startPosMs: Long,
        hubSession: HubPlaybackSession? = null,
        voiceOverlayVisible: Boolean = false,
        pendingSceneSeekSec: Double? = null,
        onConsumeSceneSeek: () -> Unit = {},
        onTriggerPendingSceneQuery: ((Double, List<MediaChapter>) -> Unit)? = null,
        onVoiceFromPlayer: ((ActiveMovieContext?, List<MediaChapter>) -> Unit)? = null,
        onProgressSnapshot: ((Long, Long, Boolean) -> Unit)? = null,
        availableSources: List<SwitchableSource> = emptyList(),
        activeSourceId: String? = null,
        onSwitchSource: ((SwitchableSource, Long) -> Unit)? = null,
        nextEpisodeLabel: String? = null,
        onPlayNextEpisode: (() -> Unit)? = null,
        externalSkipSegments: List<SkippableSegment> = emptyList(),
        onlineSubtitles: List<OnlineSubtitleOption> = emptyList(),
        isSearchingOnlineSubtitles: Boolean = false,
        onSearchOnlineSubtitles: (() -> Unit)? = null,
        onSearchOnlineSubtitlesForLang: ((langCode: String) -> Unit)? = null,
        onSelectOnlineSubtitle: ((OnlineSubtitleOption, onLoaded: (uri: String, label: String, lang: String?) -> Unit) -> Unit)? = null,
        initialPlaybackSpeed: Double = 1.0,
        initialSubDelaySec: Double = 0.0,
        castMembers: List<XRayCastMember> = emptyList(),
        preferredShowAudioLang: String? = null,
        preferredShowSubLang: String? = null,
        preferredShowSubsOff: Boolean = false,
        onUserTrackChoiceChanged: ((audioLang: String?, subLang: String?, subsOff: Boolean) -> Unit)? = null,
        onEngineHandoffProvider: ((() -> EngineHandoff)?) -> Unit = {},
        onSubDelayChanged: ((Double) -> Unit)? = null,
        whatDidTheySayNonce: Int = 0,
        onRequestNextSrtCue: ((positionSec: Double) -> Pair<Double, String>?)? = null,
        isTranslatingSubtitles: Boolean = false,
        onTranslateSubtitles: ((targetLang: String, onLoaded: (uri: String, label: String, lang: String) -> Unit) -> Unit)? = null,
        aiChapters: List<MediaChapter> = emptyList(),
        isGeneratingAiChapters: Boolean = false,
        onGenerateAiChapters: (() -> Unit)? = null,
        onAutoRescueMissingSubtitles: ((preferredLang: String, onLoaded: (uri: String, label: String, lang: String?) -> Unit) -> Unit)? = null,
        preferredSubtitleLang: String = "en",
        onLivePlayerBridgeChanged: ((LivePlayerBridge?) -> Unit)? = null,
        onUpNextVisible: (() -> Unit)? = null,
        onExitEngine: (PlayerEngine) -> Unit = { finishWithProgress(it) }
    ) {
        var detectedOutputType by remember(request) {
            mutableStateOf(AudioSyncHelper.detectOutputType(applicationContext))
        }
        val savedOutputDelayMs = remember(request, detectedOutputType) {
            if (prefs.autoRestoreAudioSync) prefs.getAudioDelayForOutput(detectedOutputType.name) else 0
        }
        var session by remember(request) {
            val carried = pendingSourceSwitchHandoff
                ?.takeIf { (targetId, _) -> targetId == activeSourceId }
                ?.second
                ?.also { pendingSourceSwitchHandoff = null }
            val initialHandoff = if (carried != null) {
                carried.copy(
                    positionMs = startPosMs.takeIf { it > 0L } ?: carried.positionMs,
                    media3Overrides = emptyList(),
                    mpvAudioId = null,
                    mpvSubtitleId = null
                )
            } else {
                EngineHandoff(
                    positionMs = startPosMs,
                    playbackSpeed = initialPlaybackSpeed,
                    audioLang = preferredShowAudioLang?.takeIf { it.isNotBlank() },
                    subLang = if (preferredShowSubsOff) null else preferredShowSubLang?.takeIf { it.isNotBlank() },
                    subtitlesOff = preferredShowSubsOff,
                    subDelaySec = initialSubDelaySec,
                    audioDelaySec = savedOutputDelayMs / 1000.0,
                    externalAudioUrl = request.externalAudioUrl,
                    externalAudioLabel = request.externalAudioLabel
                )
            }
            val needsMpv = !initialHandoff.externalAudioUrl.isNullOrBlank() ||
                kotlin.math.abs(initialHandoff.audioDelaySec) > 0.001
            val startEngineKind = if (needsMpv) ENGINE_MPV else prefs.engine
            mutableStateOf(EngineSession(0, startEngineKind, initialHandoff))
        }
        var engineToast by remember { mutableStateOf<String?>(null) }
        var engineToastNonce by remember { mutableIntStateOf(0) }
        var sleepTimerMode by remember { mutableStateOf(SleepTimerMode.OFF) }
        var sleepTimerRemainingMs by remember { mutableStateOf<Long?>(null) }
        var sleepTimerTriggered by remember { mutableStateOf(false) }
        var tempSubActive by remember(request) { mutableStateOf(false) }
        var tempSubAutoOffNonce by remember(request) { mutableIntStateOf(0) }
        val coroutineScope = rememberCoroutineScope()
        var activeExternalAudioLabel by remember(request) {
            mutableStateOf(
                session.handoff.externalAudioLabel?.takeIf { it.isNotBlank() }
                    ?: request.externalAudioLabel?.takeIf { it.isNotBlank() }
            )
        }
        var isMergingExternalAudio by remember(request) { mutableStateOf(false) }

        // Releases the running engine first (libmpv is a process singleton), then starts the other one
        // at the same position with the same speed and track languages.
        fun switchEngine(kind: String, handoff: EngineHandoff, toast: String) {
            android.util.Log.i("GlassPlayerEngine", "Switching to $kind at ${handoff.positionMs} ms ($handoff)")
            activeEngine?.release()
            activeEngine = null
            session = EngineSession(session.id + 1, kind, handoff)
            engineToast = toast
            engineToastNonce++
        }

        val engine: PlayerEngine = remember(session) {
            val s = session
            // Release any prior engine BEFORE creating a new one so two MpvEngine instances never
            // race on the process-wide MPVLib singleton during key(session) hot-swaps or next-episode.
            activeEngine?.release()
            activeEngine = null
            when (s.kind) {
                ENGINE_MPV -> MpvEngine(applicationContext, request, s.handoff)
                else -> Media3Engine(applicationContext, request, s.handoff) { handoff ->
                    switchEngine(ENGINE_MPV, handoff, "Switched to MPV engine")
                }
            }.also { activeEngine = it }
        }

        DisposableEffect(engine) {
            onEngineHandoffProvider { engine.handoff() }
            val ownsFocus = !engine.handlesAudioFocus
            if (ownsFocus) {
                val granted = audioManager.requestAudioFocus(audioFocusRequest)
                android.util.Log.i("GlassPlayerAudio", "Audio focus request result=$granted")
            }
            onDispose {
                onEngineHandoffProvider(null)
                if (ownsFocus) audioManager.abandonAudioFocusRequest(audioFocusRequest)
                engine.release()
                if (activeEngine === engine) activeEngine = null
            }
        }

        LaunchedEffect(engineToastNonce) {
            if (engineToastNonce > 0) {
                delay(2_600)
                engineToast = null
            }
        }

        val uiState by engine.state.collectAsState()

        LaunchedEffect(engine, uiState.audioTracks, uiState.isBuffering) {
            if (engine.engineName == ENGINE_MPV) {
                activeExternalAudioLabel = engine.activeExternalAudioLabel()
            } else if (!activeExternalAudioLabel.isNullOrBlank()) {
                activeExternalAudioLabel = null
            }
        }

        val currentAudioDelayMs = (uiState.audioDelaySec * 1000.0).roundToInt()
        val audioOutputBadge = remember(detectedOutputType, currentAudioDelayMs, activeExternalAudioLabel) {
            if (!activeExternalAudioLabel.isNullOrBlank()) {
                val offsetText = if (currentAudioDelayMs == 0) "In Sync"
                else formatPlainAudioSync(currentAudioDelayMs / 1000.0)
                "Dual-Stream Sync (This Movie Only) · $offsetText"
            } else {
                AudioSyncHelper.formatAutoSyncBadge(detectedOutputType, currentAudioDelayMs)
            }
        }

        // Live hot-swap detection: if Bluetooth headphones or a Soundbar connect/disconnect mid-movie,
        // automatically restore that output's saved audio delay without restarting playback.
        DisposableEffect(request) {
            val callback = object : android.media.AudioDeviceCallback() {
                private fun handleOutputChange() {
                    val nextType = AudioSyncHelper.detectOutputType(applicationContext)
                    if (nextType == detectedOutputType) return
                    detectedOutputType = nextType
                    if (!prefs.autoRestoreAudioSync || !activeExternalAudioLabel.isNullOrBlank()) return
                    val restoredMs = prefs.getAudioDelayForOutput(nextType.name)
                    val curEngine = activeEngine
                    if (curEngine != null) {
                        if (curEngine.engineName == ENGINE_MPV) {
                            curEngine.setAudioDelayMs(restoredMs)
                        } else if (restoredMs != 0) {
                            val h = curEngine.handoff()
                            switchEngine(
                                ENGINE_MPV,
                                h.copy(audioDelaySec = restoredMs / 1000.0),
                                "${nextType.displayName} · ${formatPlainAudioSync(restoredMs / 1000.0)}"
                            )
                            return
                        }
                    }
                    engineToast = if (restoredMs == 0) {
                        "${nextType.displayName} · In Sync"
                    } else {
                        "${nextType.displayName} · Auto-sync ${formatPlainAudioSync(restoredMs / 1000.0)}"
                    }
                    engineToastNonce++
                }

                override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) {
                    handleOutputChange()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) {
                    handleOutputChange()
                }
            }
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            runCatching { audioManager.registerAudioDeviceCallback(callback, mainHandler) }
            onDispose {
                runCatching { audioManager.unregisterAudioDeviceCallback(callback) }
            }
        }

        val vmAvailableStreams = activeHubViewModel?.currentAvailableStreams?.collectAsState()?.value.orEmpty()
        val allAvailableStreams = remember(vmAvailableStreams, hubSession?.rankedCandidates) {
            if (vmAvailableStreams.isNotEmpty()) vmAvailableStreams
            else hubSession?.rankedCandidates?.map { it.stream }.orEmpty()
        }
        val currentStream = remember(activeSourceId, allAvailableStreams) {
            if (activeSourceId.isNullOrBlank()) null
            else allAvailableStreams.firstOrNull { s ->
                "${s.infoHash}:${s.fileIdx ?: -1}:${s.source}" == activeSourceId
            }
        }
        val activeStreamTitle = remember(currentStream, request.title) {
            currentStream?.title?.ifBlank { request.title } ?: request.title
        }
        val preferredAudioLangForUpgrade = remember(preferredShowAudioLang, uiState.preferredLanguages) {
            preferredShowAudioLang?.takeIf { it.isNotBlank() }
                ?: uiState.preferredLanguages.firstOrNull()
                ?: "en"
        }
        val externalAudioCandidatesById = remember(currentStream, allAvailableStreams, preferredAudioLangForUpgrade) {
            if (currentStream == null) {
                emptyList()
            } else {
                StreamRanker.findBestAudioUpgradeCandidates(
                    activeStream = currentStream,
                    allStreams = allAvailableStreams,
                    preferredAudioLang = preferredAudioLangForUpgrade
                )
                    .mapIndexed { idx, stream ->
                        val id = "${stream.infoHash}:${stream.fileIdx ?: -1}:${stream.source}:$idx"
                        id to stream
                    }
            }
        }
        val externalAudioCandidatePairs = remember(externalAudioCandidatesById, activeStreamTitle) {
            externalAudioCandidatesById.map { (id, stream) ->
                id to StreamRanker.formatAudioUpgradeLabel(stream, activeStreamTitle)
            }
        }

        fun applyAbsoluteAudioDelayMs(targetDelayMs: Int) {
            val clampedMs = targetDelayMs.coerceIn(AudioSyncHelper.MIN_DELAY_MS, AudioSyncHelper.MAX_DELAY_MS)
            // Never overwrite global speaker calibration with a one-off dual-stream movie cut offset
            if (activeExternalAudioLabel.isNullOrBlank()) {
                prefs.setAudioDelayForOutput(detectedOutputType.name, clampedMs)
            }
            if (engine.engineName == ENGINE_MPV) {
                engine.setAudioDelayMs(clampedMs)
            } else {
                val h = engine.handoff()
                switchEngine(
                    ENGINE_MPV,
                    h.copy(audioDelaySec = clampedMs / 1000.0),
                    formatPlainAudioSync(clampedMs / 1000.0)
                )
            }
        }

        val latestRequestState = rememberUpdatedState(request)
        val latestSourceIdState = rememberUpdatedState(activeSourceId)

        fun selectExternalAudio(stream: ScraperStream) {
            val vm = activeHubViewModel ?: return
            if (isMergingExternalAudio) return
            val label = StreamRanker.formatAudioUpgradeLabel(stream, activeStreamTitle)
            val startRequest = request
            val startSourceId = activeSourceId
            isMergingExternalAudio = true
            coroutineScope.launch {
                try {
                    val resolvedUrl = withContext(Dispatchers.IO) {
                        vm.resolveExternalAudioUrl(stream)
                    }
                    // Abort if user switched movies/sources while Stream B was resolving
                    if (latestRequestState.value !== startRequest || latestSourceIdState.value != startSourceId) {
                        return@launch
                    }
                    if (resolvedUrl.isNullOrBlank()) {
                        engineToast = "Could not load external audio"
                        engineToastNonce++
                    } else {
                        val curEngine = activeEngine ?: engine
                        if (curEngine.engineName == ENGINE_MPV) {
                            val ok = withContext(Dispatchers.IO) {
                                curEngine.attachExternalAudio(resolvedUrl, label)
                            }
                            if (latestRequestState.value !== startRequest || latestSourceIdState.value != startSourceId) {
                                return@launch
                            }
                            if (ok) {
                                activeExternalAudioLabel = label
                                engineToast = "Audio upgraded: $label"
                                engineToastNonce++
                            } else {
                                engineToast = "Could not attach external audio"
                                engineToastNonce++
                            }
                        } else {
                            activeExternalAudioLabel = label
                            val h = curEngine.handoff().copy(
                                externalAudioUrl = resolvedUrl,
                                externalAudioLabel = label
                            )
                            switchEngine(ENGINE_MPV, h, "Audio upgraded: $label")
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("GlassPlayerDualAudio", "External audio merge failed", e)
                    if (latestRequestState.value === startRequest && latestSourceIdState.value == startSourceId) {
                        engineToast = "Could not load external audio"
                        engineToastNonce++
                    }
                } finally {
                    if (latestRequestState.value === startRequest && latestSourceIdState.value == startSourceId) {
                        isMergingExternalAudio = false
                    }
                }
            }
        }

        fun clearExternalAudio() {
            val curEngine = activeEngine ?: engine
            curEngine.clearExternalAudio()
            activeExternalAudioLabel = null
            // Restore the user's saved delay for the active speaker/headphone output
            val restoredMs = if (prefs.autoRestoreAudioSync) {
                prefs.getAudioDelayForOutput(detectedOutputType.name)
            } else 0
            if (curEngine.engineName == ENGINE_MPV) {
                curEngine.setAudioDelayMs(restoredMs)
            }
            engineToast = "Switched back to original audio"
            engineToastNonce++
        }

        // 2-House Online Watch Party & Smart Lights live sync hooks (protected by anti-echo suppression in HubViewModel)
        LaunchedEffect(hubSession?.meta?.tmdbId, hubSession?.request?.title) {
            val vm = activeHubViewModel ?: return@LaunchedEffect
            val meta = hubSession?.meta
            if (meta != null && meta.tmdbId > 0) {
                vm.broadcastWatchPartyPlayback(
                    action = "open",
                    positionSec = startPosMs / 1000.0,
                    title = meta.title,
                    tmdbId = meta.tmdbId,
                    mediaType = meta.mediaType
                )
            }
            vm.triggerSmartLights("play", hubSession?.request?.title ?: request.title)
        }
        var lastSyncedPaused by remember(engine) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(uiState.isPaused) {
            val prev = lastSyncedPaused
            lastSyncedPaused = uiState.isPaused
            if (prev != null && prev != uiState.isPaused) {
                activeHubViewModel?.broadcastWatchPartyPlayback(
                    action = if (uiState.isPaused) "pause" else "play",
                    positionSec = uiState.positionSec,
                    title = hubSession?.request?.title ?: request.title
                )
            }
        }
        var lastObservedPosSec by remember(engine) { mutableDoubleStateOf(-1.0) }
        LaunchedEffect(uiState.positionSec) {
            val prev = lastObservedPosSec
            val cur = uiState.positionSec
            lastObservedPosSec = cur
            if (prev >= 0.0 && kotlin.math.abs(cur - prev) >= 4.0) {
                activeHubViewModel?.broadcastWatchPartyPlayback(
                    action = "seek",
                    positionSec = cur,
                    title = hubSession?.request?.title ?: request.title
                )
            }
        }
        DisposableEffect(request) {
            onDispose {
                activeHubViewModel?.triggerSmartLights("stop", hubSession?.request?.title ?: request.title)
            }
        }
        val effectivePrefSubLang = preferredShowSubLang?.takeIf { it.isNotBlank() } ?: preferredSubtitleLang
        val latestAiChapters by rememberUpdatedState(aiChapters)
        val effectiveNextLabel = nextEpisodeLabel ?: hubSession?.upNextLabel
        val effectivePlayNext: (() -> Unit)? = onPlayNextEpisode?.let { playNext ->
            {
                onProgressSnapshot?.invoke(engine.getPositionMs(), engine.getDurationMs(), true)
                playNext()
            }
        }

        fun toggleNightMode() {
            val next = !engine.state.value.nightMode
            if (engine.engineName == ENGINE_MEDIA3 && !prefs.dialogueBoost && !prefs.audioPassthrough) {
                prefs.nightMode = next
                switchEngine(engine.engineName, engine.handoff(), "Night Mode: ${if (next) "On" else "Off"}")
            } else {
                engine.setNightMode(next)
                engineToast = "Night Mode: ${if (next) "On" else "Off"}"
                engineToastNonce++
            }
        }

        fun triggerWhatDidTheySay() {
            val posMs = engine.getPositionMs().coerceAtLeast(0L)
            val targetMs = (posMs - 10_000L).coerceAtLeast(0L)
            engine.seekAbsolute(targetMs / 1000.0)
            engine.setPaused(false)
            val curState = engine.state.value
            val subsCurrentlyOff = curState.subtitleTracks.none { it.selected }
            if (subsCurrentlyOff) {
                val bestTrack = pickBestSubtitleTrackForTemp(curState.subtitleTracks, effectivePrefSubLang)
                if (bestTrack != null) {
                    engine.selectSubtitleTrack(bestTrack.id)
                    tempSubActive = true
                    tempSubAutoOffNonce++
                    engineToast = "Rewound 10s · Temp Subtitles On"
                } else {
                    engineToast = "Rewound 10s"
                }
            } else if (tempSubActive) {
                tempSubAutoOffNonce++
                engineToast = "Rewound 10s · Temp Subtitles On"
            } else {
                engineToast = "Rewound 10s"
            }
            engineToastNonce++
        }

        LaunchedEffect(tempSubAutoOffNonce) {
            if (tempSubAutoOffNonce > 0 && tempSubActive) {
                delay(15_000L)
                if (tempSubActive) {
                    tempSubActive = false
                    activeEngine?.selectSubtitleTrack(null)
                }
            }
        }

        LaunchedEffect(whatDidTheySayNonce) {
            if (whatDidTheySayNonce > 0) {
                triggerWhatDidTheySay()
            }
        }

        // Track local external .srt file for offline Family-Safe profanity muting
        var activeExternalSrtFile by remember(request, hubSession?.subtitleSrtFilePath) {
            val fromSession = hubSession?.subtitleSrtFilePath
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it) }
                ?.takeIf { it.exists() }
            val fromRequest = if (fromSession == null) {
                request.externalSubtitles
                    .firstNotNullOfOrNull { raw -> resolveLocalSrtFile(raw) }
            } else null
            mutableStateOf(fromSession ?: fromRequest)
        }

        // Auto-Configured Subtitles (Arabic / English / User Preference):
        // 1) If prefLang == "off", leave subtitles off.
        // 2) First check embedded subtitle tracks for a matching language and auto-select it.
        // 3) If no embedded match exists and autoDownloadSubtitles is enabled, auto-fetch the best .srt.
        var autoEmbeddedSelected by remember(request) { mutableStateOf(false) }
        var autoDownloadAttempted by remember(request) { mutableStateOf(false) }
        val durationReady = uiState.durationSec > 0.0
        val hasSubtitleTracks = uiState.subtitleTracks.isNotEmpty()
        LaunchedEffect(
            request,
            hasSubtitleTracks,
            durationReady,
            preferredShowSubsOff
        ) {
            if (preferredShowSubsOff) return@LaunchedEffect
            val prefLang = prefs.preferredSubtitleLanguage.trim().lowercase()
            if (prefLang == "off" || prefLang.isBlank()) return@LaunchedEffect
            if (!hasSubtitleTracks && !durationReady) return@LaunchedEffect

            delay(1_200L)
            val tracks = engine.state.value.subtitleTracks
            val embeddedMatch = matchSubtitleTrackForLanguage(tracks, prefLang)
            if (embeddedMatch != null) {
                if (!autoEmbeddedSelected) {
                    autoEmbeddedSelected = true
                    if (!embeddedMatch.selected) {
                        engine.selectSubtitleTrack(embeddedMatch.id)
                    }
                }
                return@LaunchedEffect
            }

            if (!durationReady || autoDownloadAttempted || !prefs.autoDownloadSubtitles) {
                return@LaunchedEffect
            }
            autoDownloadAttempted = true

            val vm = activeHubViewModel
            if (hubSession != null && vm != null) {
                val downloaded = vm.autoFetchPreferredSubtitle(hubSession, prefLang)
                if (downloaded != null && downloaded.exists()) {
                    activeExternalSrtFile = downloaded
                    activeEngine?.addAndSelectExternalSubtitle(
                        Uri.fromFile(downloaded).toString(),
                        "Auto · ${prefLang.uppercase()}",
                        prefLang
                    )
                    engineToast = "Auto-loaded ${prefLang.uppercase()} subtitles"
                    engineToastNonce++
                }
            } else if (onAutoRescueMissingSubtitles != null) {
                onAutoRescueMissingSubtitles(prefLang) { uri, label, lang ->
                    resolveLocalSrtFile(uri)?.let { activeExternalSrtFile = it }
                    activeEngine?.addAndSelectExternalSubtitle(uri, label, lang)
                }
            }
        }

        // Live Family Skip & Offline Subtitle Profanity Mute Runner
        var profanityRanges by remember(request) { mutableStateOf<List<FamilySkipRange>>(emptyList()) }
        LaunchedEffect(request, activeExternalSrtFile, prefs.familyMuteProfanity) {
            if (!prefs.familyMuteProfanity) {
                profanityRanges = emptyList()
                return@LaunchedEffect
            }
            val srtFile = activeExternalSrtFile ?: return@LaunchedEffect
            profanityRanges = withContext(Dispatchers.IO) {
                runCatching {
                    if (srtFile.exists() && srtFile.length() in 1L..5_000_000L) {
                        FamilySkipEngine.parseSrtProfanityRanges(srtFile.readText(Charsets.UTF_8))
                    } else {
                        emptyList()
                    }
                }.getOrDefault(emptyList())
            }
        }

        var explicitSkipRanges by remember(request) { mutableStateOf<List<FamilySkipRange>>(emptyList()) }
        LaunchedEffect(request, prefs.familyAutoSkipExplicit, prefs.familySkipListUrl) {
            val rawUrl = prefs.familySkipListUrl.trim()
            if (!prefs.familyAutoSkipExplicit || rawUrl.isBlank()) {
                explicitSkipRanges = emptyList()
                return@LaunchedEffect
            }
            explicitSkipRanges = withContext(Dispatchers.IO) {
                runCatching {
                    val parsedUri = Uri.parse(rawUrl)
                    val scheme = parsedUri.scheme?.lowercase()
                    if (scheme != "http" && scheme != "https") return@runCatching emptyList()
                    val httpReq = okhttp3.Request.Builder().url(rawUrl).get().build()
                    val body = HubHttpClient.shared.newCall(httpReq).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching emptyList()
                        resp.body?.string().orEmpty()
                    }
                    val trimmed = body.trimStart()
                    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                        FamilySkipEngine.parseSkipJson(trimmed)
                    } else {
                        FamilySkipEngine.parseEdl(body)
                    }
                }.getOrDefault(emptyList())
            }
        }

        val familyRanges = remember(profanityRanges, explicitSkipRanges) {
            profanityRanges + explicitSkipRanges
        }
        val enabledFamilyCategories = remember(prefs.familyMuteProfanity, prefs.familyAutoSkipExplicit) {
            buildSet {
                if (prefs.familyMuteProfanity) add(SkipCategory.PROFANITY)
                if (prefs.familyAutoSkipExplicit) {
                    add(SkipCategory.NUDITY)
                    add(SkipCategory.SEX)
                    add(SkipCategory.GORE)
                    add(SkipCategory.CUSTOM)
                }
            }
        }

        var familyMutedByRunner by remember(engine) { mutableStateOf(false) }
        var savedStreamVolume by remember(engine) { mutableIntStateOf(-1) }
        var lastFamilyRangeKey by remember(engine) { mutableStateOf<String?>(null) }

        fun restoreFamilyMuteIfNeeded() {
            if (familyMutedByRunner) {
                familyMutedByRunner = false
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        audioManager.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            AudioManager.ADJUST_UNMUTE,
                            0
                        )
                    } else if (savedStreamVolume >= 0) {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedStreamVolume, 0)
                    }
                }
                savedStreamVolume = -1
            }
        }

        DisposableEffect(engine) {
            onDispose {
                restoreFamilyMuteIfNeeded()
            }
        }

        LaunchedEffect(uiState.positionSec, uiState.isPaused, familyRanges, enabledFamilyCategories) {
            if (familyRanges.isEmpty() || enabledFamilyCategories.isEmpty()) {
                restoreFamilyMuteIfNeeded()
                return@LaunchedEffect
            }
            val active = FamilySkipEngine.findActiveRange(
                positionSec = uiState.positionSec,
                ranges = familyRanges,
                enabledCategories = enabledFamilyCategories
            )
            if (active == null) {
                restoreFamilyMuteIfNeeded()
                return@LaunchedEffect
            }
            when (active.action) {
                SkipAction.SKIP -> {
                    restoreFamilyMuteIfNeeded()
                    val rangeKey = "skip:${active.startSec}:${active.endSec}:${active.category}"
                    if (!uiState.isPaused && lastFamilyRangeKey != rangeKey) {
                        lastFamilyRangeKey = rangeKey
                        val maxTarget = if (uiState.durationSec > 0.0) uiState.durationSec else active.endSec + 0.25
                        val targetSec = (active.endSec + 0.25).coerceAtMost(maxTarget)
                        engine.seekAbsolute(targetSec)
                        val label = active.label.ifBlank {
                            active.category.name.lowercase().replaceFirstChar { it.uppercase() }
                        }
                        engineToast = "Family Skip · $label"
                        engineToastNonce++
                    }
                }
                SkipAction.MUTE -> {
                    if (!uiState.isPaused && !familyMutedByRunner) {
                        familyMutedByRunner = true
                        runCatching {
                            savedStreamVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                audioManager.adjustStreamVolume(
                                    AudioManager.STREAM_MUSIC,
                                    AudioManager.ADJUST_MUTE,
                                    0
                                )
                            } else {
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                            }
                        }
                    }
                }
                SkipAction.WARN -> {
                    val rangeKey = "warn:${active.startSec}:${active.endSec}"
                    if (lastFamilyRangeKey != rangeKey) {
                        lastFamilyRangeKey = rangeKey
                        val label = active.label.ifBlank {
                            active.category.name.lowercase().replaceFirstChar { it.uppercase() }
                        }
                        engineToast = "Advisory · $label"
                        engineToastNonce++
                    }
                }
            }
        }

        // Register LivePlayerBridge for mid-movie Star AI / Scene-Jump and Phone Second-Screen Remote
        DisposableEffect(engine, onLivePlayerBridgeChanged) {
            val bridge = LivePlayerBridge(
                getPositionMs = { engine.getPositionMs() },
                getDurationMs = { engine.getDurationMs() },
                isPaused = { engine.state.value.isPaused },
                isNightMode = { engine.state.value.nightMode },
                getChapters = { effectiveChapters(engine.state.value.chapters, latestAiChapters) },
                togglePause = { engine.togglePlayPause() },
                seekRelativeMs = { deltaMs -> engine.seekRelative(deltaMs / 1000.0) },
                toggleNightMode = { toggleNightMode() },
                triggerWhatDidTheySay = { triggerWhatDidTheySay() },
                getTitle = { engine.state.value.title },
                setSubtitlesEnabled = { enabled ->
                    if (!enabled) {
                        tempSubActive = false
                        engine.selectSubtitleTrack(null)
                    } else {
                        val tracks = engine.state.value.subtitleTracks
                        val preferred = tracks.firstOrNull {
                            !it.forced && it.lang.equals(preferredSubtitleLang, ignoreCase = true)
                        } ?: tracks.firstOrNull { !it.forced } ?: tracks.firstOrNull()
                        if (preferred != null) {
                            engine.selectSubtitleTrack(preferred.id)
                        }
                    }
                }
            )
            onLivePlayerBridgeChanged?.invoke(bridge)
            onDispose {
                onLivePlayerBridgeChanged?.invoke(null)
            }
        }

        fun triggerSleepExit() {
            if (sleepTimerTriggered) return
            sleepTimerTriggered = true
            engine.setPaused(true)
            onProgressSnapshot?.invoke(
                engine.getPositionMs(),
                engine.getDurationMs(),
                engine.state.value.hasEnded
            )
            pendingSourceSwitchHandoff = null
            onExitEngine(engine)
        }

        val isPausedForSleep by rememberUpdatedState(uiState.isPaused)
        LaunchedEffect(sleepTimerMode) {
            val durationMs = sleepTimerMode.durationMs
            if (durationMs == null) {
                sleepTimerRemainingMs = null
                return@LaunchedEffect
            }
            var remaining: Long = durationMs
            sleepTimerRemainingMs = remaining
            var lastTickMs = android.os.SystemClock.elapsedRealtime()
            while (isActive && !sleepTimerTriggered) {
                delay(1_000L)
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val elapsedMs = (nowMs - lastTickMs).coerceAtLeast(0L)
                lastTickMs = nowMs
                if (isPausedForSleep) continue
                remaining = (remaining - elapsedMs).coerceAtLeast(0L)
                sleepTimerRemainingMs = remaining
                if (remaining <= 0L) {
                    triggerSleepExit()
                    break
                }
            }
        }

        LaunchedEffect(uiState.hasEnded, sleepTimerMode) {
            if (uiState.hasEnded) {
                if (sleepTimerMode == SleepTimerMode.END_OF_EPISODE) {
                    triggerSleepExit()
                } else if (!effectiveNextLabel.isNullOrBlank() && effectivePlayNext != null) {
                    // Flush watched progress; MinimalGlassOverlay shows the cancelable 10s Up Next card
                    onProgressSnapshot?.invoke(engine.getPositionMs(), engine.getDurationMs(), true)
                } else {
                    onExitEngine(engine)
                }
            }
        }

        // Flush Hub watch progress when Activity pauses (e.g., user presses TV Home button)
        DisposableEffect(engine, hubSession, onProgressSnapshot) {
            val flusher: (() -> Unit)? = if (hubSession != null && onProgressSnapshot != null) {
                {
                    val dur = engine.getDurationMs()
                    val pos = engine.getPositionMs()
                    if (dur > 0L && pos > 0L) {
                        onProgressSnapshot(pos, dur, engine.state.value.hasEnded)
                    }
                }
            } else null
            activeHubProgressFlush = flusher
            onDispose {
                if (activeHubProgressFlush === flusher) activeHubProgressFlush = null
            }
        }

        // Apply scene jump seeks triggered by VoiceOverlay / SceneJumpResolver
        LaunchedEffect(pendingSceneSeekSec) {
            val sec = pendingSceneSeekSec ?: return@LaunchedEffect
            engine.seekAbsolute(sec)
            engine.setPaused(false)
            onConsumeSceneSeek()
        }

        // If launched with a pending voice scene query ("Play Interstellar docking scene"), resolve once duration is ready
        var pendingSceneTriggered by remember(request) { mutableStateOf(false) }
        LaunchedEffect(request, uiState.durationSec, uiState.chapters, aiChapters) {
            if (!pendingSceneTriggered &&
                hubSession?.pendingSceneQuery != null &&
                uiState.durationSec > 10.0
            ) {
                pendingSceneTriggered = true
                onTriggerPendingSceneQuery?.invoke(
                    uiState.durationSec,
                    effectiveChapters(uiState.chapters, aiChapters)
                )
            }
        }

        // Periodic watch-progress snapshot every 15s while playing in Hub mode
        LaunchedEffect(engine, hubSession) {
            if (hubSession == null || onProgressSnapshot == null) return@LaunchedEffect
            while (isActive) {
                delay(15_000)
                val dur = engine.getDurationMs()
                val pos = engine.getPositionMs()
                if (dur > 0L && pos > 0L) {
                    onProgressSnapshot(pos, dur, false)
                }
            }
        }

        var surfaceView by remember { mutableStateOf<SurfaceView?>(null) }
        var chromeVisible by remember { mutableStateOf(true) }
        var moodAccent by remember { mutableStateOf(DefaultMoodAccent) }

        // 24Hz Cinema Auto Frame-Rate Matching (API 30+)
        val detectedVideoFps = remember(uiState.videoFrameRate, uiState.fps) {
            when {
                uiState.videoFrameRate > 0f -> uiState.videoFrameRate
                uiState.fps > 0.0 -> uiState.fps.toFloat()
                else -> 0f
            }
        }
        LaunchedEffect(surfaceView, detectedVideoFps, prefs.autoFrameRateMatch) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return@LaunchedEffect
            val surface = surfaceView?.holder?.surface ?: return@LaunchedEffect
            if (!surface.isValid) return@LaunchedEffect
            if (prefs.autoFrameRateMatch && detectedVideoFps > 0f) {
                val matchedFps = normalizeCinemaFrameRate(detectedVideoFps) ?: detectedVideoFps
                runCatching {
                    surface.setFrameRate(matchedFps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                }
            } else if (!prefs.autoFrameRateMatch) {
                resetSurfaceFrameRate(surface)
            }
        }
        DisposableEffect(surfaceView) {
            onDispose {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    resetSurfaceFrameRate(surfaceView?.holder?.surface)
                }
            }
        }

        // Sample only while HUD/sheet is visible and a video frame is ready; cancelled the moment chrome hides
        val samplerDisabled = remember(engine) { java.util.concurrent.atomic.AtomicBoolean(false) }
        val hdrSurface = uiState.engineName == ENGINE_MEDIA3 && uiState.hdrBadge.isNotBlank()
        val videoReady = !uiState.isBuffering && uiState.videoWidth > 0
        LaunchedEffect(engine, chromeVisible, surfaceView, hdrSurface, videoReady) {
            val view = surfaceView ?: return@LaunchedEffect
            while (chromeVisible && videoReady && !hdrSurface && !samplerDisabled.get() && isActive) {
                when (val sample = sampleMoodAccent(view) { samplerDisabled.set(true) }) {
                    is MoodSample.Ok -> moodAccent = sample.color
                    MoodSample.NotReady -> Unit
                    MoodSample.Unsupported -> break
                }
                delay(2_500)
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            // MPV letterboxes inside its own 1080p GL surface (v1.2.1 receipt: never setFixedSize 4K for vo/gpu).
            // Media3 scales the native 4K decoder buffer to the SurfaceView rect, so aspect = view geometry.
            val videoModifier = if (uiState.engineName == ENGINE_MEDIA3) {
                media3VideoSize(uiState, maxWidth.value, maxHeight.value)
                    ?.let { (w, h) -> Modifier.requiredSize(w.dp, h.dp) } ?: Modifier.fillMaxSize()
            } else Modifier.fillMaxSize()

            key(engine) {
                AndroidView(
                    modifier = videoModifier,
                    factory = { ctx ->
                        SurfaceView(ctx).also { surfaceView = it }.apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    engine.attachSurface(holder.surface)
                                }
                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                                    android.util.Log.i("GlassPlayerSurface", "surfaceChanged ${width}x$height (${engine.engineName})")
                                    engine.onSurfaceSizeChanged(width, height)
                                }
                                override fun surfaceDestroyed(holder: SurfaceHolder) {
                                    engine.detachSurface()
                                }
                            })
                        }
                    }
                )
            }

            // Theatrical Backdrop-to-Video Launch Overlay: paints cached backdrop on frame 0
            // and dissolves once the first video frame arrives. Sits below MinimalGlassOverlay
            // so error overlays, playback controls, and Back navigation are never blocked.
            val launchTitle = remember(hubSession?.meta?.title, uiState.title, request.title) {
                hubSession?.meta?.title?.takeIf { it.isNotBlank() }
                    ?: uiState.title.takeIf { it.isNotBlank() && it != "GlassPlayer" }
                    ?: request.title.takeIf { it.isNotBlank() }
                    ?: uiState.title
            }
            val launchEpisodeSubtitle = remember(hubSession?.season, hubSession?.episode, hubSession?.episodeTitle) {
                val season = hubSession?.season
                val episode = hubSession?.episode
                val epTitle = hubSession?.episodeTitle?.takeIf { it.isNotBlank() }
                when {
                    season != null && episode != null && epTitle != null -> "S${season} · E${episode} · $epTitle"
                    season != null && episode != null -> "S${season} · E${episode}"
                    epTitle != null -> epTitle
                    else -> null
                }
            }
            TheatricalLaunchOverlay(
                visible = uiState.isBuffering && uiState.videoWidth == 0 && uiState.errorMessage.isNullOrBlank(),
                backdropUrl = hubSession?.meta?.backdropUrl("w780"),
                title = launchTitle,
                episodeSubtitle = launchEpisodeSubtitle,
                modifier = Modifier.fillMaxSize()
            )

            MinimalGlassOverlay(
                state = uiState,
                onSetPaused = engine::setPaused,
                onTogglePlayPause = { engine.togglePlayPause() },
                onSeekRelative = { engine.seekRelative(it) },
                onSeekAbsolute = { engine.seekAbsolute(it) },
                onSelectAudio = { trackId ->
                    val wasExternal = !activeExternalAudioLabel.isNullOrBlank()
                    engine.selectAudioTrack(trackId)
                    val newExternalLabel = engine.activeExternalAudioLabel()
                    activeExternalAudioLabel = newExternalLabel
                    // If user switched from external audio back to an internal track via the track list,
                    // restore their global speaker/headphone delay so one-movie dual-stream offsets never leak.
                    if (wasExternal && newExternalLabel.isNullOrBlank() && engine.engineName == ENGINE_MPV) {
                        val restoredMs = if (prefs.autoRestoreAudioSync) {
                            prefs.getAudioDelayForOutput(detectedOutputType.name)
                        } else 0
                        engine.setAudioDelayMs(restoredMs)
                    }
                    val chosenAudioLang = uiState.audioTracks.firstOrNull { it.id == trackId }
                        ?.lang?.takeIf { it.isNotBlank() }
                    val currentSub = uiState.subtitleTracks.firstOrNull { it.selected }
                    onUserTrackChoiceChanged?.invoke(
                        chosenAudioLang,
                        currentSub?.lang?.takeIf { it.isNotBlank() },
                        currentSub == null
                    )
                },
                onSelectSubtitle = { trackId ->
                    tempSubActive = false
                    engine.selectSubtitleTrack(trackId)
                    val currentAudioLang = uiState.audioTracks.firstOrNull { it.selected }
                        ?.lang?.takeIf { it.isNotBlank() }
                    if (trackId == null) {
                        prefs.preferredSubtitleLanguage = "off"
                        onUserTrackChoiceChanged?.invoke(currentAudioLang, null, true)
                    } else {
                        val chosenSubLang = uiState.subtitleTracks.firstOrNull { it.id == trackId }
                            ?.lang?.takeIf { it.isNotBlank() }
                        canonicalPreferredSubtitleLang(chosenSubLang)?.let { canonical ->
                            prefs.preferredSubtitleLanguage = canonical
                        }
                        onUserTrackChoiceChanged?.invoke(currentAudioLang, chosenSubLang, false)
                    }
                },
                onCycleSetting = { setting ->
                    if (setting == PlayerSetting.NIGHT_MODE) {
                        toggleNightMode()
                    } else if (setting == PlayerSetting.SLEEP_TIMER) {
                        sleepTimerMode = sleepTimerMode.next()
                        sleepTimerTriggered = false
                    } else if (setting == PlayerSetting.ENGINE) {
                        val next = ENGINES.nextAfter { it == engine.engineName }
                        prefs.engine = next
                        val rawHandoff = engine.handoff()
                        val handoff = if (next == ENGINE_MEDIA3) {
                            activeExternalAudioLabel = null
                            rawHandoff.copy(
                                audioDelaySec = 0.0,
                                externalAudioUrl = null,
                                externalAudioLabel = null
                            )
                        } else {
                            rawHandoff
                        }
                        switchEngine(next, handoff, "Switched to ${engineLabel(next)}")
                    } else if (setting == PlayerSetting.AUDIO_PASSTHROUGH ||
                        setting == PlayerSetting.DIALOGUE_BOOST
                    ) {
                        val (handoff, enabled) = if (setting == PlayerSetting.AUDIO_PASSTHROUGH) {
                            val next = !prefs.audioPassthrough
                            prefs.audioPassthrough = next
                            val raw = engine.handoff()
                            val cleaned = if (!next) {
                                raw.copy(
                                    media3Overrides = raw.media3Overrides.filterNot {
                                        it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO
                                    }
                                )
                            } else raw
                            cleaned to next
                        } else if (engine.engineName == ENGINE_MEDIA3 && !prefs.audioPassthrough) {
                            val next = !prefs.dialogueBoost
                            prefs.dialogueBoost = next
                            engine.handoff() to next
                        } else return@MinimalGlassOverlay
                        switchEngine(engine.engineName, handoff, "${setting.label}: ${if (enabled) "On" else "Off"}")
                    } else {
                        engine.cycleSetting(setting)
                    }
                },
                onToggleLanguage = { engine.togglePreferredLanguage(it) },
                onAdjustSubDelay = { engine.adjustSubDelay(it) },
                onAdjustAudioDelay = { deltaSec ->
                    val currentSec = engine.state.value.audioDelaySec
                    val nextDelay = (Math.round((currentSec + deltaSec) * 20) / 20.0).coerceIn(-5.0, 5.0)
                    if (activeExternalAudioLabel.isNullOrBlank()) {
                        prefs.setAudioDelayForOutput(detectedOutputType.name, (nextDelay * 1000.0).roundToInt())
                    }
                    if (engine.engineName == ENGINE_MPV) {
                        engine.adjustAudioDelay(deltaSec)
                    } else {
                        // Media3 has no live audio-delay knob; seamlessly hand off to MPV with the exact offset
                        val h = engine.handoff()
                        switchEngine(
                            ENGINE_MPV,
                            h.copy(audioDelaySec = nextDelay),
                            formatPlainAudioSync(nextDelay)
                        )
                    }
                },
                audioOutputBadge = audioOutputBadge,
                onApplyAudioDelayMs = { targetMs -> applyAbsoluteAudioDelayMs(targetMs) },
                externalAudioCandidates = externalAudioCandidatePairs,
                activeExternalAudioLabel = activeExternalAudioLabel,
                isMergingExternalAudio = isMergingExternalAudio,
                onSelectExternalAudioId = { id ->
                    externalAudioCandidatesById.firstOrNull { it.first == id }?.second?.let { stream ->
                        selectExternalAudio(stream)
                    }
                },
                onClearExternalAudio = { clearExternalAudio() },
                onSetPlaybackSpeed = { engine.setPlaybackSpeed(it) },
                onExit = {
                    pendingSourceSwitchHandoff = null
                    onExitEngine(engine)
                },
                moodAccent = moodAccent,
                engineToast = engineToast,
                onChromeVisibilityChanged = { chromeVisible = it },
                onVoiceClick = if (onVoiceFromPlayer != null) {
                    {
                        // Pause playback before opening AudioRecord so TV audio doesn't drown out the remote mic
                        engine.setPaused(true)
                        val meta = hubSession?.meta
                        val ctx = ActiveMovieContext(
                            title = meta?.title ?: uiState.title,
                            year = meta?.year,
                            tmdbId = meta?.tmdbId,
                            durationSec = uiState.durationSec.takeIf { it > 0.0 },
                            currentPositionSec = uiState.positionSec,
                            mediaType = if (meta?.isTv == true) MediaKind.TV else MediaKind.MOVIE
                        )
                        onVoiceFromPlayer(ctx, effectiveChapters(uiState.chapters, aiChapters))
                    }
                } else null,
                voiceOverlayVisible = voiceOverlayVisible,
                availableSources = availableSources,
                activeSourceId = activeSourceId,
                onSwitchSource = onSwitchSource?.let { callback ->
                    { source, posMs ->
                        val liveHandoff = engine.handoff()
                        val exactPosMs = liveHandoff.positionMs.takeIf { it > 0L } ?: posMs
                        val restoredDelaySec = if (prefs.autoRestoreAudioSync) {
                            prefs.getAudioDelayForOutput(detectedOutputType.name) / 1000.0
                        } else 0.0
                        pendingSourceSwitchHandoff = source.id to liveHandoff.copy(
                            positionMs = exactPosMs,
                            audioDelaySec = restoredDelaySec,
                            externalAudioUrl = null,
                            externalAudioLabel = null
                        )
                        callback(source, exactPosMs)
                    }
                },
                nextEpisodeLabel = effectiveNextLabel,
                onPlayNextEpisode = effectivePlayNext,
                onUpNextVisible = onUpNextVisible,
                externalSkipSegments = externalSkipSegments,
                onlineSubtitles = onlineSubtitles,
                isSearchingOnlineSubtitles = isSearchingOnlineSubtitles,
                onSearchOnlineSubtitles = onSearchOnlineSubtitles,
                onSearchOnlineSubtitlesForLang = onSearchOnlineSubtitlesForLang,
                onSelectOnlineSubtitle = onSelectOnlineSubtitle,
                onAddAndSelectExternalSubtitle = { uri, label, lang ->
                    tempSubActive = false
                    resolveLocalSrtFile(uri)?.let { activeExternalSrtFile = it }
                    canonicalPreferredSubtitleLang(lang)?.let { canonical ->
                        prefs.preferredSubtitleLanguage = canonical
                    }
                    engine.addAndSelectExternalSubtitle(uri, label, lang)
                    val currentAudioLang = uiState.audioTracks.firstOrNull { it.selected }
                        ?.lang?.takeIf { it.isNotBlank() }
                    onUserTrackChoiceChanged?.invoke(currentAudioLang, lang?.takeIf { it.isNotBlank() }, false)
                },
                sleepTimerMode = sleepTimerMode,
                sleepTimerRemainingMs = sleepTimerRemainingMs,
                onSetSleepTimer = { mode ->
                    sleepTimerMode = mode
                    sleepTimerTriggered = false
                },
                castMembers = castMembers,
                onSubDelayChanged = onSubDelayChanged,
                onSetSubDelay = { delay ->
                    engine.adjustSubDelay(delay - engine.state.value.subDelaySec)
                },
                onWhatDidTheySay = { triggerWhatDidTheySay() },
                onRequestNextSrtCue = onRequestNextSrtCue,
                isTranslatingSubtitles = isTranslatingSubtitles,
                onTranslateSubtitles = onTranslateSubtitles,
                aiChapters = aiChapters,
                isGeneratingAiChapters = isGeneratingAiChapters,
                onGenerateAiChapters = onGenerateAiChapters,
                watchPartyRoomCode = activeHubViewModel?.watchPartyState?.collectAsState()?.value?.roomCode,
                isInPictureInPicture = isInPipMode,
                panicSkipSeconds = prefs.panicSkipSeconds
            )
        }
    }

    private fun finishWithProgress(engine: PlayerEngine) {
        val result = Intent().apply {
            putExtra("position", engine.getPositionMs().toInt())
            putExtra("duration", engine.getDurationMs().toInt())
            putExtra("end_by", if (engine.state.value.hasEnded) "playback_completion" else "user")
        }
        setResult(Activity.RESULT_OK, result)
        finish()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
        if (!isInPictureInPictureMode) {
            hideSystemUi()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val engineState = activeEngine?.state?.value
        val isPlaying = engineState != null &&
            !engineState.isPaused &&
            !engineState.hasEnded &&
            engineState.durationSec > 0.0
        if (isPlaying && !isAndroidTv(this) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9))
                        .build()
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activeHubViewModel?.startLanConfigServer()
    }

    override fun onPause() {
        super.onPause()
        val inPip = isInPipMode || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode)
        if (!inPip) {
            activeEngine?.setPaused(true)
        }
        activeHubProgressFlush?.invoke()
        if (!inPip) {
            activeHubViewModel?.onAppBackground()
        }
    }

    override fun onStop() {
        super.onStop()
        activeEngine?.setPaused(true)
        activeHubProgressFlush?.invoke()
    }

    override fun onDestroy() {
        pendingSourceSwitchHandoff = null
        activeEngine?.release()
        activeEngine = null
        samplerThread.quitSafely()
        super.onDestroy()
    }

    private sealed interface MoodSample {
        data class Ok(val color: Color) : MoodSample
        data object NotReady : MoodSample
        data object Unsupported : MoodSample
    }

    private suspend fun sampleMoodAccent(view: SurfaceView, disable: () -> Unit): MoodSample = suspendCancellableCoroutine { cont ->
        var bitmap: Bitmap? = null
        try {
            if (!view.holder.surface.isValid || view.width == 0 || view.height == 0) {
                cont.resume(MoodSample.NotReady)
                return@suspendCancellableCoroutine
            }
            val bmp = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            PixelCopy.request(view, bmp, { result ->
                val accent = try {
                    when (result) {
                        PixelCopy.SUCCESS -> MoodSample.Ok(moodAccentFrom(bmp))
                        PixelCopy.ERROR_SOURCE_NO_DATA -> MoodSample.NotReady
                        else -> MoodSample.Unsupported
                    }
                } catch (e: Exception) {
                    MoodSample.Unsupported
                } finally {
                    bmp.recycle()
                }
                if (accent == MoodSample.Unsupported) disable()
                if (cont.isActive) cont.resume(accent)
            }, samplerHandler)
        } catch (e: Exception) {
            bitmap?.takeUnless { it.isRecycled }?.recycle()
            android.util.Log.w("GlassPlayerMood", "PixelCopy skipped", e)
            disable()
            if (cont.isActive) cont.resume(MoodSample.Unsupported)
        }
    }
}

/**
 * Theatrical Backdrop-to-Video Launch Overlay.
 * Renders the cached TMDB backdrop (matching [prefetchBackdrop]'s 960x540 RGB_565 cache key,
 * with crossfade disabled) or a dark cinema gradient on frame 0, then fades out cleanly in 260ms
 * once the decoder delivers the first video frame. Non-focusable so it never intercepts Back or HUD.
 */
@Composable
private fun TheatricalLaunchOverlay(
    visible: Boolean,
    backdropUrl: String?,
    title: String,
    episodeSubtitle: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val imageRequest = remember(context, backdropUrl) {
        backdropUrl?.takeIf { it.isNotBlank() }?.let { validUrl ->
            ImageRequest.Builder(context)
                .data(validUrl)
                .size(960, 540)
                .precision(Precision.INEXACT)
                .scale(Scale.FILL)
                .allowRgb565(true)
                .crossfade(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = EnterTransition.None,
        exit = fadeOut(tween(260)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF141821),
                            Color(0xFF0A0D13),
                            Color(0xFF050608)
                        )
                    )
                )
        ) {
            if (imageRequest != null) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Subtle cinema dark scrim so lower-left typography stays effortlessly legible
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Black.copy(alpha = 0.22f),
                                0.55f to Color.Black.copy(alpha = 0.36f),
                                1.0f to Color.Black.copy(alpha = 0.84f)
                            )
                        )
                    )
            )

            // Lower-left title & optional episode subtitle (clear of MinimalGlassOverlay's center spinner)
            if (title.isNotBlank() || !episodeSubtitle.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 52.dp, end = 52.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (title.isNotBlank()) {
                        Text(
                            text = title,
                            color = Color.White.copy(alpha = 0.96f),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!episodeSubtitle.isNullOrBlank()) {
                        Text(
                            text = episodeSubtitle,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Whisper-thin 2dp progress bar along the bottom edge
            LinearProgressIndicator(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(2.dp),
                color = Color.White.copy(alpha = 0.78f),
                trackColor = Color.White.copy(alpha = 0.14f)
            )
        }
    }
}

/**
 * SurfaceView size (dp) for Media3. Fit / 16:9 / 2.35:1 letterbox inside the screen, Fill crops (overflows,
 * clipped by the parent). Null until the decoder reports a video size.
 */
internal fun media3VideoSize(state: PlayerUiState, boxW: Float, boxH: Float): Pair<Float, Float>? {
    if (state.videoWidth <= 0 || state.videoHeight <= 0 || boxW <= 0f || boxH <= 0f) return null
    val videoAspect = state.videoWidth * state.pixelAspectRatio / state.videoHeight
    val target = when (state.aspectMode) {
        "16:9" -> 16f / 9f
        "2.35:1" -> 2.35f
        else -> videoAspect
    }
    val boxAspect = boxW / boxH
    val fill = state.aspectMode == "Fill"
    val widthBound = if (fill) target < boxAspect else target > boxAspect
    return if (widthBound) boxW to boxW / target else boxH * target to boxH
}

/**
 * Chroma-weighted average of the frame, then pushed into a luminous pastel band so it reads as a
 * subtle tint on dark obsidian glass. Near-grey or black frames return the neutral accent.
 */
private fun moodAccentFrom(bitmap: Bitmap): Color {
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    var r = 0.0; var g = 0.0; var b = 0.0; var wSum = 0.0; var maxChroma = 0
    for (px in pixels) {
        val pr = (px shr 16) and 0xFF
        val pg = (px shr 8) and 0xFF
        val pb = px and 0xFF
        val chroma = maxOf(pr, pg, pb) - minOf(pr, pg, pb)
        if (chroma > maxChroma) maxChroma = chroma
        val w = chroma + 8.0
        r += pr * w; g += pg * w; b += pb * w; wSum += w
    }
    if (wSum <= 0.0 || maxChroma < 24) return DefaultMoodAccent
    val hsl = FloatArray(3)
    ColorUtils.RGBToHSL((r / wSum).toInt(), (g / wSum).toInt(), (b / wSum).toInt(), hsl)
    hsl[1] = (hsl[1] * 1.15f).coerceIn(0.22f, 0.55f)
    hsl[2] = 0.76f
    return Color(ColorUtils.HSLToColor(hsl))
}

/**
 * Parses Google TV "Watch Next" deep-link URIs of the form `glassplayer://detail/<mediaType>/<tmdbId>`
 * (e.g. `glassplayer://detail/movie/157336` -> `"movie" to 157336`, `glassplayer://detail/tv/95396` -> `"tv" to 95396`).
 * Pure Kotlin so it runs cleanly in JVM unit tests without Android URI mocks.
 */
fun parseGlassDeepLink(uriString: String?): Pair<String, Int>? {
    val trimmed = uriString?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val prefix = "glassplayer://"
    if (!trimmed.startsWith(prefix, ignoreCase = true)) return null
    val rest = trimmed.substring(prefix.length)
        .substringBefore('?')
        .substringBefore('#')
        .trimEnd('/')
    val parts = rest.split('/')
    if (parts.size != 3) return null
    if (!parts[0].equals("detail", ignoreCase = true)) return null
    val mediaType = parts[1].lowercase()
    if (mediaType != "movie" && mediaType != "tv") return null
    val tmdbId = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return mediaType to tmdbId
}

private fun isAndroidTv(context: Context): Boolean {
    if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
    val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    return uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
}

private val SUPPORTED_AUTO_SUB_LANGS = setOf("en", "ar", "es", "fr", "de", "tr", "hi")

private fun canonicalPreferredSubtitleLang(rawLang: String?): String? {
    val norm = normalizedLang(rawLang)
    if (norm.isBlank()) return null
    val code = LANGUAGE_OPTIONS.firstOrNull { norm in it.aliases }?.code ?: norm
    return code.takeIf { it in SUPPORTED_AUTO_SUB_LANGS }
}

private fun matchSubtitleTrackForLanguage(
    tracks: List<MediaTrack>,
    preferredLang: String
): MediaTrack? {
    val norm = normalizedLang(preferredLang)
    if (norm.isBlank() || norm == "off" || tracks.isEmpty()) return null
    val aliases = languageAliases(setOf(norm)) + norm
    return tracks.firstOrNull { !it.forced && normalizedLang(it.lang) in aliases }
        ?: tracks.firstOrNull { normalizedLang(it.lang) in aliases }
}

private fun resolveLocalSrtFile(rawUriOrPath: String?): File? {
    val raw = rawUriOrPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val path = if (raw.startsWith("file://", ignoreCase = true)) {
        runCatching { Uri.parse(raw).path }.getOrNull()
    } else if (!raw.contains("://")) {
        raw
    } else {
        null
    } ?: return null
    return File(path).takeIf { it.exists() && it.isFile }
}
