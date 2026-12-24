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
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import com.glassplayer.tv.hub.ui.HubMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.ColorUtils
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.NowPlayingSnapshot
import com.glassplayer.tv.hub.data.PassthroughMode
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.WatchPartyState
import java.io.File
import com.glassplayer.tv.hub.ui.GlassHubNavHost
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import com.glassplayer.tv.hub.ui.HubRoute
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.HubStroke
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.VoiceAliasDecision
import com.glassplayer.tv.hub.ui.VoiceAliasGuard
import com.glassplayer.tv.hub.ui.dismissVoiceImpl
import com.glassplayer.tv.hub.ui.isDedicatedVoiceHardwareKeyCode
import com.glassplayer.tv.hub.ui.saveFrameRateOverride
import com.glassplayer.tv.hub.ui.scrobbleLifecycle
import com.glassplayer.tv.hub.ui.stageNextProgress
import com.glassplayer.tv.hub.ui.upNextLabel
import com.glassplayer.tv.hub.ui.shouldHandleVoiceShortcutKey
import com.glassplayer.tv.hub.versions.episodeSubtitleLine
import com.glassplayer.tv.hub.versions.labelLangOf
import com.glassplayer.tv.hub.versions.rememberLabelLang
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.VoiceSessionState
import com.glassplayer.tv.hub.voice.VoicePressLog
import com.glassplayer.tv.hub.voice.VoicePressSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private const val KEY_CONSUMED_LINK = "consumed_deep_link"

// Stand-ins so PlayerScreen can collect the same flows whether or not the Hub is alive.
private val NoHubStreams: StateFlow<List<ScraperStream>> = MutableStateFlow(emptyList())
private val NoHubWatchParty: StateFlow<WatchPartyState> = MutableStateFlow(WatchPartyState())
private val NoHubViewModel: StateFlow<HubViewModel?> = MutableStateFlow(null)

class MainActivity : ComponentActivity() {

    private var activeEngine: PlayerEngine? = null
    private var activeHubViewModel: HubViewModel? = null
    private var hubHolder: HubViewModelHolder<HubViewModel>? = null
    private var isActivityStarted: Boolean = false
    private var lastStarVoiceIntentElapsedMs: Long = 0L
    private var activeHubVoiceLauncher: (() -> Unit)? = null
    private var activeHubProgressFlush: (() -> Unit)? = null
    private var pendingSourceSwitchHandoff: Pair<String, EngineHandoff>? = null
    private val deepLinks = DeepLinkInbox()
    private val pendingVoiceLaunchState = mutableStateOf(false)
    private var isInPipMode by mutableStateOf(false)
    private val prefs by lazy { PlayerPrefs(this) }
    private val transportSession = PlaybackMediaSession(lifecycle) // observes start/stop/destroy itself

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

    /** Keeps the system splash up until the Hub view model is built off-thread (or the player mode composes). */
    @Volatile
    private var splashHold = true

    /** True while hub content is composed but its view model is not yet published. */
    private var hubStartupPending = false

    /** ACTION_MAIN received during that window; replayed once the view model is ready. */
    private var pendingStarVoiceIntent: Intent? = null

