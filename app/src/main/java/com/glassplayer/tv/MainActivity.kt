package com.glassplayer.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class MainActivity : ComponentActivity() {

    private var activeEngine: PlayerEngine? = null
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

    private fun renderIntent(intent: Intent?) {
        val mediaUrl = intent?.data?.toString().orEmpty()

        android.util.Log.i("GlassPlayerIntent", "Extra keys: ${intent?.extras?.keySet().orEmpty()}")

        val title = listOf(
            intent?.getStringExtra("title"),
            intent?.getStringExtra(Intent.EXTRA_TITLE),
            intent?.getStringExtra("name"),
            intent?.getStringExtra("filename"),
            intent?.getStringExtra("video_title"),
            intent?.getStringExtra("org.videolan.vlc.title")
        ).map { cleanTitle(it) }.firstOrNull { it.isNotBlank() }.orEmpty()

        val startPosMs = when {
            intent?.hasExtra("position") == true -> {
                val asInt = intent.getIntExtra("position", -1)
                if (asInt > 0) asInt.toLong() else intent.getLongExtra("position", 0L)
            }
            else -> 0L
        }

        val subs = mutableListOf<String>()
        intent?.getStringExtra("subtitles_location")?.let { subs.add(it) }
        intent?.getStringArrayExtra("subs")?.let { subs.addAll(it) }
        @Suppress("DEPRECATION")
        intent?.getParcelableArrayExtra("subs")?.forEach { item ->
            if (item is Uri) subs.add(item.toString())
        }
        val mimeType = intent?.type

        val launchKey = Any()
        setContent {
            key(launchKey) {
                var request by remember(mediaUrl) {
                    mutableStateOf(MediaRequest(mediaUrl, title, mimeType, subs.distinct()))
                }
                if (request.url.isNotBlank()) {
                    PlayerScreen(request, startPosMs)
                } else {
                    MinimalGlassHome(
                        onLaunchSample = {
                            request = MediaRequest("https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", "Big Buck Bunny (HLS Test)")
                        }
                    )
                }
            }
        }
    }

    @Composable
    private fun PlayerScreen(request: MediaRequest, startPosMs: Long) {
        var session by remember(request) {
            mutableStateOf(EngineSession(0, prefs.engine, EngineHandoff(positionMs = startPosMs)))
        }
        var engineToast by remember { mutableStateOf<String?>(null) }
        var engineToastNonce by remember { mutableIntStateOf(0) }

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
            when (s.kind) {
                ENGINE_MPV -> MpvEngine(applicationContext, request, s.handoff)
                else -> Media3Engine(applicationContext, request, s.handoff) { handoff ->
                    switchEngine(ENGINE_MPV, handoff, "Switched to MPV engine")
                }
            }.also { activeEngine = it }
        }

        DisposableEffect(engine) {
            val ownsFocus = !engine.handlesAudioFocus
            if (ownsFocus) {
                val granted = audioManager.requestAudioFocus(audioFocusRequest)
                android.util.Log.i("GlassPlayerAudio", "Audio focus request result=$granted")
            }
            onDispose {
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

        LaunchedEffect(uiState.hasEnded) {
            if (uiState.hasEnded) finishWithProgress(engine)
        }

        var surfaceView by remember { mutableStateOf<SurfaceView?>(null) }
        var chromeVisible by remember { mutableStateOf(true) }
        var moodAccent by remember { mutableStateOf(DefaultMoodAccent) }

        // Sample only while HUD/sheet is visible; the loop is cancelled the moment chrome hides
        val samplerDisabled = remember(engine) { java.util.concurrent.atomic.AtomicBoolean(false) }
        val hdrSurface = uiState.engineName == ENGINE_MEDIA3 && uiState.hdrBadge.isNotBlank()
        LaunchedEffect(engine, chromeVisible, surfaceView, hdrSurface) {
            val view = surfaceView ?: return@LaunchedEffect
            while (chromeVisible && !hdrSurface && !samplerDisabled.get() && isActive) {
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

            key(session.id) {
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

            MinimalGlassOverlay(
                state = uiState,
                onSetPaused = engine::setPaused,
                onTogglePlayPause = { engine.togglePlayPause() },
                onSeekRelative = { engine.seekRelative(it) },
                onSeekAbsolute = { engine.seekAbsolute(it) },
                onSelectAudio = { engine.selectAudioTrack(it) },
                onSelectSubtitle = { engine.selectSubtitleTrack(it) },
                onCycleSetting = { setting ->
                    if (setting == PlayerSetting.ENGINE) {
                        val next = ENGINES.nextAfter { it == engine.engineName }
                        prefs.engine = next
                        switchEngine(next, engine.handoff(), "Switched to ${engineLabel(next)}")
                    } else if (setting == PlayerSetting.AUDIO_PASSTHROUGH ||
                        setting == PlayerSetting.DIALOGUE_BOOST
                    ) {
                        if (setting == PlayerSetting.AUDIO_PASSTHROUGH) {
                            prefs.audioPassthrough = !prefs.audioPassthrough
                        } else if (engine.engineName == ENGINE_MEDIA3 && !prefs.audioPassthrough) {
                            prefs.dialogueBoost = !prefs.dialogueBoost
                        } else return@MinimalGlassOverlay
                        switchEngine(engine.engineName, engine.handoff(), setting.label)
                    } else {
                        engine.cycleSetting(setting)
                    }
                },
                onToggleLanguage = { engine.togglePreferredLanguage(it) },
                onAdjustSubDelay = { engine.adjustSubDelay(it) },
                onExit = { finishWithProgress(engine) },
                moodAccent = moodAccent,
                engineToast = engineToast,
                onChromeVisibilityChanged = { chromeVisible = it }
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

    override fun onPause() {
        super.onPause()
        activeEngine?.setPaused(true)
    }

    override fun onDestroy() {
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
        try {
            if (!view.holder.surface.isValid || view.width == 0 || view.height == 0) {
                cont.resume(MoodSample.NotReady)
                return@suspendCancellableCoroutine
            }
            val bitmap = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888)
            PixelCopy.request(view, bitmap, { result ->
                val accent = try {
                    if (result == PixelCopy.SUCCESS) MoodSample.Ok(moodAccentFrom(bitmap)) else MoodSample.Unsupported
                } catch (e: Exception) {
                    MoodSample.Unsupported
                } finally {
                    bitmap.recycle()
                }
                if (accent == MoodSample.Unsupported) disable()
                if (cont.isActive) cont.resume(accent)
            }, samplerHandler)
        } catch (e: Exception) {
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

@Composable
private fun MinimalGlassHome(onLaunchSample: () -> Unit) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF1A1F2B), Color(0xFF090B10))
                )
            )
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && (ev.key == Key.DirectionCenter || ev.key == Key.Enter)) {
                    onLaunchSample()
                    true
                } else false
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(620.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xB8111318))
                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(24.dp))
                .padding(40.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = "GlassPlayer",
                color = Color.White,
                fontSize = 34.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Minimal Glass TV Player · Media3 4K HDR + libmpv",
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 15.sp
            )
            Spacer(modifier = Modifier.height(22.dp))
            Text(
                text = "• Native 4K HDR10 / HDR10+ via the hardware video plane (Media3)\n" +
                    "• Automatic libmpv fallback for exotic codecs, ASS styling and Dolby Vision\n" +
                    "• Ready for Stremio External Player with resume progress handoff",
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 14.sp,
                lineHeight = 22.sp
            )
            Spacer(modifier = Modifier.height(28.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xE6222733))
                    .border(2.dp, Color.White, RoundedCornerShape(999.dp))
                    .clickable(onClick = onLaunchSample)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White)
                Text("Play Test Stream", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
