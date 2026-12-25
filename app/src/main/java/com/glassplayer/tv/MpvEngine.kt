package com.glassplayer.tv

import android.content.Context
import android.util.Log
import android.view.Surface
import com.glassplayer.tv.hub.data.CinemaClarity
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.data.TvProfile
import com.glassplayer.tv.hub.data.mpvSpdifList
import dev.jdtech.mpv.MPVLib
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

// No reconnect_at_eof: it made ffmpeg reconnect forever at the real end of a stream
internal const val MPV_STREAM_LAVF_OPTIONS =
    "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5"

/**
 * libmpv compatibility engine: exotic codecs/containers, ASS/SSA styling, Dolby Vision tone-mapping.
 * Keeps every v1.2.1 measured setting (see docs/2026-12-02-v1.2.1-frame-pacing-receipt.md): the
 * SurfaceView buffer stays 1080p because vo=gpu on the GE9215 cannot sustain 4K.
 * MPVLib is a process-wide singleton: only one MpvEngine may be attached at a time.
 */
class MpvEngine(
    private val context: Context,
    private val request: MediaRequest,
    private val startHandoff: EngineHandoff = EngineHandoff()
) : PlayerEngine, MPVLib.EventObserver {

    companion object {
        private const val TAG = "GlassPlayerMPV"
        /** True from a successful `MPVLib.create` until `MPVLib.destroy()` has returned. */
        private val liveNativeHandle = AtomicBoolean()
    }

    override val engineName = ENGINE_MPV
    override val handlesAudioFocus = false

    private val mpvLock = Any()
    // Worker jobs hold the read side around native calls; destroy takes the write side
    private val nativeGate = ReentrantReadWriteLock()
    // libmpv callbacks only enqueue here; native getters never run on the event thread
    private val nativeWorker = NativeEventWorker()
    private val refreshCoalesced = CoalescedTask(nativeWorker) { withNativeRead { refreshTracksAndMetadata() } }
    private val hdrBadgeCoalesced = CoalescedTask(nativeWorker) { withNativeRead { updateHdrBadge() } }
    // A field so the event-thread callback needs no MPVLib reference
    private val playbackRestartEvent = MPVLib.MPV_EVENT_PLAYBACK_RESTART
    private val firstFrameOnce = FirstFrameOnce()
    // Newer user actions bump these so slower startup work does not override them
    private val seekEpoch = AtomicInteger()
    private val trackChoiceEpoch = AtomicInteger()
    // Orders track/chapter publishes; never held across a native call
    private val publishLock = Any()
    private val refreshSeq = AtomicLong()
    private var lastPublishedRefresh = 0L
    @Volatile private var latestPosSec: Double = -1.0
    @Volatile private var nativeCreated = false
    @Volatile private var isInitialized = false
    @Volatile private var released = false
    private var initStarted = false
    private var hasLoadedFile = false
    @Volatile private var fileLoadedSuccessfully = false
    private val engineCreatedElapsedMs = android.os.SystemClock.elapsedRealtime()
    @Volatile private var currentSurface: Surface? = null
    @Volatile private var pendingSurface: Surface? = null
    @Volatile private var pendingSurfaceSize: Pair<Int, Int>? = null
    @Volatile private var pendingSeekSec: Double? = null
    @Volatile private var pendingAudioDelaySec: Double? = null
    private var lastPosUpdateMs: Long = 0L
    @Volatile private var detectedFrameRate: Float = 0f
    @Volatile private var lastAppliedFps: Float = 0f
    /** From libmpv video-params/gamma; UNKNOWN until reported (never assumed SDR). */
    /** Latest raw colour signal from libmpv; the verdict is always [evidenceOf] of it. */
    @Volatile private var mpvSignals = EvidenceSignals()
    @Volatile private var lastAppliedEvidence: ContentHdrEvidence? = null
    /** The owner's per-title "Match frame rate" choice; changing it re-applies the match immediately. */
    @Volatile private var frameRateOverride = startHandoff.frameRateOverride
    @Volatile private var allAudio: List<MediaTrack> = emptyList()
    @Volatile private var allSubs: List<MediaTrack> = emptyList()
    private val addedSubtitles = java.util.concurrent.CopyOnWriteArrayList<ExternalSubtitleSpec>(
        startHandoff.addedExternalSubtitles
    )
    @Volatile private var currentExternalAudioUrl: String? =
        startHandoff.externalAudioUrl?.takeIf { it.isNotBlank() }
            ?: request.externalAudioUrl?.takeIf { it.isNotBlank() }
    @Volatile private var currentExternalAudioLabel: String? =
        startHandoff.externalAudioLabel?.takeIf { it.isNotBlank() }
            ?: request.externalAudioLabel?.takeIf { it.isNotBlank() }

    private val cleanInitialTitle = cleanTitle(request.title)
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + com.glassplayer.tv.hub.ui.networkSafeExceptionHandler())
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prepDeferred: Deferred<Pair<String?, String?>> = probeScope.async {
        prepareSubtitleFontsDir() to prepareCaBundlePath()
    }
    @Volatile private var probeResult: MkvProbe.Result? = null
    private val prefs = PlayerPrefs(context)
    @Volatile private var frameRateHold = false
    @Volatile private var cacheBuffering = false
    @Volatile private var lastApplyHadDuration = false
    // G1: same policy + switch logic as Media3 (frameRateDecision is the only decider, incl. global/per-title Off).
    private val frameRateMatcher = FrameRateMatcher(context, prefs, { currentSurface }, ::onFrameRateHold, canLearnHdrProof = false)

    private val _state = MutableStateFlow(
        PlayerUiState(
            engineName = ENGINE_MPV,
            supportedSettings = MPV_SETTINGS,
            title = cleanInitialTitle.ifBlank { titleFromUrl(request.url).ifBlank { "Now Playing" } },
            isBuffering = true,
            hwdecMode = prefs.hwdecMode,
            aspectMode = prefs.aspectMode,
            subSize = prefs.subSize,
            subBrightness = prefs.subBrightness,
            preferredLanguages = prefs.preferredLanguages,
            nightMode = prefs.nightMode,
            dialogueBoost = prefs.dialogueBoost || prefs.nightMode,
            audioPassthrough = AudioDspGate.passthroughActive(resolvePassthroughFormats(context, prefs)),
            passthroughMode = prefs.passthroughMode,
            isPaused = startHandoff.isPaused,
            positionSec = startHandoff.positionMs.coerceAtLeast(0L) / 1000.0,
            subDelaySec = startHandoff.subDelaySec,
            frameRateOverride = startHandoff.frameRateOverride,
            audioDelaySec = startHandoff.audioDelaySec,
            autoSkipIntro = prefs.autoSkipIntro,
            showStats = prefs.showStats,
            playbackSpeed = startHandoff.playbackSpeed
        )
    )
    override val state: StateFlow<PlayerUiState> = _state.asStateFlow().also { frameRateMatcher.followPlaybackStop(mainScope, it) }

    init {
        if (request.title.isBlank() && !isAdaptive(request.mimeType, request.url)) probeScope.launch {
            val httpName = runCatching { MkvProbe.probeFilenameOnly(request.url) }.getOrNull()
            if (httpName != null) {
                probeResult = MkvProbe.Result(title = null, chapters = emptyList(), httpFilename = httpName)
            }
            val title = cleanTitle(httpName).ifBlank { titleFromUrl(request.url) }
            if (isActive && title.isNotBlank()) _state.update { it.copy(title = title) }
        }
    }

    override fun attachSurface(surface: Surface) {
        if (released) return
        currentSurface = surface
        var shouldStartInit = false
        var live = false
        // Short lock, no native inside: this is the main thread
        synchronized(mpvLock) {
            if (released) return
            if (isInitialized) {
                pendingSurface = null
                live = true
            } else {
                // Always store pendingSurface so initMpv() picks it up
                pendingSurface = surface
                if (!initStarted) {
                    initStarted = true
                    shouldStartInit = true
                }
            }
        }
        if (live) {
            MpvLifecycle.shared.post("attachSurface", onError = { Log.w(TAG, "attachSurface warning", it) }) {
                if (!released && isInitialized && surface.isValid && currentSurface === surface) {
                    attachSurfaceNative(surface)
                }
            }
            if (detectedFrameRate > 0f) {
                applyCinemaFrameRate(detectedFrameRate)
            }
            return
        }
        if (!shouldStartInit) return
        mainScope.launch {
            val (fontsDir, caBundle) = prepDeferred.await()
            val activeSurface = (pendingSurface ?: currentSurface)?.takeIf { it.isValid }
            if (released || activeSurface == null) {
                synchronized(mpvLock) { initStarted = false }
                return@launch
            }
            MpvLifecycle.shared.post("create", onError = { Log.e(TAG, "MPV create op failed", it) }) {
                initMpv(fontsDir, caBundle)
            }
        }
    }

    /** Runs on the lifecycle thread. */
    private fun attachSurfaceNative(surface: Surface) {
        MPVLib.attachSurface(surface)
        runCatching { MPVLib.setPropertyString("vo", "gpu") }
        pendingSurfaceSize?.let { (w, h) ->
            runCatching { MPVLib.setPropertyString("android-surface-size", "${w}x$h") }
        }
    }

    /** Runs on the lifecycle thread. */
    private fun detachSurfaceNative() {
        try {
            MPVLib.setPropertyString("vo", "null")
            MPVLib.detachSurface()
        } catch (e: Exception) {
            Log.w(TAG, "detachSurface warning", e)
        }
    }

    /** Runs on the lifecycle thread. `mpvLock` is never held across a native call here. */
    private fun initMpv(fontsDir: String?, caBundle: String?) {
        try {
            run {
                synchronized(mpvLock) {
                    // Queued behind another op, so the surface or the engine may be gone by now
                    if (released || currentSurface == null) {
                        initStarted = false
                        return
                    }
                }
                if (!createOwnedHandle(liveNativeHandle) { MPVLib.create(context) }) {
                    FlightRecorder.error(
                        FlightRecorder.Category.PLAYBACK,
                        "mpv_init_refused",
                        "previous native instance was never destroyed"
                    )
                    initStarted = false
                    _state.update {
                        it.copy(isBuffering = false, errorMessage = context.getString(R.string.player_error_init_restart))
                    }
                    return
                }
                nativeCreated = true

                // Fast, zero-glitch GPU + zero-copy MediaCodec pipeline for Google TV Streamer
                MPVLib.setOptionString("profile", "fast")
                MPVLib.setOptionString("vo", "gpu")
                MPVLib.setOptionString("gpu-context", "android")
                MPVLib.setOptionString("opengl-es", "yes")
                MPVLib.setOptionString("hwdec", _state.value.hwdecMode)
                MPVLib.setOptionString("hwdec-codecs", "all")
                MPVLib.setOptionString("vd-lavc-fast", "yes")
                MPVLib.setOptionString("vd-lavc-threads", "4")
                MPVLib.setOptionString("video-sync", "audio")
                MPVLib.setOptionString("interpolation", "no")

                val memoryBudget = DisplayCapabilities.currentMemoryBudget(context)
                val clarity = runCatching {
                    CinemaClarity.fromKey(SecureKeyStore(context).getCinemaClarity())
                }.getOrDefault(CinemaClarity.SUBTLE)

                // Crisp, lightweight GPU scaling + single-pass shadow debanding + Cinema Clarity sharpen
                MPVLib.setOptionString("scale", "spline36")
                MPVLib.setOptionString("dscale", "mitchell")
                MPVLib.setOptionString("cscale", "bilinear")
                MPVLib.setOptionString("dither-depth", "no")
                MPVLib.setOptionString("deband", "yes")
                MPVLib.setOptionString("deband-iterations", "1")
                MPVLib.setOptionString("deband-threshold", "32")
                MPVLib.setOptionString("deband-range", "16")
                MPVLib.setOptionString("deband-grain", "0")
                MPVLib.setOptionString("sharpen", clarity.sharpenValue.toString())
                // rgba8 FBOs halve intermediate bandwidth vs rgba16f; measured 0 missed vsyncs at 1080p
                MPVLib.setOptionString("fbo-format", "rgba8")

                // Dolby Vision / HDR tone-mapping for HDR10 TVs
                MPVLib.setOptionString("tone-mapping", "hable") // native to vo=gpu (bt.2446a forced a fallback warning)
                MPVLib.setOptionString("hdr-compute-peak", "no")
                MPVLib.setOptionString("target-colorspace-hint", "yes")

                // AAudio first (low-latency multichannel on Android 14); 0.5 s buffer stops TrueHD 7.1 underruns
                val spdif = mpvSpdifList(true, resolvePassthroughFormats(context, prefs))
                Log.i("TvProfile", "mpv audio-spdif=\"$spdif\"")
                MPVLib.setOptionString("ao", if (spdif.isNotEmpty()) "audiotrack" else "aaudio,audiotrack,opensles")
                MPVLib.setOptionString("audio-spdif", spdif)
                MPVLib.setOptionString("sub-delay", startHandoff.subDelaySec.toString())
                val initialAudioDelay = synchronized(mpvLock) {
                    pendingAudioDelaySec.also { pendingAudioDelaySec = null }
                } ?: startHandoff.audioDelaySec
                if (kotlin.math.abs(initialAudioDelay) > 0.001) {
                    MPVLib.setOptionString("audio-delay", initialAudioDelay.toString())
                }
                MPVLib.setOptionString("pause", if (startHandoff.isPaused) "yes" else "no")
                MPVLib.setOptionString("audio-buffer", "0.5")
                // Follow the sink's reported channel capability (stereo TV -> stereo), not a fixed layout.
                MPVLib.setOptionString(
                    "audio-channels",
                    AudioRouteLine.mpvAudioChannels(AudioRouteLine.currentSinkMaxChannels(context))
                )
                MPVLib.setOptionString("ad-lavc-threads", "2")
                val initialSubLang = startHandoff.subLang
                    ?: prefs.preferredSubtitleLanguage.takeUnless { it.equals("off", ignoreCase = true) }
                MPVLib.setOptionString("alang", langPreference(startHandoff.audioLang, prefs.preferredLanguages, "und"))
                MPVLib.setOptionString("slang", langPreference(initialSubLang, prefs.preferredLanguages, null))
                if (shouldDisableSubtitlesOnInit(startHandoff, prefs.preferredSubtitleLanguage)) {
                    MPVLib.setOptionString("sid", "no")
                }

                // Fast startup + RAM-scaled wire-efficient cache + silent Wi-Fi auto-reconnect
                val backBufferSize = if (memoryBudget.isCompact) "16MiB" else "24MiB"
                MPVLib.setOptionString("cache", "yes")
                MPVLib.setOptionString("cache-pause-initial", "yes")
                // Pre-buffer ~1.5s before the first frame so Wi-Fi TCP slow-start does not cause choppy opening frames.
                MPVLib.setOptionString("cache-pause-wait", "1.5")
                MPVLib.setOptionString("demuxer-max-bytes", "${memoryBudget.mpvDemuxerMiB}MiB")
                MPVLib.setOptionString("demuxer-max-back-bytes", backBufferSize)
                MPVLib.setOptionString("demuxer-readahead-secs", "60")
                Log.i(TAG, "MPV init profile: tier=${memoryBudget.tierLabel} demuxer=${memoryBudget.mpvDemuxerMiB}MiB back=$backBufferSize clarity=${clarity.key}(${clarity.sharpenValue}) deband=yes")
                MPVLib.setOptionString("network-timeout", "30")
                MPVLib.setOptionString("stream-lavf-o", MPV_STREAM_LAVF_OPTIONS)

                // libmpv on Android has no fontconfig, so libass needs an explicit fonts dir AND a real
                // font family name ("Roboto") because the default "sans-serif" fails fontselect completely.
                // Once Roboto resolves, libass falls back to NotoNaskhArabic / NotoSansCJK / NotoSansHebrew
                // inside sub-fonts-dir for non-Latin glyphs.
                fontsDir?.let { dir ->
                    MPVLib.setOptionString("sub-fonts-dir", dir)
                    MPVLib.setOptionString("osd-fonts-dir", dir)
                }
                MPVLib.setOptionString("sub-font", "Roboto")
                MPVLib.setOptionString("osd-font", "Roboto")
                MPVLib.setOptionString("sub-auto", "fuzzy")
                MPVLib.setOptionString("sub-font-size", subFontSize(_state.value.subSize).toString())
                MPVLib.setOptionString(
                    "sub-color",
                    if (_state.value.nightMode) NIGHT_MODE_SUB_COLOR_HEX else subColor(_state.value.subBrightness)
                )
                MPVLib.setOptionString("sub-border-size", "2.5")
                MPVLib.setOptionString("sub-border-color", "#DD000000")
                MPVLib.setOptionString("sub-shadow-offset", "1")
                MPVLib.setOptionString("sub-margin-y", "42")

                // Misc & network compatibility (export Android's system CA store so GnuTLS verifies HTTPS)
                MPVLib.setOptionString("ytdl", "no")
                if (caBundle != null) {
                    MPVLib.setOptionString("tls-ca-file", caBundle)
                } else {
                    Log.w(TAG, "CA bundle export unavailable; keeping tls-verify=yes")
                }
                MPVLib.setOptionString("tls-verify", "yes")
                MPVLib.setOptionString("user-agent", USER_AGENT)
                MPVLib.setOptionString("save-position-on-quit", "no")
                MPVLib.setOptionString("keep-open", "yes")
                MPVLib.setOptionString("force-window", "yes")
                MPVLib.setOptionString("speed", startHandoff.playbackSpeed.toString())
                if (startHandoff.positionMs > 0L) {
                    MPVLib.setOptionString("start", (startHandoff.positionMs / 1000.0).toString())
                }

                MPVLib.init()
                // currentSurface is the latest truth; the one that started init may be destroyed by now
                val targetSurface = synchronized(mpvLock) {
                    val latest = (currentSurface ?: pendingSurface)?.takeIf { it.isValid }
                    pendingSurface = null
                    latest
                }
                targetSurface?.let { attachSurfaceNative(it) }
                MPVLib.addObserver(this)

                listOf(
                    "time-pos" to MPVLib.MPV_FORMAT_DOUBLE,
                    "duration" to MPVLib.MPV_FORMAT_DOUBLE,
                    "pause" to MPVLib.MPV_FORMAT_FLAG,
                    "eof-reached" to MPVLib.MPV_FORMAT_FLAG,
                    "paused-for-cache" to MPVLib.MPV_FORMAT_FLAG,
                    "cache-buffering-state" to MPVLib.MPV_FORMAT_INT64,
                    "demuxer-cache-duration" to MPVLib.MPV_FORMAT_DOUBLE,
                    "track-list/count" to MPVLib.MPV_FORMAT_INT64,
                    "aid" to MPVLib.MPV_FORMAT_STRING,
                    "sid" to MPVLib.MPV_FORMAT_STRING,
                    "video-params/w" to MPVLib.MPV_FORMAT_INT64,
                    "video-params/h" to MPVLib.MPV_FORMAT_INT64,
                    "frame-drop-count" to MPVLib.MPV_FORMAT_INT64,
                    "video-params/gamma" to MPVLib.MPV_FORMAT_STRING,
                    "video-codec" to MPVLib.MPV_FORMAT_STRING,
                    "hwdec-current" to MPVLib.MPV_FORMAT_STRING,
                    "audio-codec-name" to MPVLib.MPV_FORMAT_STRING,
                    "container-fps" to MPVLib.MPV_FORMAT_DOUBLE,
                    "video-bitrate" to MPVLib.MPV_FORMAT_DOUBLE
                ).forEach { (name, format) -> MPVLib.observeProperty(name, format) }

                // Surface and delay changes made while init ran unlocked are picked up here
                var lateDelaySec: Double? = null
                // One locked decision: from here on attachSurface/detachSurface post their own ops
                val (surfaceFix, latestSurface) = synchronized(mpvLock) {
                    isInitialized = true
                    lateDelaySec = pendingAudioDelaySec.also { pendingAudioDelaySec = null }
                    pendingSurface = null
                    val current = currentSurface
                    reconcileSurface(targetSurface, current) { it.isValid } to current
                }
                when (surfaceFix) {
                    SurfaceFix.KEEP -> Unit
                    SurfaceFix.DETACH -> detachSurfaceNative()
                    SurfaceFix.ATTACH_CURRENT -> {
                        if (targetSurface != null) detachSurfaceNative()
                        latestSurface?.let { attachSurfaceNative(it) }
                    }
                }
                lateDelaySec?.let { setProp("audio-delay", it.toString()) }

                applyAspect(_state.value.aspectMode)

                if (!released && request.url.isNotBlank() && !hasLoadedFile) {
                    hasLoadedFile = true
                    MPVLib.command(arrayOf("loadfile", request.url, "replace"))
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize MPV", e)
            FlightRecorder.error(FlightRecorder.Category.PLAYBACK, "mpv_init_failed", "MPV init error", e)
            tearDownNative()
            initStarted = false
            _state.update { it.copy(isBuffering = false, errorMessage = context.getString(R.string.player_error_init, e.message.orEmpty())) }
        }
    }

    /** Prefer the language carried over from the other engine, then the usual defaults. */
    private fun langPreference(carried: String?, picked: Set<String>, extra: String?): String {
        val lang = normalizedLang(carried).takeUnless { it.isBlank() || it == "und" }
        val codes = picked.ifEmpty { setOf("en") } // nothing picked keeps the old English-first default
        // The carried-over language leads, then picks in catalog order, then any extra tag
        return (listOfNotNull(lang) + LANGUAGE_OPTIONS.filter { it.code in codes }.flatMap { it.aliases } + listOfNotNull(extra))
            .distinct().joinToString(",")
    }

    /** Tells vo/gpu the real buffer size after a surface/layout size change. */
    override fun onSurfaceSizeChanged(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        pendingSurfaceSize = width to height
        if (released) return
        // Posted even during init: it then runs right after the create op
        MpvLifecycle.shared.post("surfaceSize", onError = { Log.w(TAG, "surface size warning", it) }) {
            if (!released) setProp("android-surface-size", "${width}x$height")
        }
    }

    override fun detachSurface() {
        frameRateMatcher.restoreAndReset(currentSurface)
        lastAppliedFps = 0f
        currentSurface = null
        pendingSurface = null
        // While init runs, initMpv() sees currentSurface == null and detaches itself
        if (!synchronized(mpvLock) { !released && isInitialized }) return
        MpvLifecycle.shared.post("detachSurface", onError = { Log.w(TAG, "detachSurface warning", it) }) {
            if (!released && isInitialized) detachSurfaceNative()
        }
    }

    /**
     * Silent black-screen watchdog recovery: tears down any wedged EGL window surface (`vo=null` +
     * detach) and re-attaches the live Surface with `vo=gpu` + `android-surface-size`.
     * True means the recovery was queued.
     */
    fun recoverVideoSurface(): Boolean {
        val surface = currentSurface?.takeIf { it.isValid } ?: return false
        if (released || !isInitialized) return false
        return MpvLifecycle.shared.post("recoverVideoSurface", onError = { Log.w(TAG, "surface recovery warning", it) }) {
            if (released || !isInitialized || !surface.isValid || currentSurface !== surface) return@post
            Log.w(TAG, "Black-screen watchdog: re-attaching surface and re-applying vo=gpu")
            FlightRecorder.playback("black_screen_watchdog", "engine=MPV recovering surface", FlightRecorder.Level.WARN)
            detachSurfaceNative()
            attachSurfaceNative(surface)
        }
    }

    // Non-blocking read-lock guard so main-thread JNI mutators never race async MPVLib.destroy()
    private inline fun tryWithNativeRead(block: () -> Unit): Boolean =
        tryWithNativeGate(nativeGate, { !released && isInitialized }, block)

    override fun togglePlayPause() {
        tryWithNativeRead { MPVLib.command(arrayOf("cycle", "pause")) }
    }

    override fun setPaused(paused: Boolean) {
        tryWithNativeRead { MPVLib.setPropertyBoolean("pause", paused) }
    }

    override fun seekRelative(seconds: Double) {
        tryWithNativeRead {
            seekEpoch.incrementAndGet()
            MPVLib.command(arrayOf("seek", seconds.toString(), "relative+keyframes"))
        }
    }

    override fun seekAbsolute(seconds: Double) {
        val safeSec = seconds.coerceAtLeast(0.0)
        val clamped: Double = synchronized(mpvLock) {
            if (released) return
            seekEpoch.incrementAndGet()
            if (!isInitialized || !fileLoadedSuccessfully) {
                pendingSeekSec = safeSec
                _state.update { it.copy(positionSec = safeSec) }
                return
            }
            val durSec = _state.value.durationSec
            if (durSec > 0.0) safeSec.coerceIn(0.0, durSec) else safeSec
        }
        if (tryWithNativeRead { MPVLib.command(arrayOf("seek", clamped.toString(), "absolute+keyframes")) }) {
            // A successful seek after the end restarts playback; never leave the ended flag stuck.
            _state.update { if (it.hasEnded) it.copy(hasEnded = false) else it }
        }
    }

    override fun selectAudioTrack(trackId: Int) {
        synchronized(mpvLock) {
            if (released || !isInitialized) return
            trackChoiceEpoch.incrementAndGet()
            val picked = allAudio.firstOrNull { it.id == trackId }
            if (picked != null) {
                if (!picked.external) {
                    currentExternalAudioUrl = null
                    currentExternalAudioLabel = null
                } else {
                    currentExternalAudioLabel = picked.title.ifBlank { context.getString(R.string.player_track_external_audio) }
                }
            }
        }
        if (tryWithNativeRead { MPVLib.setPropertyInt("aid", trackId) }) refreshCoalesced.request()
    }

    /** Blocks the calling (background) thread while the lifecycle thread does the native work. */
    override fun attachExternalAudio(url: String, label: String): Boolean {
        if (url.isBlank() || released) return false
        val epoch = trackChoiceEpoch.get()
        val cancelled = AtomicBoolean(false)
        val attached = MpvLifecycle.shared.call("attachExternalAudio", 20_000L, false) {
            // A timed-out or superseded request must not override a newer choice when its turn comes
            if (cancelled.get() || trackChoiceEpoch.get() != epoch || released) return@call false
            if (!isInitialized) return@call false
            attachExternalAudioNative(url, label)
        }
        if (!attached) cancelled.set(true)
        return attached
    }

    /** Runs on the lifecycle thread. */
    private fun attachExternalAudioNative(url: String, label: String): Boolean {
        trackChoiceEpoch.incrementAndGet()
        return try {
            val cmd = if (label.isNotBlank()) {
                arrayOf("audio-add", url, "select", label)
            } else {
                arrayOf("audio-add", url, "select")
            }
            MPVLib.command(cmd)
            refreshTracksAndMetadata()
            if (!allAudio.any { it.external }) {
                Log.w(TAG, "attachExternalAudio did not register an external track for ${redactedUrlHost(url)}")
                false
            } else {
                currentExternalAudioUrl = url
                currentExternalAudioLabel = label.ifBlank { context.getString(R.string.player_track_external_audio) }
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "attachExternalAudio failed for ${redactedUrlHost(url)}", e)
            false
        }
    }

    override fun clearExternalAudio() {
        currentExternalAudioUrl = null
        currentExternalAudioLabel = null
        val (externalIds, internalId) = synchronized(mpvLock) {
            if (released || !isInitialized) return
            trackChoiceEpoch.incrementAndGet()
            allAudio.filter { it.external }.map { it.id } to allAudio.firstOrNull { !it.external }?.id
        }
        tryWithNativeRead {
            try {
                if (internalId != null) MPVLib.setPropertyInt("aid", internalId) else MPVLib.setPropertyString("aid", "auto")
                for (extId in externalIds) runCatching { MPVLib.command(arrayOf("audio-remove", extId.toString())) }
                refreshCoalesced.request()
            } catch (e: Exception) {
                Log.w(TAG, "clearExternalAudio failed", e)
            }
        }
    }

    override fun activeExternalAudioLabel(): String? = currentExternalAudioLabel

    override fun selectSubtitleTrack(trackId: Int?) {
        val ready = synchronized(mpvLock) {
            if (released || !isInitialized) false else { trackChoiceEpoch.incrementAndGet(); true }
        }
        if (!ready) return
        if (tryWithNativeRead {
                if (trackId == null) MPVLib.setPropertyString("sid", "no") else MPVLib.setPropertyInt("sid", trackId)
            }
        ) refreshCoalesced.request()
    }

    override fun addAndSelectExternalSubtitle(uri: String, label: String, language: String?) {
        if (uri.isBlank()) return
        val pathOrUri = if (uri.startsWith("file://")) android.net.Uri.parse(uri).path ?: uri else uri
        val ready = synchronized(mpvLock) {
            if (released || !isInitialized) false else { trackChoiceEpoch.incrementAndGet(); true }
        }
        if (!ready) return
        val added = tryWithNativeRead {
            try {
                MPVLib.command(arrayOf("sub-add", pathOrUri, "select", label, language.orEmpty()))
            } catch (e: Exception) {
                Log.w(TAG, "addAndSelectExternalSubtitle failed for ${redactedUrlHost(uri)}", e)
                return
            }
        }
        if (!added) return
        synchronized(mpvLock) {
            val spec = ExternalSubtitleSpec(uri = uri, label = label, lang = language?.takeIf { it.isNotBlank() }, selected = true)
            for (i in addedSubtitles.indices) {
                val existing = addedSubtitles[i]
                if (existing.selected) addedSubtitles[i] = existing.copy(selected = false)
            }
            addedSubtitles.removeAll { it.uri == uri }
            addedSubtitles.add(spec)
        }
        refreshCoalesced.request()
    }

    override fun setPlaybackSpeed(speed: Double) {
        val clamped = speed.coerceIn(0.25, 4.0)
        if (tryWithNativeRead { MPVLib.setPropertyDouble("speed", clamped) }) {
            _state.update { it.copy(playbackSpeed = clamped) }
        }
    }

    override fun setNightMode(enabled: Boolean) {
        if (released) return
        prefs.nightMode = enabled
        val targetColor = if (enabled) NIGHT_MODE_SUB_COLOR_HEX else subColor(_state.value.subBrightness)
        setProp("sub-color", targetColor)
        _state.update {
            it.copy(
                nightMode = enabled,
                dialogueBoost = prefs.dialogueBoost || enabled
            )
        }
    }

    override fun adjustSubDelay(deltaSec: Double) {
        val next = Math.round((_state.value.subDelaySec + deltaSec) * 10) / 10.0
        if (tryWithNativeRead { MPVLib.setPropertyDouble("sub-delay", next) }) {
            _state.update { it.copy(subDelaySec = next) }
        }
    }

    override fun adjustAudioDelay(deltaSec: Double) {
        val next = synchronized(mpvLock) {
            if (released || !isInitialized) return
            (Math.round((_state.value.audioDelaySec + deltaSec) * 20) / 20.0).coerceIn(-5.0, 5.0)
        }
        if (tryWithNativeRead { MPVLib.setPropertyDouble("audio-delay", next) }) {
            _state.update { it.copy(audioDelaySec = next) }
        }
    }

    override fun setAudioDelayMs(delayMs: Int) {
        val next = delayMs.coerceIn(-5000, 5000) / 1000.0
        val ready = synchronized(mpvLock) {
            if (released) return
            if (!isInitialized) {
                pendingAudioDelaySec = next
                _state.update { it.copy(audioDelaySec = next) }
                false
            } else true
        }
        if (ready && tryWithNativeRead { MPVLib.setPropertyDouble("audio-delay", next) }) {
            _state.update { it.copy(audioDelaySec = next) }
        }
    }

    override fun togglePreferredLanguage(code: String?) {
        val next = toggledLanguages(_state.value.preferredLanguages, code)
        prefs.preferredLanguages = next
        _state.update { it.copy(preferredLanguages = next) }
        if (tryWithNativeRead {
                // Affects future auto-selection; the audio/subtitle track playing now is untouched.
                MPVLib.setPropertyString("alang", langPreference(null, next, "und"))
                MPVLib.setPropertyString("slang", langPreference(null, next, null))
            }
        ) refreshCoalesced.request()
    }

    override fun cycleSetting(setting: PlayerSetting) {
        val cur = _state.value
        when (setting) {
            PlayerSetting.NIGHT_MODE -> setNightMode(!cur.nightMode)
            PlayerSetting.SLEEP_TIMER -> Unit // managed by MainActivity / MinimalGlassOverlay
            PlayerSetting.ENGINE -> Unit // MainActivity swaps engines
            PlayerSetting.LANGUAGE_FILTER -> Unit // the overlay opens the Languages sheet instead
            PlayerSetting.SUB_SIZE -> {
                val next = SUB_SIZES.nextAfter { it.first == cur.subSize }.first
                setProp("sub-font-size", subFontSize(next).toString())
                prefs.subSize = next
                _state.update { it.copy(subSize = next) }
            }
            PlayerSetting.SUB_BRIGHTNESS -> {
                val next = SUB_BRIGHTNESS.nextAfter { it.first == cur.subBrightness }.first
                if (!cur.nightMode) setProp("sub-color", subColor(next))
                prefs.subBrightness = next
                _state.update { it.copy(subBrightness = next) }
            }
            PlayerSetting.SUB_DELAY -> adjustSubDelay(-_state.value.subDelaySec)
            PlayerSetting.FRAME_RATE_OVERRIDE -> setFrameRateOverride(frameRateOverride.next())
            PlayerSetting.SPEED -> {
                val next = PLAYBACK_SPEEDS.nextAfter { kotlin.math.abs(it - cur.playbackSpeed) < 0.05 }
                setPlaybackSpeed(next)
            }
            PlayerSetting.ASPECT -> {
                val next = ASPECT_MODES.nextAfter { it == cur.aspectMode }
                applyAspect(next)
                prefs.aspectMode = next
                _state.update { it.copy(aspectMode = next) }
            }
            PlayerSetting.HWDEC -> {
                val next = HWDEC_MODES.nextAfter { it == cur.hwdecMode }
                setProp("hwdec", next)
                prefs.hwdecMode = next
                _state.update { it.copy(hwdecMode = next) }
            }
            // Audio settings that rebuild the sink are handled by MainActivity.
            PlayerSetting.AUDIO_PASSTHROUGH, PlayerSetting.DIALOGUE_BOOST -> Unit
            PlayerSetting.AUTO_SKIP_INTRO -> {
                val next = !cur.autoSkipIntro
                prefs.autoSkipIntro = next
                _state.update { it.copy(autoSkipIntro = next) }
            }
            PlayerSetting.STATS -> {
                val next = !cur.showStats
                prefs.showStats = next
                _state.update { it.copy(showStats = next) }
            }
        }
    }

    override fun handoff(): EngineHandoff {
        val s = _state.value
        val audio = allAudio.firstOrNull { it.selected }
        val sub = allSubs.firstOrNull { it.selected }
        val carriedSubtitles = addedSubtitles.map { spec ->
            val isSelected = sub != null && sub.external && (
                (spec.label.isNotBlank() && sub.title.equals(spec.label, ignoreCase = true)) ||
                    spec.selected
                )
            spec.copy(selected = isSelected)
        }
        return EngineHandoff(
            positionMs = getPositionMs(),
            playbackSpeed = s.playbackSpeed,
            audioLang = audio?.lang?.takeIf { it.isNotBlank() },
            subLang = sub?.lang?.takeIf { it.isNotBlank() },
            isPaused = s.isPaused,
            subDelaySec = s.subDelaySec,
            frameRateOverride = frameRateOverride,
            audioDelaySec = s.audioDelaySec,
            mpvAudioId = audio?.id,
            mpvSubtitleId = sub?.id,
            subtitlesOff = fileLoadedSuccessfully && sub == null,
            externalAudioUrl = currentExternalAudioUrl,
            externalAudioLabel = currentExternalAudioLabel,
            addedExternalSubtitles = carriedSubtitles
        )
    }

    /** Exports Android's trusted system CA certificates into a PEM bundle once for libmpv/GnuTLS. */
    private fun prepareCaBundlePath(): String? = try {
        val target = java.io.File(context.filesDir, "cacerts.pem")
        if (target.canRead() && target.length() > 1024) {
            target.absolutePath
        } else {
            val tmf = javax.net.ssl.TrustManagerFactory.getInstance(
                javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm()
            ).apply { init(null as java.security.KeyStore?) }
            val x509 = tmf.trustManagers.filterIsInstance<javax.net.ssl.X509TrustManager>().firstOrNull()
            val issuers = x509?.acceptedIssuers.orEmpty()
            if (issuers.isEmpty()) {
                null
            } else {
                val tmp = java.io.File(context.filesDir, "cacerts.pem.tmp")
                try {
                    tmp.bufferedWriter().use { out ->
                        for (cert in issuers) {
                            out.write("-----BEGIN CERTIFICATE-----\n")
                            val b64 = android.util.Base64.encodeToString(cert.encoded, android.util.Base64.NO_WRAP)
                            var idx = 0
                            while (idx < b64.length) {
                                out.write(b64, idx, minOf(64, b64.length - idx))
                                out.write("\n")
                                idx += 64
                            }
                            out.write("-----END CERTIFICATE-----\n")
                        }
                    }
                    if (tmp.length() > 1024 && tmp.renameTo(target)) {
                        target.absolutePath
                    } else {
                        tmp.delete()
                        null
                    }
                } catch (e: Exception) {
                    tmp.delete()
                    throw e
                }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "CA bundle export failed", e)
        null
    }

    /** Copies system Latin + Arabic/CJK/Hebrew/Devanagari fonts into app storage for libass. */
    private fun prepareSubtitleFontsDir(): String? = try {
        val dir = java.io.File(context.filesDir, "subfonts").apply { mkdirs() }
        val systemFonts = listOf(
            "Roboto-Regular.ttf",
            "RobotoStatic-Regular.ttf",
            "NotoNaskhArabic-Regular.ttf",
            "NotoNaskhArabic-VF.ttf",
            "NotoNaskhArabicUI-Regular.ttf",
            "NotoSansArabic-Regular.ttf",
            "NotoSansArabic-VF.ttf",
            "NotoSansArabicUI-Regular.ttf",
            "NotoSansCJK-Regular.ttc",
            "NotoSansHebrew-Regular.ttf",
            "NotoSansDevanagari-Regular.ttf",
            "DroidSansFallback.ttf",
            "DroidSans.ttf",
            "NotoSans-Regular.ttf"
        )
        var copiedAny = false
        for (fontName in systemFonts) {
            val src = java.io.File("/system/fonts", fontName)
            if (src.canRead() && src.length() > 0) {
                val dest = java.io.File(dir, fontName)
                if (dest.length() != src.length()) {
                    runCatching { src.copyTo(dest, overwrite = true) }
                }
                if (dest.length() > 0) copiedAny = true
            }
        }
        val target = java.io.File(dir, "subfont.ttf")
        val fallbackSource = listOf("Roboto-Regular.ttf", "RobotoStatic-Regular.ttf", "DroidSans.ttf", "NotoSans-Regular.ttf")
            .map { java.io.File("/system/fonts", it) }
            .firstOrNull { it.canRead() && it.length() > 0 }
        if (fallbackSource != null && target.length() != fallbackSource.length()) {
            runCatching { fallbackSource.copyTo(target, overwrite = true) }
        }
        if (copiedAny || target.length() > 0) dir.absolutePath else null
    } catch (e: Exception) {
        Log.w(TAG, "Subtitle font setup failed", e)
        null
    }

    private fun redactedUrlHost(url: String): String {
        val parsed = runCatching { android.net.Uri.parse(url) }.getOrNull()
        val scheme = parsed?.scheme?.takeIf { it.isNotBlank() }
        val host = parsed?.host?.takeIf { it.isNotBlank() }
        return when {
            scheme != null && host != null -> "$scheme://$host"
            scheme != null -> "$scheme://<redacted>"
            else -> "<redacted>"
        }
    }

    private fun subFontSize(label: String): Int = SUB_SIZES.firstOrNull { it.first == label }?.second ?: 46

    private fun subColor(label: String): String =
        SUB_BRIGHTNESS.firstOrNull { it.first == label }?.second ?: SUB_BRIGHTNESS.first().second

    private fun applyAspect(mode: String) {
        when (mode) {
            "Fill" -> {
                setProp("video-aspect-override", "no")
                setProp("panscan", "1.0")
            }
            "16:9", "2.35:1" -> {
                setProp("panscan", "0.0")
                setProp("video-aspect-override", mode)
            }
            else -> {
                setProp("panscan", "0.0")
                setProp("video-aspect-override", "no")
            }
        }
    }

    /** Sets an mpv property only when initialized and gated; never lets a rejected value crash playback. */
    private fun setProp(name: String, value: String) {
        tryWithNativeRead {
            try {
                MPVLib.setPropertyString(name, value)
            } catch (e: Exception) {
                Log.w(TAG, "setProperty $name=$value failed", e)
            }
        }
    }

    /** Main-thread safe: preserves handoff position during pre-load, then serves observed `time-pos`. */
    override fun getPositionMs(): Long = resolveMpvPositionMs(
        handoffPositionMs = startHandoff.positionMs,
        pendingSeekSec = pendingSeekSec,
        fileLoaded = fileLoadedSuccessfully,
        latestPosSec = latestPosSec,
        statePositionSec = _state.value.positionSec
    )
    override fun getDurationMs(): Long = (_state.value.durationSec * 1000.0).toLong().coerceAtLeast(0L)

    override fun release() {
        // Flip under the lock so no in-flight callback or surface call straddles the release
        synchronized(mpvLock) {
            if (released) return
            released = true
        }
        mainScope.cancel()
        probeScope.cancel()
        frameRateMatcher.restoreAndReset(currentSurface)
        lastAppliedFps = 0f
        currentSurface = null
        pendingSurface = null
        pendingSeekSec = null
        tearDownNative()
    }

    /**
     * Queues the destroy of the native instance, if any. The claim happens when the op runs, so it
     * sees an init that was still in flight. See [runNativeTeardown] for why this runs unlocked.
     */
    private fun tearDownNative() {
        MpvLifecycle.shared.post("destroy", onError = { Log.w(TAG, "MPV destroy op failed", it) }) {
            runNativeTeardown(
                lock = mpvLock,
                claim = {
                    val alive = nativeCreated || isInitialized
                    isInitialized = false
                    nativeCreated = false
                    alive
                },
                removeObserver = { MPVLib.removeObserver(this) },
                detachSurface = { MPVLib.detachSurface() },
                destroy = {
                    // A failed init can be retried via attachSurface, so its worker stays alive.
                    if (released) nativeWorker.shutdown()
                    // Never deferred: a create queued behind this op must not run before destroy does
                    runOwnedDestroy(
                        gate = nativeGate,
                        destroy = { destroyOwnedHandle(liveNativeHandle) { MPVLib.destroy() } },
                        onError = { Log.w(TAG, "MPV destroy failed", it) }
                    )
                },
                onError = { Log.w(TAG, "Error releasing MPV", it) }
            )
        }
    }

    /** Runs on the libmpv event thread: hand off and return. */
    override fun event(eventId: Int) {
        if (released || !isInitialized) return
        // Needs no native call, and queued behind slow jobs it could erase newer buffering state
        if (eventId == playbackRestartEvent) {
            // Playback (re)started: the cache stall is over, but a frame-rate hold may still be in flight.
            cacheBuffering = false
            refreshBuffering()
            // First restart of the load = first video frame ready; later ones are seeks (no-op if already finished)
            if (firstFrameOnce.onPlaybackRestart()) GPStartup.finish("rendered_first_frame", "engine" to "mpv")
            return
        }
        nativeWorker.post(onError = { Log.w(TAG, "mpv event handler failed", it) }) {
            withNativeRead { handleEvent(eventId) }
        }
    }

    /** For [nativeWorker] jobs only: keeps `MPVLib.destroy()` out while [block] is in native code. */
    private inline fun withNativeRead(block: () -> Unit) {
        val read = nativeGate.readLock()
        read.lock()
        try {
            if (released || !isInitialized) return
            block()
        } finally {
            read.unlock()
        }
    }

    private fun ensureAlive() = check(!released && isInitialized) { "MPV engine released" }

    /** Runs on [nativeWorker]. `mpvLock` is never held across a native call here. */
    private fun handleEvent(eventId: Int) {
        if (released || !isInitialized) return
        when (eventId) {
            MPVLib.MPV_EVENT_FILE_LOADED -> {
                val choiceAtLoad = trackChoiceEpoch.get()
                fun userChoseTrack() = trackChoiceEpoch.get() != choiceAtLoad
                var seekAtLoad = 0
                // Flag and queued seek swap together, matching the check in seekAbsolute
                val queuedSeekSec = synchronized(mpvLock) {
                    if (released || !isInitialized) return
                    fileLoadedSuccessfully = true
                    seekAtLoad = seekEpoch.get()
                    pendingSeekSec.also { pendingSeekSec = null }
                }
                val ttffMs = (android.os.SystemClock.elapsedRealtime() - engineCreatedElapsedMs).coerceAtLeast(0L)
                FlightRecorder.playback(
                    "first_frame",
                    "engine=MPV ttff=${ttffMs}ms title=${cleanTitle(request.title).take(40)}"
                )
                _state.update { it.copy(isBuffering = frameRateHold, errorMessage = null) }
                // Apply any seek queued while MPV was initializing (e.g. voice scene jump),
                // otherwise run the 1-shot resume safety net if the container ignored `start`.
                if (released || !isInitialized) return
                val durSec = runCatching { MPVLib.getPropertyDouble("duration") ?: 0.0 }.getOrDefault(0.0)
                if (queuedSeekSec != null) {
                    val clamped = if (durSec > 0.0) queuedSeekSec.coerceIn(0.0, durSec) else queuedSeekSec.coerceAtLeast(0.0)
                    if (seekEpoch.get() == seekAtLoad) {
                        runCatching { MPVLib.command(arrayOf("seek", clamped.toString(), "absolute+keyframes")) }
                    }
                } else {
                    val targetResumeMs = startHandoff.positionMs
                    if (targetResumeMs > 15_000L) {
                        val curSec = runCatching { MPVLib.getPropertyDouble("time-pos") ?: 0.0 }.getOrDefault(0.0)
                        val targetSec = targetResumeMs / 1000.0
                        val resumeFits = curSec < 5.0 && (durSec <= 0.0 || targetSec < durSec - 5.0)
                        if (resumeFits && seekEpoch.get() == seekAtLoad) {
                            runCatching { MPVLib.command(arrayOf("seek", targetSec.toString(), "absolute")) }
                        }
                    }
                }
                if (released || !isInitialized) return
                val subAddFlag = if (shouldDisableSubtitlesOnInit(startHandoff, prefs.preferredSubtitleLanguage)) "cached" else "auto"
                request.externalSubtitles.filter { it.isNotBlank() }.forEach { subUrl ->
                    // "auto" adds without selecting, so a newer user choice stands
                    val flag = if (userChoseTrack()) "auto" else subAddFlag
                    runCatching { MPVLib.command(arrayOf("sub-add", subUrl, flag)) }
                }
                startHandoff.addedExternalSubtitles.filter { it.uri.isNotBlank() }.forEach { spec ->
                    val pathOrUri = if (spec.uri.startsWith("file://")) {
                        android.net.Uri.parse(spec.uri).path ?: spec.uri
                    } else spec.uri
                    val flag = when {
                        userChoseTrack() -> "auto"
                        spec.selected && !startHandoff.subtitlesOff -> "select"
                        else -> "cached"
                    }
                    runCatching { MPVLib.command(arrayOf("sub-add", pathOrUri, flag, spec.label, spec.lang.orEmpty())) }
                        .onFailure { e -> Log.w(TAG, "Failed to replay external subtitle ${redactedUrlHost(spec.uri)}", e) }
                }
                if (released || !isInitialized) return
                val extAudioUrl = currentExternalAudioUrl
                var extAudioAttempted = false
                if (!extAudioUrl.isNullOrBlank()) {
                    val extLabel = currentExternalAudioLabel.orEmpty()
                    val cmd = if (extLabel.isNotBlank()) {
                        arrayOf("audio-add", extAudioUrl, "select", extLabel)
                    } else {
                        arrayOf("audio-add", extAudioUrl, "select")
                    }
                    if (!userChoseTrack() && currentExternalAudioUrl == extAudioUrl) {
                        extAudioAttempted = true
                        runCatching { MPVLib.command(cmd) }
                            .onFailure { e ->
                                Log.w(TAG, "Failed to attach external audio on load: ${redactedUrlHost(extAudioUrl)}", e)
                                currentExternalAudioUrl = null
                                currentExternalAudioLabel = null
                            }
                    }
                } else {
                    startHandoff.mpvAudioId?.let {
                        if (!userChoseTrack()) runCatching { MPVLib.setPropertyInt("aid", it) }
                    }
                }
                val replayedSelectedSub = !startHandoff.subtitlesOff && startHandoff.addedExternalSubtitles.any { it.selected }
                if (!replayedSelectedSub) {
                    startHandoff.mpvSubtitleId?.let {
                        if (!userChoseTrack()) runCatching { MPVLib.setPropertyInt("sid", it) }
                    }
                }
                if (released || !isInitialized) return
                refreshTracksAndMetadata()
                if (extAudioAttempted && !allAudio.any { it.external }) {
                    currentExternalAudioUrl = null
                    currentExternalAudioLabel = null
                }
            }
            MPVLib.MPV_EVENT_VIDEO_RECONFIG,
            MPVLib.MPV_EVENT_AUDIO_RECONFIG -> refreshTracksAndMetadata()
            MPVLib.MPV_EVENT_END_FILE -> {
                val reachedEof = runCatching { MPVLib.getPropertyBoolean("eof-reached") == true }.getOrDefault(false)
                if (reachedEof) {
                    _state.update { it.copy(hasEnded = true, isBuffering = false) }
                } else {
                    _state.update {
                        it.copy(isBuffering = false, hasEnded = false, errorMessage = context.getString(if (fileLoadedSuccessfully) R.string.player_error_stopped_early else R.string.player_error_open))
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Double) {
        if (released || !isInitialized) return
        when (property) {
            "time-pos" -> {
                if (!fileLoadedSuccessfully && value <= 0.0 && startHandoff.positionMs > 0L) return
                latestPosSec = value // unthrottled: getPositionMs reads this
                val now = System.currentTimeMillis()
                val cur = _state.value
                if (now - lastPosUpdateMs >= 250L || cur.isPaused || kotlin.math.abs(value - cur.positionSec) > 1.0) {
                    lastPosUpdateMs = now
                    _state.update { it.copy(positionSec = value) }
                }
            }
            "duration" -> {
                _state.update { it.copy(durationSec = value) }
                // Policy needs the runtime; if the frame rate was evaluated before it was known, re-evaluate once.
                if (value > 0.0 && detectedFrameRate > 0f && !lastApplyHadDuration) {
                    mainScope.launch { lastAppliedFps = 0f; applyCinemaFrameRate(detectedFrameRate) }
                }
            }
            "demuxer-cache-duration" -> _state.update { it.copy(bufferedAheadSec = value.coerceAtLeast(0.0)) }
            "container-fps" -> {
                val normalized = normalizeCinemaFrameRate(value.toFloat())
                _state.update { it.copy(fps = value, videoFrameRate = normalized ?: it.videoFrameRate) }
                if (normalized != null) {
                    detectedFrameRate = normalized
                    mainScope.launch { applyCinemaFrameRate(normalized) }
                }
            }
            "video-bitrate" -> _state.update { it.copy(bitrateMbps = value / 1_000_000.0) }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        if (released || !isInitialized) return
        when (property) {
            "eof-reached" -> if (value && !released && fileLoadedSuccessfully) {
                _state.update { it.copy(hasEnded = true, isBuffering = false) }
            } else if (!value) {
                _state.update { if (it.hasEnded) it.copy(hasEnded = false) else it }
            }
            "pause" -> _state.update { it.copy(isPaused = value) }
            "paused-for-cache" -> { cacheBuffering = value; refreshBuffering() }
        }
    }

    override fun eventProperty(property: String, value: Long) {
        if (released || !isInitialized) return
        when (property) {
            "cache-buffering-state" -> _state.update { it.copy(bufferPercent = value.toInt()) }
            "track-list/count" -> refreshCoalesced.request()
            "frame-drop-count" -> _state.update { it.copy(droppedFrames = value) }
            "video-params/w" -> _state.update {
                it.copy(videoWidth = value.toInt(), resolutionBadge = resolutionBadgeFor(value.toInt(), it.videoHeight))
            }
            "video-params/h" -> _state.update {
                it.copy(videoHeight = value.toInt(), resolutionBadge = resolutionBadgeFor(it.videoWidth, value.toInt()))
            }
        }
    }

    override fun eventProperty(property: String, value: String) {
        if (released || !isInitialized) return
        when (property) {
            "aid", "sid" -> refreshCoalesced.request()
            "video-params/gamma" -> hdrBadgeCoalesced.request()
            "video-codec" -> _state.update { it.copy(videoCodec = value.uppercase().take(12)) }
            "hwdec-current" -> _state.update { it.copy(decoderName = value.ifBlank { "software" }) }
            "audio-codec-name" -> _state.update { it.copy(audioBadge = audioBadgeFor(value)) }
        }
    }

    private fun applyCinemaFrameRate(fps: Float) {
        val evidence = evidenceOf(mpvSignals)
        // Re-evaluate when the rate OR the evidence changed (late gamma must not be masked by the latch).
        if (!shouldReapplyFrameRate(fps, lastAppliedFps, evidence, lastAppliedEvidence)) return
        if (currentSurface == null) return
        lastAppliedFps = fps
        lastAppliedEvidence = evidence
        val durMs = (_state.value.durationSec * 1000.0).toLong().coerceAtLeast(0L)
        lastApplyHadDuration = durMs > 0L
        frameRateMatcher.apply(fps, evidence, durMs, request.hdrTag, frameRateOverride)?.let { d -> _state.update { it.copy(frameRateDecision = d) } }
    }

    /** Owner's per-title choice (Settings sheet). Applies at once: restore the display, then re-run the one decision. */
    private fun setFrameRateOverride(next: TitleFrameRateOverride) {
        if (released || next == frameRateOverride) return
        frameRateOverride = next
        _state.update { it.copy(frameRateOverride = next) }
        val durMs = (_state.value.durationSec * 1000.0).toLong().coerceAtLeast(0L)
        frameRateMatcher.restoreForOverride(
            currentSurface, _state.value.frameRateDecision?.policy, detectedFrameRate, evidenceOf(mpvSignals), durMs, request.hdrTag, next
        )
        lastAppliedFps = 0f
        lastAppliedEvidence = null
        if (detectedFrameRate > 0f) applyCinemaFrameRate(detectedFrameRate)
    }

    /** Loading screen + mute while an app-driven display mode switch is in flight (<= 3 s). */
    private fun onFrameRateHold(hold: Boolean) {
        if (released || hold == frameRateHold) return
        frameRateHold = hold
        tryWithNativeRead { runCatching { MPVLib.setPropertyBoolean("mute", hold) } }
        refreshBuffering()
    }

    /** Buffering is derived, never overwritten: cache stall OR a frame-rate switch in flight. */
    private fun refreshBuffering() {
        _state.update { it.copy(isBuffering = cacheBuffering || frameRateHold) }
    }

    private fun updateHdrBadge() {
        if (released || !isInitialized) return
        val gamma = MPVLib.getPropertyString("video-params/gamma")?.lowercase().orEmpty()
        val badge = mpvHdrChip(gamma, request.hdrTag, com.glassplayer.tv.hub.data.TvProfile.current(context).knownHdrTypes)
        _state.update { it.copy(hdrBadge = badge) }
        val signals = EvidenceSignals(containerTransfer = transferOfMpvGamma(gamma))
        if (signals != mpvSignals) {
            mpvSignals = signals
            val fps = detectedFrameRate
            if (fps > 0f) mainScope.launch { applyCinemaFrameRate(fps) }
        }
    }

    private fun refreshTracksAndMetadata() {
        if (released || !isInitialized) return
        val seq = refreshSeq.incrementAndGet()
        try {
            val trackCount = MPVLib.getPropertyInt("track-list/count") ?: 0
            val audio = mutableListOf<MediaTrack>()
            val subs = mutableListOf<MediaTrack>()
            for (i in 0 until trackCount) {
                ensureAlive()
                val type = MPVLib.getPropertyString("track-list/$i/type") ?: continue
                if (type != "audio" && type != "sub") continue
                val id = MPVLib.getPropertyInt("track-list/$i/id") ?: continue
                val track = MediaTrack(
                    id = id,
                    type = type,
                    title = MPVLib.getPropertyString("track-list/$i/title").orEmpty(),
                    lang = MPVLib.getPropertyString("track-list/$i/lang").orEmpty(),
                    codec = MPVLib.getPropertyString("track-list/$i/codec").orEmpty(),
                    channels = MPVLib.getPropertyInt("track-list/$i/demux-channel-count") ?: 0,
                    selected = MPVLib.getPropertyBoolean("track-list/$i/selected") ?: false,
                    forced = MPVLib.getPropertyBoolean("track-list/$i/forced") == true,
                    sdh = MPVLib.getPropertyBoolean("track-list/$i/hearing-impaired") == true,
                    external = MPVLib.getPropertyBoolean("track-list/$i/external") ?: false
                )
                if (type == "audio") audio.add(track) else subs.add(track)
            }
            val langFilter = _state.value.preferredLanguages
            val filteredAudio = dedupeTracks(filterTracksByLanguage(audio, langFilter))
            val filteredSubs = dedupeTracks(filterTracksByLanguage(subs, langFilter, extraKeepLang = prefs.preferredSubtitleLanguage))

            val chapCount = MPVLib.getPropertyInt("chapter-list/count") ?: 0
            val chapters = mutableListOf<MediaChapter>()
            for (i in 0 until chapCount) {
                ensureAlive()
                val t = MPVLib.getPropertyDouble("chapter-list/$i/time") ?: -1.0
                if (t >= 0.0) {
                    val cTitle = MPVLib.getPropertyString("chapter-list/$i/title")?.takeIf { it.isNotBlank() } ?: context.getString(R.string.player_chapter_number, i + 1)
                    chapters.add(MediaChapter(index = i, title = cTitle, timeSec = t))
                }
            }

            // Prefer external naming over embedded metadata.
            val resolvedTitle = listOf(
                cleanInitialTitle,
                cleanTitle(probeResult?.httpFilename),
                titleFromUrl(request.url),
                cleanTitle(probeResult?.title),
                cleanTitle(MPVLib.getPropertyString("metadata/by-key/title")),
                cleanTitle(MPVLib.getPropertyString("media-title")),
                cleanTitle(MPVLib.getPropertyString("filename"))
            ).firstOrNull { it.isNotBlank() } ?: "Now Playing"

            Log.i(TAG, "Metadata refreshed: title='$resolvedTitle' audio=${filteredAudio.size}/${audio.size} subs=${filteredSubs.size}/${subs.size} chapters=${chapters.size}")

            synchronized(publishLock) {
                if (seq < lastPublishedRefresh) return // a newer refresh already published
                lastPublishedRefresh = seq
                allAudio = audio
                allSubs = subs
                _state.update { current ->
                    current.copy(
                        title = resolvedTitle,
                        audioTracks = filteredAudio,
                        subtitleTracks = filteredSubs,
                        chapters = chapters,
                        chapterPositions = chapters.map { it.timeSec }.filter { it > 0.0 }
                    )
                }
            }
            updateHdrBadge()
        } catch (e: Exception) {
            Log.w(TAG, "refreshTracksAndMetadata warning", e)
        }
    }
}

const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Google TV Streamer) AppleWebKit/537.36 GlassPlayer/2.0"