    private val uiModeWindow by lazy { AndroidUiModeWindow(window) }; private val splashHandler = Handler(android.os.Looper.getMainLooper())
    private val splashSafetyRunnable = Runnable { splashHold = false }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition { splashHold }
        // Safety net: never hold the splash if the hub never reports ready.
        splashHandler.postDelayed(splashSafetyRunnable, 2500L)
        super.onCreate(savedInstanceState)
        hideSystemUi()
        lifecycle.addObserver(voiceAliasResumeObserver)
        deepLinks.restore(savedInstanceState?.getString(KEY_CONSUMED_LINK), intent)
        renderIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CONSUMED_LINK, deepLinks.consumedUri)
    }

    // Voice is triggered only by the launcher alias, never by a URI: this Activity is exported, so
    // any app or web link could otherwise open the mic.
    private fun isVoiceLauncherIntent(intent: Intent?): Boolean =
        isVoiceLauncherComponent(intent?.component?.className)

    private var deferredVoiceAliasAtMs: Long? = null

    private fun isVoiceAliasForeground(): Boolean =
        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    private fun isProfilePickerBlocking(): Boolean {
        val vm = activeHubViewModel ?: return false
        return vm.currentRoute.value == HubRoute.Profiles || vm.showProfilePickerOnLaunch.value
    }

    /** Bumped on every pause so a queued alias launch from an earlier foreground is invalidated. */
    private var voiceAliasEpoch = 0

    private fun decideVoiceAlias(nowMs: Long): VoiceAliasDecision = VoiceAliasGuard.decide(
        isForeground = isVoiceAliasForeground(),
        pickerLocked = isProfilePickerBlocking(),
        nowMs = nowMs,
        lastStartMs = lastStarVoiceIntentElapsedMs.takeIf { it > 0L }
    )

    /** Cold-start path (NavHost): same RESUMED/picker/debounce guard; a not-yet-resumed launch is deferred. */
    private fun coldStartVoiceAliasAllowed(): Boolean {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        return when (decideVoiceAlias(nowMs).also { VoicePressLog.default.log(VoicePressSource.ALIAS, VoicePressLog.aliasOutcome(it, isProfilePickerBlocking()) ?: "started") }) {
            VoiceAliasDecision.START -> {
                lastStarVoiceIntentElapsedMs = nowMs
                deferredVoiceAliasAtMs = null
                true
            }
            VoiceAliasDecision.DEFER_UNTIL_RESUMED -> {
                deferredVoiceAliasAtMs = nowMs
                false
            }
            VoiceAliasDecision.DROP -> false
        }
    }

    private fun handleVoiceAliasLaunch(deferredSinceMs: Long?) {
        val nowMs = android.os.SystemClock.elapsedRealtime()
        when (decideVoiceAlias(nowMs).also { d -> VoicePressLog.aliasOutcome(d, isProfilePickerBlocking())?.let { VoicePressLog.default.log(VoicePressSource.ALIAS, it) } }) {
            VoiceAliasDecision.DROP -> deferredVoiceAliasAtMs = null
            VoiceAliasDecision.DEFER_UNTIL_RESUMED -> deferredVoiceAliasAtMs = deferredSinceMs ?: nowMs
            VoiceAliasDecision.START -> {
                deferredVoiceAliasAtMs = null
                val previousStampMs = lastStarVoiceIntentElapsedMs
                lastStarVoiceIntentElapsedMs = nowMs
                val requestEpoch = voiceAliasEpoch
                window.decorView.post {
                    // Re-check at the actual launch boundary: pause, picker or another launch may have intervened.
                    if (!VoiceAliasGuard.shouldLaunchAtBoundary(
                            isResumed = isVoiceAliasForeground(),
                            pickerLocked = isProfilePickerBlocking(),
                            requestEpoch = requestEpoch,
                            currentEpoch = voiceAliasEpoch,
                            requestStampMs = nowMs,
                            currentStampMs = lastStarVoiceIntentElapsedMs
                        )
                    ) return@post VoicePressLog.default.log(VoicePressSource.ALIAS, VoicePressLog.boundaryDrop(isVoiceAliasForeground(), isProfilePickerBlocking(), requestEpoch == voiceAliasEpoch))
                    val launcher = activeHubVoiceLauncher
                    if (launcher != null) {
                        VoicePressLog.default.log(VoicePressSource.ALIAS, "started")
                        launcher.invoke()
                    } else {
                        // Hub not composed yet: hand over to the cold-start path, which re-applies the guard.
                        lastStarVoiceIntentElapsedMs = previousStampMs
                        pendingVoiceLaunchState.value = true
                    }
                }
            }
        }
    }

    /** Consumes a deferred alias only once the lifecycle has really reached RESUMED (after onResume returns). */
    private val voiceAliasResumeObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
            deferredVoiceAliasAtMs?.let { since ->
                deferredVoiceAliasAtMs = null
                if (VoiceAliasGuard.isDeferredFresh(since, android.os.SystemClock.elapsedRealtime())) {
                    handleVoiceAliasLaunch(deferredSinceMs = since)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isVoiceLauncherIntent(intent)) {
            handleVoiceAliasLaunch(deferredSinceMs = null)
            return
        }
        val deepLink = parseGlassDeepLink(intent.dataString)
        if (deepLink != null && activeHubViewModel != null) {
            deepLinks.receive(deepLink, intent)
            return
        }
        // Pressing Google TV's Customizable Star button (when mapped to "Open GlassPlayer")
        // while GlassPlayer is already in the foreground delivers ACTION_MAIN with null data
        // without calling onStop(). Trigger GlassPlayer's Voice Mic cleanly without tearing down
        // playback or recreating Compose content.
        if (intent.action == Intent.ACTION_MAIN && intent.data == null) {
            val vm = activeHubViewModel
            if (vm != null) {
                handleStarVoiceIntent(intent, vm)
                return
            }
            if (hubStartupPending) {
                // Hub view model is still being built off-thread: replay once it is ready instead of
                // re-running setContent (which would cancel the build) and losing the voice request.
                pendingStarVoiceIntent = intent.also { VoicePressLog.default.log(VoicePressSource.STAR, "deferred") }
                return
            }
        }
        pendingSourceSwitchHandoff = null
        activeEngine?.let { old ->
            old.detachSurface()
            old.release()
        }
        activeEngine = null
        renderIntent(intent)
    }

    /** ACTION_MAIN (Star button) while the hub is up: trigger the Voice Mic without touching playback. */
    private fun handleStarVoiceIntent(intent: Intent, vm: HubViewModel) {
        val route = vm.currentRoute.value
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        val voiceFree = vm.voiceState.value.let { it == VoiceSessionState.Idle || it is VoiceSessionState.Error }
        val outcome = VoicePressLog.starOutcome(isActivityStarted, launchedFromHistory, route == HubRoute.Profiles, voiceFree, nowMs - lastStarVoiceIntentElapsedMs)
        VoicePressLog.default.log(VoicePressSource.STAR, outcome)
        if (outcome == "started") {
            lastStarVoiceIntentElapsedMs = nowMs
            window.decorView.post {
                // Stopped since the press: the recorder must not open in the background.
                if (!isActivityStarted) return@post VoicePressLog.default.log(VoicePressSource.STAR, "not_started")
                val launcher = activeHubVoiceLauncher
                if (launcher != null) {
                    launcher.invoke()
                } else {
                    vm.prepareAndLaunchSystemVoice()
                }
            }
        }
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

    private fun isAllowedExternalMediaUri(rawUri: String?): Boolean {
        if (rawUri.isNullOrBlank()) return false
        val parsed = runCatching { Uri.parse(rawUri.trim()) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase() ?: return false
        if (scheme !in setOf("http", "https", "content", "file")) return false
        if (scheme == "content") {
            val ownFileProviderAuthority = "${packageName.lowercase()}.fileprovider"
            if (parsed.authority?.lowercase() == ownFileProviderAuthority) return false
        }
        if (scheme == "file" && isBlockedInternalFileUri(rawUri)) return false
        return true
    }

    private fun renderIntent(intent: Intent?) {
        pendingStarVoiceIntent = null
        val isVoiceDeepLink = isVoiceLauncherIntent(intent)
        if (isVoiceDeepLink) {
            pendingVoiceLaunchState.value = true
        }
        val deepLink = parseGlassDeepLink(intent?.dataString)
        if (deepLink != null && intent != null) {
            deepLinks.receive(deepLink, intent)
        }
        val rawMediaUrl = if (deepLink == null && !isVoiceDeepLink) intent?.data?.toString().orEmpty() else ""
        val mediaUrl = if (rawMediaUrl.isBlank()) {
            ""
        } else if (!isAllowedExternalMediaUri(rawMediaUrl)) {
            android.util.Log.w("GlassPlayerIntent", "Blocked disallowed external URI in ACTION_VIEW")
            ""
        } else {
            rawMediaUrl
        }
        UiDisplayMode.attach(uiModeWindow, playerOnly = mediaUrl.isNotBlank())

        // External VIEW playback is timed too: title is the last path segment only (never host, query or full URI).
        // A new VIEW intent always gets a fresh t0 (begin, not beginIfIdle) so a superseded clip is never attributed to this one.
        if (mediaUrl.isNotBlank()) {
            @Suppress("DEPRECATION")
            val viewStartPosMs = (intent?.extras?.get("position") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            GPStartup.begin("intent", startupTitleFromUri(mediaUrl), viewStartPosMs)
        }

        android.util.Log.i("GlassPlayerIntent", "Extra keys: ${intent?.extras?.keySet().orEmpty()}")

        val rawTitles = listOf(
            intent?.getStringExtra("title"),
            intent?.getStringExtra(Intent.EXTRA_TITLE),
            intent?.getStringExtra("name"),
            intent?.getStringExtra("filename"),
            intent?.getStringExtra("video_title"),
            intent?.getStringExtra("org.videolan.vlc.title")
        )
        val title = rawTitles.map { cleanTitle(it) }.firstOrNull { it.isNotBlank() }.orEmpty()

        @Suppress("DEPRECATION")
        val startPosMs = (intent?.extras?.get("position") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L

        val subs = mutableListOf<String>()
        intent?.getStringExtra("subtitles_location")?.let { subs.add(it) }
        intent?.getStringArrayExtra("subs")?.let { subs.addAll(it) }
        @Suppress("DEPRECATION")
        intent?.getParcelableArrayExtra("subs")?.forEach { item ->
            if (item is Uri) subs.add(item.toString())
        }
        val safeSubs = subs.distinct().filter { isAllowedExternalMediaUri(it) }
        val mimeType = intent?.type

        if (mediaUrl.isBlank()) {
            // Hub mode: the holder is activity-scoped and survives re-renders; start() is once-only.
            // Store/profile/keystore I/O in HubViewModel's initialisers is built off the main thread
            // while the splash is held, with a main-thread fallback if that fails.
            val holder = hubHolder ?: HubViewModelHolder(
                factory = { HubViewModel(applicationContext) },
                close = { it.close() },
                onBuildFailed = { e ->
                    android.util.Log.w("GlassPlayerStartup", "Off-thread HubViewModel failed; building on main", e)
                }
            ).also { hubHolder = it }
            hubStartupPending = activeHubViewModel == null
            holder.start()
        } else {
            hubStartupPending = false
        }

        val launchKey = Any()
        setContent {
            com.glassplayer.tv.hub.ui.ScreenFit(launchKey) {
                if (mediaUrl.isNotBlank()) {
                    // External Player Mode (Stremio, Kodi, File Managers via ACTION_VIEW) — 100% intact
                    val request = remember(mediaUrl) {
                        MediaRequest(
                            mediaUrl, title, mimeType, safeSubs,
                            hdrTag = contentHdrTagOf(null, mediaUrl, *rawTitles.toTypedArray())
                        )
                    }
                    val extBridgeRef = remember(mediaUrl) {
                        java.util.concurrent.atomic.AtomicReference<LivePlayerBridge?>(null)
                    }
                    LaunchedEffect(Unit) { splashHold = false }
                    val extHubHolder = hubHolder
                    LaunchedEffect(mediaUrl) {
                        // A VM that finishes building during external playback must not start a second LAN server.
                        if (extHubHolder != null) {
                            extHubHolder.state.collect { it?.stopLanConfigServer() }
                        }
                    }
                    DisposableEffect(mediaUrl) {
                        val existingHub = activeHubViewModel
                        if (existingHub == null) {
                            // The hub VM may outlive its composition (holder-owned): free the LAN port first.
                            hubHolder?.current?.stopLanConfigServer()
                        }
                        val server = if (existingHub == null) {
                            startInBackground(start = { it.start() }, stop = { it.stop() }, create = {
                                LanConfigServer(
                                    keyStore = SecureKeyStore(applicationContext),
                                    requireSessionToken = true, diagnosticsHidden = { com.glassplayer.tv.hub.data.ProfileStore(applicationContext, SecureKeyStore(applicationContext)).getActiveProfile().isKids },
                                    nowPlayingProvider = {
                                        val b = extBridgeRef.get() ?: return@LanConfigServer null
                                        NowPlayingSnapshot(
                                            title = b.getTitle().ifBlank { title.takeUnless { com.glassplayer.tv.hub.data.ProfileStore(applicationContext, SecureKeyStore(applicationContext)).getActiveProfile().isKids }.orEmpty() }, // blank: the page words it itself
                                            subtitle = com.glassplayer.tv.hub.ui.phoneReplyContext(applicationContext).getString(R.string.phone_external_stream),
                                            positionMs = b.getPositionMs().coerceAtLeast(0L),
                                            durationMs = b.getDurationMs().coerceAtLeast(0L),
                                            isPaused = b.isPaused(),
                                            nightMode = b.isNightMode()
                                        )
                                    },
                                    onRemoteCommand = { cmd, value ->
                                        val b = extBridgeRef.get() ?: return@LanConfigServer Result.failure(
                                            IllegalStateException(com.glassplayer.tv.hub.ui.phoneReplyContext(applicationContext).getString(R.string.phone_nothing_playing))
                                        )
                                        when (cmd.lowercase()) {
                                            "play_pause" -> {
                                                withContext(Dispatchers.Main.immediate) { b.togglePause() }
                                                Result.success(com.glassplayer.tv.hub.ui.phoneReplyContext(applicationContext).getString(R.string.phone_toggled_playback))
                                            }
                                            "seek_rel" -> {
                                                val deltaSec = value?.toLongOrNull() ?: 0L
                                                withContext(Dispatchers.Main.immediate) { b.seekRelativeMs(deltaSec * 1000L) }
                                                Result.success(com.glassplayer.tv.hub.ui.phoneReplyContext(applicationContext).getString(R.string.phone_seeked, "${if (deltaSec >= 0) "+" else ""}${deltaSec}s"))
                                            }
                                            "what_said" -> {
                                                withContext(Dispatchers.Main.immediate) { b.triggerWhatDidTheySay() }
                                                Result.success(com.glassplayer.tv.hub.ui.phoneReplyContext(applicationContext).getString(R.string.phone_rewound_subs))
                                            }
                                            "night_mode" -> {
                                                withContext(Dispatchers.Main.immediate) { b.toggleNightMode() }
                                                Result.success(com.glassplayer.tv.hub.ui.phoneReplyContext(applicationContext).getString(R.string.phone_toggled_night))
                                            }
                                            else -> Result.failure(IllegalArgumentException(com.glassplayer.tv.hub.ui.phoneReplyContext(applicationContext).getString(R.string.phone_unknown_command, cmd)))
                                        }
                                    }
                                )
                            })
                        } else {
                            null
                        }
                        onDispose {
                            extBridgeRef.set(null)
                            existingHub?.setLivePlayerBridge(null)
                            server?.close()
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
                    val pendingLink = deepLinks.pending
                    val initialDeepLink = pendingLink?.link
                    val initialVoiceLaunch by remember { pendingVoiceLaunchState }
                    LaunchedEffect(initialDeepLink) {
                        if (initialDeepLink != null) {
                            android.util.Log.i("GlassPlayerDeepLink", "Pending Watch Next deep link: $initialDeepLink")
                        }
                    }
                    // Store/profile/keystore file I/O in HubViewModel's initialisers must not run on the
                    // main thread before the first frame: build it on Default while the splash is held.
                    // If off-thread construction fails for any reason, fall back to the old main-thread build.
                    // The activity-scoped holder is the sole owner of the VM's lifetime (builds, closes);
                    // composition only observes it.
                    val holder = hubHolder
                    val observedHubViewModel by (holder?.state ?: NoHubViewModel).collectAsState()
                    val hubViewModel = observedHubViewModel
                    if (hubViewModel != null) {
                    DisposableEffect(hubViewModel) {
                        activeHubViewModel = hubViewModel
                        // Idempotent: resumes the hub LAN server after an external-player -> hub round trip.
                        hubViewModel.startLanConfigServer()
                        hubStartupPending = false
                        splashHold = false
                        pendingStarVoiceIntent?.let { pending ->
                            pendingStarVoiceIntent = null
                            handleStarVoiceIntent(pending, hubViewModel)
                        }
                        onDispose {
                            // Never close here: HubViewModelHolder is the only owner of the lifetime.
                            if (activeHubViewModel === hubViewModel) activeHubViewModel = null
                        }
                    }
                    GlassHubNavHost(
                        viewModel = hubViewModel,
                        initialDeepLink = initialDeepLink,
                        onConsumeDeepLink = { pendingLink?.let(deepLinks::consume) },
                        initialVoiceLaunch = initialVoiceLaunch,
                        onConsumeVoiceLaunch = { pendingVoiceLaunchState.value = false },
                        voiceAliasLaunchAllowed = { coldStartVoiceAliasAllowed() },
                        onRegisterVoiceLauncher = { launcher -> activeHubVoiceLauncher = launcher },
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
                                nextEpisodeLabel = session.upNextLabel(this@MainActivity),
                                onPlayNextEpisode = if (session.nextEpisode != null) ({ onPlayNextEpisode(false) }) else null,
                                externalSkipSegments = externalSkipSegments,
                                onlineSubtitles = onlineSubtitles,
                                isSearchingOnlineSubtitles = isSearchingOnlineSubtitles,
                                onSearchOnlineSubtitles = onSearchOnlineSubtitles,
                                onSearchOnlineSubtitlesForLang = superpowers.onSearchOnlineSubtitlesForLang,
                                onSelectOnlineSubtitle = onSelectOnlineSubtitle,
                                initialPlaybackSpeed = session.initialPlaybackSpeed,
                                initialSubDelaySec = session.initialSubDelaySec,
                                initialFrameRateOverride = session.initialFrameRateOverride,
                                onFrameRateOverrideChanged = { activeHubViewModel?.saveFrameRateOverride(session, it) },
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
                                onPlaybackNetworkError = superpowers.onPlaybackNetworkError,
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
        initialFrameRateOverride: TitleFrameRateOverride = TitleFrameRateOverride.AUTO,
        onFrameRateOverrideChanged: ((TitleFrameRateOverride) -> Unit)? = null,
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
        onPlaybackNetworkError: ((String, Int, Long) -> Unit)? = null,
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
                ?.takeIf { hubSession != null && activeHubViewModel?.playerActions?.takeSwitch(hubSession.playbackId) == true }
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
                    frameRateOverride = initialFrameRateOverride,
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
        var isEngineSwitching by remember(request) { mutableStateOf(false) }
        // Mode + deadline live in the VM-owned clock so Next Episode / Change Source don't reset them.
        val sleepClock = remember { activeHubViewModel?.sleepTimerClock ?: SleepTimerClock() }
        var sleepTimerMode by remember { mutableStateOf(sleepClock.mode) }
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
        val kidsViewer = com.glassplayer.tv.hub.ui.LocalKidsViewer.current

        // Detaches the old engine's surface and releases it first (preventing MediaCodec/libmpv
        // native Surface contention and MPVLib singleton races), then starts the target engine
        // at the same position with the same speed and track languages.
        fun switchEngine(kind: String, handoff: EngineHandoff, toast: String) {
            android.util.Log.i("GlassPlayerEngine", "Switching to $kind (${handoff.toLogSummary()})")
            isEngineSwitching = true
            activeEngine?.let { old ->
                old.detachSurface()
                old.release()
            }
            activeEngine = null
            session = EngineSession(session.id + 1, kind, handoff)
            engineToast = toast
            engineToastNonce++
        }

        val exitProbe = remember(request) { EngineExitProbe<PlayerEngine>() }
        // Keyed on request too: a new request can rebuild an EngineSession equal to the previous one
        val engine: PlayerEngine = remember(request, session) {
            val s = session
            // Detach surface & release any prior engine BEFORE creating a new one so MediaCodec
            // never holds the native Surface while libmpv calls eglCreateWindowSurface, and two
            // MpvEngine instances never race on the process-wide MPVLib singleton.
            activeEngine?.let { old ->
                old.detachSurface()
                old.release()
            }
            activeEngine = null
            when (s.kind) {
                ENGINE_MPV -> MpvEngine(applicationContext, request, s.handoff)
                else -> Media3Engine(applicationContext, request, s.handoff) { handoff ->
                    switchEngine(ENGINE_MPV, handoff, getString(R.string.player_toast_enhanced))
                }
            }.also { activeEngine = it; exitProbe.attach(it) }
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
                exitProbe.capture(
                    engine,
                    runCatching { engine.getPositionMs() }.getOrDefault(0L),
                    runCatching { engine.getDurationMs() }.getOrDefault(0L)
                )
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

        val exitPlayer: () -> Unit = { pendingSourceSwitchHandoff = null; onExitEngine(engine) } // Back and STOP
        // uiState has position zeroed so this whole screen doesn't recompose on every tick.
        val engineState = engine.state.collectAsState()
        val uiState by remember(engineState) { playbackChromeState(engineState) }
        val playbackPosition = remember(engineState) { playbackPositionState(engineState) }
        val presented by rememberUpdatedState(rememberPresentedPlayback(uiState, hubSession)) // Kids text only
        transportSession.Effect(engine, { isEngineSwitching }, exitPlayer) { presented.outgoing(it) }

        // Bound with the engine, so a late error still names the playback that raised it
        val reportNetworkError = remember(engine) { onPlaybackNetworkError }
        LaunchedEffect(engine, uiState.errorCode) {
            // Read the engine's own state: collectAsState can briefly hold the previous engine's value
            val code = engine.state.value.errorCode ?: return@LaunchedEffect
            reportNetworkError?.invoke(request.url, code, engine.getPositionMs())
        }

        val keepScreenOn = shouldKeepScreenOn(uiState.isPaused, uiState.hasEnded, uiState.errorMessage)
        DisposableEffect(keepScreenOn) {
            if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }

        LaunchedEffect(engine, uiState.videoWidth, uiState.errorMessage, uiState.hasEnded) {
            if (isEngineSwitching && (uiState.videoWidth > 0 || !uiState.errorMessage.isNullOrBlank() || uiState.hasEnded)) {
                isEngineSwitching = false
            }
        }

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
                val offsetText = if (currentAudioDelayMs == 0) getString(R.string.player_in_sync)
                else formatPlainAudioSync(currentAudioDelayMs / 1000.0, audioWords())
                getString(R.string.player_dual_stream, offsetText)
            } else {
                AudioSyncHelper.formatAutoSyncBadge(detectedOutputType, currentAudioDelayMs, audioWords())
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
                                "${audioWords().outputName(nextType)}${com.glassplayer.tv.hub.versions.listSeparator(labelLangOf(this@MainActivity))}${formatPlainAudioSync(restoredMs / 1000.0, audioWords())}"
                            )
                            return
                        }
                    }
                    engineToast = if (restoredMs == 0) {
                        getString(R.string.player_badge_output_in_sync, audioWords().outputName(nextType))
                    } else {
                        getString(R.string.player_badge_auto_sync, audioWords().outputName(nextType), formatPlainAudioSync(restoredMs / 1000.0, audioWords()))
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

        // activeHubViewModel is a plain var that the Hub nulls on dispose. Collect unconditionally:
        // skipping a composable call shifts the slot table and crashes the next remember.
        val hubVmForFlows = activeHubViewModel
        val vmAvailableStreams by (hubVmForFlows?.currentAvailableStreams ?: NoHubStreams).collectAsState()
        val vmWatchPartyRoomCode by (hubVmForFlows?.watchPartyState ?: NoHubWatchParty).collectAsState()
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
        val externalAudioCandidatePairs = remember(externalAudioCandidatesById, activeStreamTitle, kidsViewer) {
            externalAudioCandidatesById.map { (id, stream) ->
                id to com.glassplayer.tv.hub.ui.kidsAudioLabel(kidsViewer, StreamRanker.formatAudioUpgradeLabel(stream, activeStreamTitle), getString(R.string.player_neutral_audio, externalAudioCandidatesById.indexOfFirst { it.first == id } + 1))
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
                    formatPlainAudioSync(clampedMs / 1000.0, audioWords())
                )
            }
        }

        val latestRequestState = rememberUpdatedState(request)
        val latestSourceIdState = rememberUpdatedState(activeSourceId)

        fun selectExternalAudio(stream: ScraperStream) {
            val vm = activeHubViewModel ?: return
            if (isMergingExternalAudio) return
            val label = StreamRanker.formatAudioUpgradeLabel(stream, activeStreamTitle) // raw: the engine keeps it
            val neutral = getString(R.string.player_neutral_audio, externalAudioCandidatesById.indexOfFirst { it.second === stream } + 1)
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
                        engineToast = getString(R.string.player_toast_audio_load_failed)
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
                                engineToast = getString(R.string.player_toast_audio_upgraded, presented.shown(label, neutral))
                                engineToastNonce++
                            } else {
                                engineToast = getString(R.string.player_toast_audio_attach_failed)
                                engineToastNonce++
                            }
                        } else {
                            activeExternalAudioLabel = label
                            val h = curEngine.handoff().copy(
                                externalAudioUrl = resolvedUrl,
                                externalAudioLabel = label
                            )
                            switchEngine(ENGINE_MPV, h, getString(R.string.player_toast_audio_upgraded, presented.shown(label, neutral)))
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("GlassPlayerDualAudio", "External audio merge failed", e)
                    if (latestRequestState.value === startRequest && latestSourceIdState.value == startSourceId) {
                        engineToast = getString(R.string.player_toast_audio_load_failed)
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
            engineToast = getString(R.string.player_toast_original_audio)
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
            vm.triggerSmartLights("play", presented.outgoing(hubSession?.request?.title ?: request.title))
        }
        var lastSyncedPaused by remember(engine) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(uiState.isPaused) {
            val prev = lastSyncedPaused
            lastSyncedPaused = uiState.isPaused
            if (prev != null && prev != uiState.isPaused) {
                activeHubViewModel?.broadcastWatchPartyPlayback(
                    action = if (uiState.isPaused) "pause" else "play",
                    positionSec = engine.state.value.positionSec,
                    title = presented.outgoing(hubSession?.request?.title ?: request.title)
                )
            }
        }
        val latestSeekTitle by rememberUpdatedState(presented.outgoing(hubSession?.request?.title ?: request.title))
        LaunchedEffect(engine) {
            var prev = -1.0
            engine.state.collect { live ->
                val cur = live.positionSec
                if (prev >= 0.0 && kotlin.math.abs(cur - prev) >= 4.0) {
                    activeHubViewModel?.broadcastWatchPartyPlayback(
                        action = "seek",
                        positionSec = cur,
                        title = latestSeekTitle
                    )
                }
                prev = cur
            }
        }
        DisposableEffect(request) {
            val own = presented // this request's catalogue title; the viewer is still read at disposal
            onDispose {
                activeHubViewModel?.triggerSmartLights("stop", own.outgoing(hubSession?.request?.title ?: request.title))
            }
        }
        val effectivePrefSubLang = preferredShowSubLang?.takeIf { it.isNotBlank() } ?: preferredSubtitleLang
        val latestAiChapters by rememberUpdatedState(aiChapters)
        val effectiveNextLabel = nextEpisodeLabel ?: hubSession?.upNextLabel(this@MainActivity)
        val effectivePlayNext: (() -> Unit)? = onPlayNextEpisode?.let { playNext ->
            {
                val posMs = engine.getPositionMs()
                val durMs = engine.getDurationMs()
                // Manual Next mid-episode must not mark it watched; only past the completion threshold.
                // Staged, not saved: stored progress changes only once the next episode resolves.
                hubSession?.let {
                    activeHubViewModel?.stageNextProgress(it, posMs, durMs, nextPressMarksComplete(posMs, durMs, engine.state.value.hasEnded))
                }
                playNext()
            }
        }

        fun toggleNightMode() {
            val next = !engine.state.value.nightMode
            // Shared rule (AudioDspGate): restart whenever the sink must change; explicit ON + active
            // passthrough keeps the bitstream (only Dim Subs applies, and the sheet says so).
            val before = resolvePassthroughFormats(this@MainActivity, prefs)
            val after = resolvePassthroughFormats(this@MainActivity, prefs, lateNight = next)
            if (AudioDspGate.lateNightNeedsRestart(
                    isMedia3 = engine.engineName == ENGINE_MEDIA3,
                    mode = prefs.passthroughMode,
                    dialogueBoost = prefs.dialogueBoost,
                    resolvedBefore = before,
                    resolvedAfter = after
                )
            ) {
                prefs.nightMode = next
                switchEngine(engine.engineName, engine.handoff(), getString(SettingsFocusPolicy.lateNightToastRes(next)))
            } else {
                engine.setNightMode(next)
                engineToast = getString(SettingsFocusPolicy.lateNightToastRes(next))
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
                    engineToast = getString(R.string.player_toast_rewound_subs)
                } else {
                    engineToast = getString(R.string.player_toast_rewound)
                }
            } else if (tempSubActive) {
                tempSubAutoOffNonce++
                engineToast = getString(R.string.player_toast_rewound_subs)
            } else {
                engineToast = getString(R.string.player_toast_rewound)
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
                if (hubSession != null && activeHubViewModel?.playerActions?.takeReplay(hubSession.playbackId) != true) return@LaunchedEffect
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

        PlayerAutoTrackSelectionEffect(
            request = request,
            engine = engine,
            activeEngineProvider = { activeEngine },
            uiState = uiState,
            prefs = prefs,
            hubSession = hubSession,
            hubViewModel = activeHubViewModel,
            preferredShowAudioLang = preferredShowAudioLang,
            preferredShowSubsOff = preferredShowSubsOff,
            preferredShowSubLang = preferredShowSubLang,
            onAutoRescueMissingSubtitles = onAutoRescueMissingSubtitles,
            onExternalSrtResolved = { activeExternalSrtFile = it },
            onShowToast = { msg ->
                engineToast = msg
                engineToastNonce++
            }
        )

        FamilySkipRuntimeEffect(
            request = request,
            engine = engine,
            engineState = engineState,
            prefs = prefs,
            audioManager = audioManager,
            activeExternalSrtFile = activeExternalSrtFile,
            onShowToast = { msg ->
                engineToast = msg
                engineToastNonce++
            }
        )

        PlaceholderClipAutoSkipEffect(
            requestUrl = request.url,
            hubSession = hubSession,
            uiState = uiState,
            onPlaceholderClipDetected = { url, dur ->
                activeHubViewModel?.onSuspectedPlaceholderClip(url, dur)
            }
        )

        // Register LivePlayerBridge for mid-movie Star AI / Scene-Jump and Phone Second-Screen Remote
        DisposableEffect(engine, onLivePlayerBridgeChanged) {
            val bridge = LivePlayerBridge(
                getPositionMs = { engine.getPositionMs() },
                getDurationMs = { engine.getDurationMs() },
                isPaused = { engine.state.value.isPaused },
                isNightMode = { engine.state.value.nightMode },
                getChapters = { presented.chapters(effectiveChapters(engine.state.value.chapters, latestAiChapters)) },
                togglePause = { engine.togglePlayPause() },
                seekRelativeMs = { deltaMs -> engine.seekRelative(deltaMs / 1000.0) },
                toggleNightMode = { toggleNightMode() },
                triggerWhatDidTheySay = { triggerWhatDidTheySay() },
                getTitle = { presented.outgoing(engine.state.value.title) },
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
            sleepClock.cancel()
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
            var lastTickMs = android.os.SystemClock.elapsedRealtime()
            sleepTimerRemainingMs = sleepClock.remainingMs(lastTickMs) ?: durationMs
            while (isActive && !sleepTimerTriggered) {
                delay(1_000L)
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val elapsedMs = (nowMs - lastTickMs).coerceAtLeast(0L)
                lastTickMs = nowMs
                if (isPausedForSleep) { sleepClock.extendForPause(elapsedMs); continue }
                val remaining = sleepClock.remainingMs(nowMs) ?: break
                sleepTimerRemainingMs = remaining
                if (remaining <= 0L) {
                    sleepClock.cancel()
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

        // Apply scene jump seeks natively on the active engine (Media3 or MPV) without forcing an engine switch
        LaunchedEffect(pendingSceneSeekSec) {
            val sec = pendingSceneSeekSec ?: return@LaunchedEffect
            if (hubSession != null && activeHubViewModel?.playerActions?.takeSeek(hubSession.playbackId) != true) return@LaunchedEffect
            val targetEngine = activeEngine ?: engine
            targetEngine.seekAbsolute(sec)
            targetEngine.setPaused(false)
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
                    presented.chapters(effectiveChapters(uiState.chapters, aiChapters))
                )
            }
        }

        // Percent-only resume (Trakt): convert to ms only now that the real duration is known.
        var fractionResumeApplied by remember(request) { mutableStateOf(false) }
        var fractionResumeAttempts by remember(request) { mutableStateOf(0) }
        LaunchedEffect(request, uiState.durationSec) {
            val fraction = hubSession?.resumeFraction ?: return@LaunchedEffect
            if (fractionResumeApplied || uiState.durationSec <= 10.0) return@LaunchedEffect
            val targetMs = com.glassplayer.tv.hub.data.resumePositionForFraction(fraction, engine.getDurationMs())
            if (targetMs > 0L) {
                engine.seekAbsolute(targetMs / 1000.0)
                fractionResumeApplied = true // only once the seek was actually issued
            } else if (++fractionResumeAttempts >= 3) {
                fractionResumeApplied = true // bounded retry: give up after 3 unusable duration reads
            }
        }
        PlaybackWatchSampler(activeHubViewModel?.playbackWatchClock, hubSession, uiState.isActuallyPlaying())
        // Periodic watch-progress snapshot every 15s while playing in Hub mode
        LaunchedEffect(engine, hubSession) {
            if (hubSession == null || onProgressSnapshot == null) return@LaunchedEffect
            while (isActive) {
                delay(15_000)
                val dur = engine.getDurationMs()
                val pos = engine.getPositionMs()
                if (shouldSaveOnProgressTick(engine.state.value.isPaused, pos, dur)) {
                    onProgressSnapshot(pos, dur, false)
                }
            }
        }

        // Trakt scrobble lifecycle: start/resume, pause, stop on end/exit (never from the 15 s tick).
        val scrobbleSession by rememberUpdatedState(hubSession)
        LaunchedEffect(engine, uiState.isPaused, uiState.hasEnded, uiState.videoWidth > 0) {
            val session = scrobbleSession ?: return@LaunchedEffect
            val event = when {
                uiState.hasEnded -> ScrobbleEvent.ENDED
                uiState.isPaused -> ScrobbleEvent.PAUSED
                uiState.videoWidth > 0 -> ScrobbleEvent.PLAYING
                else -> return@LaunchedEffect
            }
            val vm = activeHubViewModel ?: return@LaunchedEffect
            if (event == ScrobbleEvent.PLAYING) {
                // Duration/position may not be valid yet: retry for up to 2 min instead of dropping the start
                retryScrobbleUntilHandled(120, 1_000L) {
                    vm.scrobbleLifecycle(session, event, engine.getPositionMs(), engine.getDurationMs())
                }
            } else {
                vm.scrobbleLifecycle(session, event, engine.getPositionMs(), engine.getDurationMs())
            }
        }
        DisposableEffect(request) {
            // The session this request belongs to, not whatever replaced it by dispose time
            val exitSession = hubSession
            onDispose {
                // Read the real final position synchronously; no valid reading => no stop (never 0 %)
                // Latest engine of this request (or its pre-release snapshot), not the one captured at install
                val (finalPosMs, finalDurMs) = runCatching {
                    exitProbe.read { it.getPositionMs() to it.getDurationMs() }
                }.getOrNull() ?: (0L to 0L)
                exitSession?.let { activeHubViewModel?.scrobbleLifecycle(it, ScrobbleEvent.EXIT, finalPosMs, finalDurMs) }
            }
        }

        var surfaceView by remember { mutableStateOf<SurfaceView?>(null) }
        var chromeVisible by remember { mutableStateOf(true) }
        var moodAccent by remember { mutableStateOf(DefaultMoodAccent) }

        // Sample only while HUD/sheet is visible and a video frame is ready; cancelled the moment chrome hides
        val samplerDisabled = remember(engine) { java.util.concurrent.atomic.AtomicBoolean(false) }
        val hdrSurface = !moodProbeAllowed(uiState.engineName, uiState.contentHdr)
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

        // 6-second silent MPV black-screen watchdog: if MPV is actively playing (!isPaused)
        // with videoWidth == 0 for 6s after start/switch, automatically re-apply vo=gpu and
        // re-attach the live Surface so the viewer is never stuck on a black screen.
        LaunchedEffect(engine, uiState.isPaused, uiState.videoWidth, uiState.errorMessage, uiState.hasEnded) {
            val mpv = engine as? MpvEngine ?: return@LaunchedEffect
            if (uiState.isPaused || uiState.videoWidth > 0 || !uiState.errorMessage.isNullOrBlank() || uiState.hasEnded) {
                return@LaunchedEffect
            }
            delay(6_000L)
            val after6s = mpv.state.value
            if (!after6s.isPaused && after6s.videoWidth == 0 && after6s.errorMessage.isNullOrBlank() && !after6s.hasEnded) {
                val recovered = mpv.recoverVideoSurface()
                if (!recovered) {
                    val liveView = surfaceView
                    val liveSurface = liveView?.holder?.surface?.takeIf { it.isValid }
                    if (liveSurface != null) {
                        val w = liveView.width
                        val h = liveView.height
                        if (w > 0 && h > 0) mpv.onSurfaceSizeChanged(w, h)
                        mpv.attachSurface(liveSurface)
                    }
                }
                android.util.Log.w("GlassPlayerMPV", "6s black-screen watchdog triggered surface recovery (recovered=$recovered)")
                delay(4_000L)
                val after10s = mpv.state.value
                if (!after10s.isPaused && after10s.videoWidth == 0 && after10s.errorMessage.isNullOrBlank() && !after10s.hasEnded) {
                    engineToast = getString(R.string.player_toast_video_recovering)
                    engineToastNonce++
                }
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

            key(session.id, engine) {
                AndroidView(
                    modifier = videoModifier,
                    factory = { ctx ->
                        SurfaceView(ctx).also { surfaceView = it }.apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    val frame = holder.surfaceFrame
                                    if (frame != null && frame.width() > 0 && frame.height() > 0) {
                                        engine.onSurfaceSizeChanged(frame.width(), frame.height())
                                    }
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
                    },
                    onRelease = { view ->
                        engine.detachSurface()
                        if (surfaceView === view) surfaceView = null
                    }
                )
            }

            // Theatrical Backdrop-to-Video Launch Overlay: paints cached backdrop on frame 0
            // and dissolves once the first video frame arrives. Sits below MinimalGlassOverlay
            // so error overlays, playback controls, and Back navigation are never blocked.
            val launchTitle = remember(hubSession?.meta?.title, uiState.title, request.title, presented) {
                hubSession?.meta?.title?.takeIf { it.isNotBlank() }
                    ?: presented.launchTitle(uiState.title, request.title)
            }
            val metaLang = rememberLabelLang()
            val launchEpisodeSubtitle = remember(hubSession?.season, hubSession?.episode, hubSession?.episodeTitle, metaLang) {
                episodeSubtitleLine(
                    hubSession?.season?.let { getString(R.string.player_season_tag, it) },
                    hubSession?.episode?.let { getString(R.string.player_episode_tag, it) },
                    hubSession?.episodeTitle?.takeIf { it.isNotBlank() }, metaLang
                )
            }
            // Paused Frame caption (w500 logo, S/E or year/runtime, top-3 cast); logo is prefetched now so pausing never hits the network.
            val pauseCaption = remember(hubSession, metaLang) {
                hubSession?.let { s ->
                    buildPauseCaption(s.meta?.logoUrl("w500"), s.season, s.episode, s.episodeTitle, s.meta?.year, s.meta?.runtimeMin, s.castMembers.map { it.name }, pauseWords(), metaLang)
                }
            }
            LaunchedEffect(pauseCaption?.logoUrl) { prefetchPauseLogo(this@MainActivity, pauseCaption?.logoUrl) }
            TheatricalLaunchOverlay(
                visible = !isEngineSwitching && uiState.isBuffering && uiState.videoWidth == 0 && uiState.errorMessage.isNullOrBlank(),
                backdropUrl = hubSession?.meta?.backdropUrl("w1280"),
                title = launchTitle,
                episodeSubtitle = launchEpisodeSubtitle,
                modifier = Modifier.fillMaxSize()
            )

            // Seamless cinema transition veil covering split-second Media3 <-> MPV surface swaps
            // until the new engine renders its first video frame (videoWidth > 0).
            AnimatedVisibility(
                visible = isEngineSwitching && uiState.videoWidth == 0 && uiState.errorMessage.isNullOrBlank(),
                enter = HubMotion.fadeIn(),
                exit = HubMotion.fadeOut(),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xE6101520), Color(0xF506080C))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .clip(HubShape.Pill)
                            .background(Color(0xCC121722))
                            .border(
                                width = HubStroke.Hairline,
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.24f),
                                        Color.White.copy(alpha = 0.06f)
                                    )
                                ),
                                shape = HubShape.Pill
                            )
                            .padding(horizontal = 20.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 1.8.dp,
                            color = Color.White.copy(alpha = 0.88f)
                        )
                        Text(
                            text = androidx.compose.ui.res.stringResource(R.string.player_optimizing),
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            MinimalGlassOverlay(
                state = if (isEngineSwitching && uiState.videoWidth == 0) presented.state.copy(isBuffering = false) else presented.state,
                position = playbackPosition,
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
                    canonicalPreferredAudioLang(chosenAudioLang)?.let { canonical ->
                        prefs.preferredAudioLanguage = canonical
                        activeHubViewModel?.setPreferredAudioLang(canonical)
                    }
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
                        activeHubViewModel?.setPreferredSubtitleLang("off")
                        onUserTrackChoiceChanged?.invoke(currentAudioLang, null, true)
                    } else {
                        val chosenSubLang = uiState.subtitleTracks.firstOrNull { it.id == trackId }
                            ?.lang?.takeIf { it.isNotBlank() }
                        canonicalPreferredSubtitleLang(chosenSubLang)?.let { canonical ->
                            prefs.preferredSubtitleLanguage = canonical
                            activeHubViewModel?.setPreferredSubtitleLang(canonical)
                        }
                        onUserTrackChoiceChanged?.invoke(currentAudioLang, chosenSubLang, false)
                    }
                },
                onCycleSetting = { setting ->
                    if (setting == PlayerSetting.NIGHT_MODE) {
                        toggleNightMode()
                    } else if (setting == PlayerSetting.SLEEP_TIMER) {
                        sleepClock.set(sleepTimerMode.next(), android.os.SystemClock.elapsedRealtime())
                        sleepTimerMode = sleepClock.mode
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
                        switchEngine(next, handoff, getString(R.string.player_toast_switched_to, resources.playerValueText(engineLabel(next))))
                    } else if (setting == PlayerSetting.AUDIO_PASSTHROUGH ||
                        setting == PlayerSetting.DIALOGUE_BOOST
                    ) {
                        val (handoff, valueLabel) = if (setting == PlayerSetting.AUDIO_PASSTHROUGH) {
                            val next = prefs.passthroughMode.next()
                            prefs.passthroughMode = next
                            val raw = engine.handoff()
                            // Audio track overrides may point at tracks only valid for the previous route.
                            val cleaned = raw.copy(
                                media3Overrides = raw.media3Overrides.filterNot {
                                    it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO
                                }
                            )
                            cleaned to resources.playerValueText(next.label)
                        } else if (engine.engineName == ENGINE_MEDIA3 &&
                            AudioDspGate.dspBlocked(prefs.passthroughMode, resolvePassthroughFormats(this@MainActivity, prefs))
                        ) {
                            // Explicit ON is bitstreaming: say so instead of silently doing nothing.
                            engineToast = getString(R.string.player_toast_dialogue_needs_pcm)
                            engineToastNonce++
                            return@MinimalGlassOverlay
                        } else if (engine.engineName == ENGINE_MEDIA3) {
                            val next = !prefs.dialogueBoost
                            prefs.dialogueBoost = next
                            engine.handoff() to getString(if (next) R.string.settings_value_on else R.string.settings_value_off)
                        } else return@MinimalGlassOverlay
                        switchEngine(engine.engineName, handoff, "${getString(playerSettingLabelRes(setting))}: $valueLabel")
                    } else {
                        engine.cycleSetting(setting)
                        if (setting == PlayerSetting.FRAME_RATE_OVERRIDE) {
                            onFrameRateOverrideChanged?.invoke(engine.state.value.frameRateOverride)
                        }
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
                activeExternalAudioLabel = activeExternalAudioLabel?.takeIf { it.isNotBlank() }?.let { presented.shown(it, androidx.compose.ui.res.stringResource(R.string.player_neutral_audio, 1)) },
                isMergingExternalAudio = isMergingExternalAudio,
                onSelectExternalAudioId = { id ->
                    externalAudioCandidatesById.firstOrNull { it.first == id }?.second?.let { stream ->
                        selectExternalAudio(stream)
                    }
                },
                onClearExternalAudio = { clearExternalAudio() },
                onSetPlaybackSpeed = { engine.setPlaybackSpeed(it) },
                onExit = exitPlayer,
                moodAccent = moodAccent,
                engineToast = engineToast,
                onChromeVisibilityChanged = { chromeVisible = it },
                onVoiceClick = if (onVoiceFromPlayer != null) {
                    {
                        // Pause playback before opening AudioRecord so TV audio doesn't drown out the remote mic
                        engine.setPaused(true)
                        val meta = hubSession?.meta
                        val ctx = ActiveMovieContext(
                            title = meta?.title ?: presented.outgoing(uiState.title),
                            year = meta?.year,
                            tmdbId = meta?.tmdbId,
                            durationSec = uiState.durationSec.takeIf { it > 0.0 },
                            currentPositionSec = engine.state.value.positionSec,
                            mediaType = if (meta?.isTv == true) MediaKind.TV else MediaKind.MOVIE
                        )
                        onVoiceFromPlayer(ctx, presented.chapters(effectiveChapters(uiState.chapters, aiChapters)))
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
                        activeHubViewModel?.playerActions?.requestSwitch(hubSession?.playbackId, source.id)
                        callback(source, exactPosMs)
                    }
                },
                nextEpisodeLabel = effectiveNextLabel,
                onPlayNextEpisode = effectivePlayNext,
                onUpNextVisible = onUpNextVisible,
                onUserInteraction = { activeHubViewModel?.bingeGuard?.onUserInput() },
                onAutoAdvance = { suppressed ->
                    activeHubViewModel?.bingeGuard?.onAutoAdvanceDue(prefs.stillWatchingAfter, suppressed) ?: true
                },
                stillWatchingTitle = hubSession?.meta?.title.orEmpty(),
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
                        activeHubViewModel?.setPreferredSubtitleLang(canonical)
                    }
                    engine.addAndSelectExternalSubtitle(uri, label, lang)
                    val currentAudioLang = uiState.audioTracks.firstOrNull { it.selected }
                        ?.lang?.takeIf { it.isNotBlank() }
                    onUserTrackChoiceChanged?.invoke(currentAudioLang, lang?.takeIf { it.isNotBlank() }, false)
                },
                sleepTimerMode = sleepTimerMode,
                sleepTimerRemainingMs = sleepTimerRemainingMs,
                onSetSleepTimer = { mode ->
                    sleepClock.set(mode, android.os.SystemClock.elapsedRealtime())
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
                watchPartyRoomCode = vmWatchPartyRoomCode.roomCode,
                isInPictureInPicture = isInPipMode,
                panicSkipSeconds = prefs.panicSkipSeconds,
                tvSafeAreaDp = prefs.tvSafeAreaDp,
                pauseCaption = pauseCaption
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
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); com.glassplayer.tv.hub.data.DeviceCaps.read(this); activeHubViewModel?.onContentLanguageChanged() } // re-reads font/density/RTL + language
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

    override fun onStart() {
        super.onStart(); isActivityStarted = true; UiDisplayMode.onStart(uiModeWindow)
    }

    override fun onResume() {
        super.onResume(); UiDisplayMode.applyUi()
        activeHubViewModel?.startLanConfigServer()
        activeHubViewModel?.onAppResumed()
        // Deferred voice aliases are consumed by voiceAliasResumeObserver (ON_RESUME fires after onResume returns).
    }

    override fun onPause() {
        super.onPause(); com.glassplayer.tv.hub.ui.screensaverKeys.reset()
        voiceAliasEpoch++ // invalidate any queued alias launch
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
        isActivityStarted = false
        super.onStop(); com.glassplayer.tv.hub.ui.screensaverKeys.reset()
        activeEngine?.setPaused(true)
        activeHubProgressFlush?.invoke(); UiDisplayMode.onStop(uiModeWindow)
        // onPause skips this in PiP, and a capture may have started since it ran. Idle voice: no effect.
        activeHubViewModel?.dismissVoiceImpl(backgrounded = true)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val voiceDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && isDedicatedVoiceHardwareKeyCode(event.keyCode)
        val searchKey = event.keyCode == KeyEvent.KEYCODE_SEARCH
        if (com.glassplayer.tv.hub.ui.screensaverKeys.intercept(event.keyCode, event.action != KeyEvent.ACTION_UP, event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)) return true.also { if (voiceDown) VoicePressLog.default.key("screensaver", searchKey) }
        if (transportSession.handleKey(event)) return true.also { if (voiceDown) VoicePressLog.default.key("transport", searchKey) }
        val vm = activeHubViewModel
        if (voiceDown) {
            val route = vm?.currentRoute?.value
            val outcome = VoicePressLog.hubOutcome(vm != null, vm?.voiceState?.value == VoiceSessionState.Idle, route is HubRoute.Player, route == HubRoute.Profiles)
            VoicePressLog.default.key(outcome, searchKey)
            if (vm != null && outcome == "started") {
                activeHubVoiceLauncher?.invoke() ?: vm.prepareAndLaunchSystemVoice()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val vm = activeHubViewModel
        if (event != null && event.repeatCount == 0 && shouldHandleVoiceShortcutKey(keyCode, isTextInputActive = false)) {
            val route = vm?.currentRoute?.value
            val outcome = VoicePressLog.hubOutcome(vm != null, vm?.voiceState?.value == VoiceSessionState.Idle, route is HubRoute.Player, route == HubRoute.Profiles)
            if (!isDedicatedVoiceHardwareKeyCode(keyCode)) VoicePressLog.default.key(outcome)
            if (vm != null && outcome == "started" && shouldHandleVoiceShortcutKey(keyCode, isTextInputActive = route == HubRoute.Profiles)) {
                activeHubVoiceLauncher?.invoke() ?: vm.prepareAndLaunchSystemVoice()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onSearchRequested(): Boolean {
        val vm = activeHubViewModel
        val route = vm?.currentRoute?.value
        val outcome = VoicePressLog.hubOutcome(vm != null, vm?.voiceState?.value == VoiceSessionState.Idle, route is HubRoute.Player, route == HubRoute.Profiles)
        VoicePressLog.default.search(outcome)
        if (vm != null && outcome == "started") {
            activeHubVoiceLauncher?.invoke() ?: vm.prepareAndLaunchSystemVoice()
            return true
        }
        return super.onSearchRequested()
    }

    override fun onDestroy() {
        splashHandler.removeCallbacks(splashSafetyRunnable)
        pendingStarVoiceIntent = null
        hubHolder?.destroy()
        hubHolder = null
        activeHubViewModel = null
        activeHubVoiceLauncher = null
        pendingSourceSwitchHandoff = null
        activeEngine?.let { old ->
            old.detachSurface()
            old.release()
        }
        activeEngine = null; UiDisplayMode.onDestroy(uiModeWindow)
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
    val widthBound = if (state.aspectMode == "Fill") target < boxAspect else target > boxAspect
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

internal fun isVoiceLauncherComponent(className: String?): Boolean =
    className?.endsWith(".VoiceLauncherActivity") == true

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
