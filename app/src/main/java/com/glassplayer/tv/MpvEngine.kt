package com.glassplayer.tv

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.Surface
import dev.jdtech.mpv.MPVLib
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
    }

    override val engineName = ENGINE_MPV
    override val handlesAudioFocus = false

    @Volatile private var isInitialized = false
    @Volatile private var released = false
    private var hasLoadedFile = false
    private var fileLoadedSuccessfully = false
    @Volatile private var currentSurface: Surface? = null
    private var lastPosUpdateMs: Long = 0L
    private var lastAppliedFps: Float = 0f
    private var allAudio: List<MediaTrack> = emptyList()
    private var allSubs: List<MediaTrack> = emptyList()

    private val cleanInitialTitle = cleanTitle(request.title)
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var probeResult: MkvProbe.Result? = null
    private val prefs = PlayerPrefs(context)

    private val _state = MutableStateFlow(
        PlayerUiState(
            engineName = ENGINE_MPV,
            supportedSettings = MPV_SETTINGS,
            title = cleanInitialTitle.ifBlank { "Now Playing" },
            isBuffering = true,
            hwdecMode = prefs.hwdecMode,
            aspectMode = prefs.aspectMode,
            subSize = prefs.subSize,
            subBrightness = prefs.subBrightness,
            preferredLanguages = prefs.preferredLanguages,
            audioPassthrough = prefs.audioPassthrough,
            isPaused = startHandoff.isPaused,
            subDelaySec = startHandoff.subDelaySec,
            showStats = prefs.showStats,
            playbackSpeed = startHandoff.playbackSpeed
        )
    )
    override val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    init {
        if (cleanInitialTitle.isBlank()) probeScope.launch {
            probeResult = MkvProbe.probe(context, request.url)
            val title = cleanTitle(probeResult?.httpFilename).ifBlank { titleFromUrl(request.url) }
                .ifBlank { cleanTitle(probeResult?.title) }
            if (isActive && title.isNotBlank()) _state.update { it.copy(title = title) }
        }
    }

    override fun attachSurface(surface: Surface) {
        if (released) return
        currentSurface = surface
        if (isInitialized) {
            MPVLib.attachSurface(surface)
            MPVLib.setOptionString("vo", "gpu")
            return
        }
        try {
            MPVLib.create(context)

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

            // Lightweight GPU shaders
            MPVLib.setOptionString("scale", "bilinear")
            MPVLib.setOptionString("dscale", "bilinear")
            MPVLib.setOptionString("cscale", "bilinear")
            MPVLib.setOptionString("dither-depth", "no")
            MPVLib.setOptionString("deband", "no")
            // rgba8 FBOs halve intermediate bandwidth vs rgba16f; measured 0 missed vsyncs at 1080p
            MPVLib.setOptionString("fbo-format", "rgba8")

            // Dolby Vision / HDR tone-mapping for HDR10 TVs
            MPVLib.setOptionString("tone-mapping", "hable") // native to vo=gpu (bt.2446a forced a fallback warning)
            MPVLib.setOptionString("hdr-compute-peak", "no")
            MPVLib.setOptionString("target-colorspace-hint", "yes")

            // AAudio first (low-latency multichannel on Android 14); 0.5 s buffer stops TrueHD 7.1 underruns
            val passthrough = prefs.audioPassthrough
            MPVLib.setOptionString("ao", if (passthrough) "audiotrack" else "aaudio,audiotrack,opensles")
            MPVLib.setOptionString("audio-spdif", if (passthrough) "ac3,eac3,dts,dts-hd,truehd" else "")
            MPVLib.setOptionString("sub-delay", startHandoff.subDelaySec.toString())
            MPVLib.setOptionString("pause", if (startHandoff.isPaused) "yes" else "no")
            MPVLib.setOptionString("audio-buffer", "0.5")
            MPVLib.setOptionString("audio-channels", "auto")
            MPVLib.setOptionString("ad-lavc-threads", "2")
            MPVLib.setOptionString("alang", langPreference(startHandoff.audioLang, prefs.preferredLanguages, "und"))
            MPVLib.setOptionString("slang", langPreference(startHandoff.subLang, prefs.preferredLanguages, null))
            if (startHandoff.subtitlesOff) MPVLib.setOptionString("sid", "no")

            // Fast startup + generous cache + silent Wi-Fi auto-reconnect for 4K Remuxes
            MPVLib.setOptionString("cache", "yes")
            MPVLib.setOptionString("cache-pause-initial", "yes")
            MPVLib.setOptionString("cache-pause-wait", "1")
            MPVLib.setOptionString("demuxer-max-bytes", "150MiB")
            MPVLib.setOptionString("demuxer-max-back-bytes", "50MiB")
            MPVLib.setOptionString("demuxer-readahead-secs", "25")
            MPVLib.setOptionString("network-timeout", "30")
            MPVLib.setOptionString("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5")

            // libmpv on Android has no fontconfig, so libass needs an explicit fonts dir or text never renders
            prepareSubtitleFontsDir()?.let { dir ->
                MPVLib.setOptionString("sub-fonts-dir", dir)
                MPVLib.setOptionString("osd-fonts-dir", dir)
                MPVLib.setOptionString("sub-font", "Roboto")
            }
            MPVLib.setOptionString("sub-auto", "fuzzy")
            MPVLib.setOptionString("sub-font-size", subFontSize(_state.value.subSize).toString())
            MPVLib.setOptionString("sub-color", subColor(_state.value.subBrightness))
            MPVLib.setOptionString("sub-border-size", "2.5")
            MPVLib.setOptionString("sub-border-color", "#CC000000")
            MPVLib.setOptionString("sub-shadow-offset", "1")
            MPVLib.setOptionString("sub-margin-y", "42")

            // Misc & network compatibility (export Android's system CA store so GnuTLS verifies HTTPS)
            MPVLib.setOptionString("ytdl", "no")
            val caBundle = prepareCaBundlePath()
            if (caBundle != null) {
                MPVLib.setOptionString("tls-ca-file", caBundle)
                MPVLib.setOptionString("tls-verify", "yes")
            } else {
                MPVLib.setOptionString("tls-verify", "no")
            }
            MPVLib.setOptionString("user-agent", USER_AGENT)
            MPVLib.setOptionString("save-position-on-quit", "no")
            MPVLib.setOptionString("keep-open", "yes")
            MPVLib.setOptionString("force-window", "yes")
            MPVLib.setOptionString("speed", startHandoff.playbackSpeed.toString())
            if (startHandoff.positionMs > 0L) {
                MPVLib.setOptionString("start", (startHandoff.positionMs / 1000.0).toString())
            }

            MPVLib.init()
            MPVLib.attachSurface(surface)
            MPVLib.addObserver(this)

            listOf(
                "time-pos" to MPVLib.MPV_FORMAT_DOUBLE,
                "duration" to MPVLib.MPV_FORMAT_DOUBLE,
                "pause" to MPVLib.MPV_FORMAT_FLAG,
                "eof-reached" to MPVLib.MPV_FORMAT_FLAG,
                "paused-for-cache" to MPVLib.MPV_FORMAT_FLAG,
                "cache-buffering-state" to MPVLib.MPV_FORMAT_INT64,
                "track-list/count" to MPVLib.MPV_FORMAT_INT64,
                "aid" to MPVLib.MPV_FORMAT_STRING,
                "sid" to MPVLib.MPV_FORMAT_STRING,
                "video-params/w" to MPVLib.MPV_FORMAT_INT64,
                "video-params/h" to MPVLib.MPV_FORMAT_INT64,
                "frame-drop-count" to MPVLib.MPV_FORMAT_INT64,
                "video-params/primaries" to MPVLib.MPV_FORMAT_STRING,
                "video-params/gamma" to MPVLib.MPV_FORMAT_STRING,
                "video-codec" to MPVLib.MPV_FORMAT_STRING,
                "hwdec-current" to MPVLib.MPV_FORMAT_STRING,
                "audio-codec-name" to MPVLib.MPV_FORMAT_STRING,
                "container-fps" to MPVLib.MPV_FORMAT_DOUBLE,
                "video-bitrate" to MPVLib.MPV_FORMAT_DOUBLE
            ).forEach { (name, format) -> MPVLib.observeProperty(name, format) }

            isInitialized = true

            applyAspect(_state.value.aspectMode)

            if (request.url.isNotBlank() && !hasLoadedFile) {
                hasLoadedFile = true
                MPVLib.command(arrayOf("loadfile", request.url, "replace"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize MPV", e)
            _state.update { it.copy(isBuffering = false, errorMessage = "Player init error: ${e.message}") }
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
        if (!isInitialized || width <= 0 || height <= 0) return
        setProp("android-surface-size", "${width}x$height")
    }

    override fun detachSurface() {
        currentSurface = null
        if (!isInitialized) return
        try {
            MPVLib.setOptionString("vo", "null")
            MPVLib.detachSurface()
        } catch (e: Exception) {
            Log.w(TAG, "detachSurface warning", e)
        }
    }

    override fun togglePlayPause() {
        if (!isInitialized) return
        MPVLib.setPropertyBoolean("pause", !_state.value.isPaused)
    }

    override fun setPaused(paused: Boolean) {
        if (!isInitialized) return
        MPVLib.setPropertyBoolean("pause", paused)
    }

    override fun seekRelative(seconds: Double) {
        if (!isInitialized) return
        MPVLib.command(arrayOf("seek", seconds.toString(), "relative+keyframes"))
    }

    override fun seekAbsolute(seconds: Double) {
        if (!isInitialized) return
        val clamped = seconds.coerceIn(0.0, _state.value.durationSec.coerceAtLeast(0.0))
        MPVLib.command(arrayOf("seek", clamped.toString(), "absolute+keyframes"))
    }

    override fun selectAudioTrack(trackId: Int) {
        if (!isInitialized) return
        MPVLib.setPropertyInt("aid", trackId)
        refreshTracksAndMetadata()
    }

    override fun selectSubtitleTrack(trackId: Int?) {
        if (!isInitialized) return
        if (trackId == null) MPVLib.setPropertyString("sid", "no") else MPVLib.setPropertyInt("sid", trackId)
        refreshTracksAndMetadata()
    }

    override fun adjustSubDelay(deltaSec: Double) {
        if (!isInitialized) return
        val next = Math.round((_state.value.subDelaySec + deltaSec) * 10) / 10.0
        MPVLib.setPropertyDouble("sub-delay", next)
        _state.update { it.copy(subDelaySec = next) }
    }

    override fun togglePreferredLanguage(code: String?) {
        val next = toggledLanguages(_state.value.preferredLanguages, code)
        prefs.preferredLanguages = next
        _state.update { it.copy(preferredLanguages = next) }
        if (isInitialized) {
            // Affects future auto-selection; the audio/subtitle track playing now is untouched.
            MPVLib.setPropertyString("alang", langPreference(null, next, "und"))
            MPVLib.setPropertyString("slang", langPreference(null, next, null))
        }
        refreshTracksAndMetadata()
    }

    override fun cycleSetting(setting: PlayerSetting) {
        val cur = _state.value
        when (setting) {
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
                setProp("sub-color", subColor(next))
                prefs.subBrightness = next
                _state.update { it.copy(subBrightness = next) }
            }
            PlayerSetting.SUB_DELAY -> adjustSubDelay(-_state.value.subDelaySec)
            PlayerSetting.SPEED -> {
                if (!isInitialized) return
                val next = PLAYBACK_SPEEDS.nextAfter { kotlin.math.abs(it - cur.playbackSpeed) < 0.05 }
                MPVLib.setPropertyDouble("speed", next)
                _state.update { it.copy(playbackSpeed = next) }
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
        return EngineHandoff(
            positionMs = getPositionMs(),
            playbackSpeed = s.playbackSpeed,
            audioLang = audio?.lang?.takeIf { it.isNotBlank() },
            subLang = sub?.lang?.takeIf { it.isNotBlank() },
            isPaused = s.isPaused,
            subDelaySec = s.subDelaySec,
            mpvAudioId = audio?.id,
            mpvSubtitleId = sub?.id,
            subtitlesOff = fileLoadedSuccessfully && sub == null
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

    /** Copies one system sans font into app storage (once) and returns that directory for libass. */
    private fun prepareSubtitleFontsDir(): String? = try {
        val dir = java.io.File(context.filesDir, "subfonts").apply { mkdirs() }
        val target = java.io.File(dir, "subfont.ttf")
        val source = listOf("Roboto-Regular.ttf", "RobotoStatic-Regular.ttf", "DroidSans.ttf", "NotoSans-Regular.ttf")
            .map { java.io.File("/system/fonts", it) }
            .firstOrNull { it.canRead() && it.length() > 0 }
        if (source != null && target.length() != source.length()) {
            source.copyTo(target, overwrite = true)
        }
        if (target.length() > 0) dir.absolutePath else null
    } catch (e: Exception) {
        Log.w(TAG, "Subtitle font setup failed", e)
        null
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

    /** Sets an mpv property only when initialized; never lets a rejected value crash playback. */
    private fun setProp(name: String, value: String) {
        if (!isInitialized) return
        try {
            MPVLib.setPropertyString(name, value)
        } catch (e: Exception) {
            Log.w(TAG, "setProperty $name=$value failed", e)
        }
    }

    override fun getPositionMs(): Long = (_state.value.positionSec * 1000.0).toLong().coerceAtLeast(0L)
    override fun getDurationMs(): Long = (_state.value.durationSec * 1000.0).toLong().coerceAtLeast(0L)

    override fun release() {
        probeScope.cancel()
        if (released) return
        released = true
        currentSurface = null
        if (!isInitialized) return
        try {
            MPVLib.removeObserver(this)
            MPVLib.detachSurface()
            MPVLib.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing MPV", e)
        } finally {
            isInitialized = false
        }
    }

    override fun event(eventId: Int) {
        when (eventId) {
            MPVLib.MPV_EVENT_FILE_LOADED -> {
                fileLoadedSuccessfully = true
                _state.update { it.copy(isBuffering = false, errorMessage = null) }
                request.externalSubtitles.filter { it.isNotBlank() }.forEach { subUrl ->
                    MPVLib.command(arrayOf("sub-add", subUrl, "auto"))
                }
                startHandoff.mpvAudioId?.let { MPVLib.setPropertyInt("aid", it) }
                startHandoff.mpvSubtitleId?.let { MPVLib.setPropertyInt("sid", it) }
                refreshTracksAndMetadata()
            }
            MPVLib.MPV_EVENT_VIDEO_RECONFIG,
            MPVLib.MPV_EVENT_AUDIO_RECONFIG -> refreshTracksAndMetadata()
            MPVLib.MPV_EVENT_PLAYBACK_RESTART -> _state.update { it.copy(isBuffering = false) }
            MPVLib.MPV_EVENT_END_FILE -> {
                if (released) return
                if (MPVLib.getPropertyBoolean("eof-reached") == true) {
                    _state.update { it.copy(hasEnded = true, isBuffering = false) }
                } else {
                    _state.update {
                        it.copy(isBuffering = false, hasEnded = false, errorMessage = if (fileLoadedSuccessfully) "Playback stopped before the end of the movie" else "Could not open stream — try another link or press Back")
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Double) {
        when (property) {
            "time-pos" -> {
                val now = System.currentTimeMillis()
                if (now - lastPosUpdateMs >= 250L) {
                    lastPosUpdateMs = now
                    _state.update { it.copy(positionSec = value) }
                }
            }
            "duration" -> _state.update { it.copy(durationSec = value) }
            "container-fps" -> {
                _state.update { it.copy(fps = value) }
                applySeamlessFrameRate(value.toFloat())
            }
            "video-bitrate" -> _state.update { it.copy(bitrateMbps = value / 1_000_000.0) }
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        when (property) {
            "eof-reached" -> if (value && !released && fileLoadedSuccessfully) {
                _state.update { it.copy(hasEnded = true, isBuffering = false) }
            }
            "pause" -> _state.update { it.copy(isPaused = value) }
            "paused-for-cache" -> _state.update { it.copy(isBuffering = value) }
        }
    }

    override fun eventProperty(property: String, value: Long) {
        when (property) {
            "cache-buffering-state" -> _state.update { it.copy(bufferPercent = value.toInt()) }
            "track-list/count" -> refreshTracksAndMetadata()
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
        when (property) {
            "aid", "sid" -> refreshTracksAndMetadata()
            "video-params/gamma", "video-params/primaries" -> updateHdrBadge()
            "video-codec" -> _state.update { it.copy(videoCodec = value.uppercase().take(12)) }
            "hwdec-current" -> _state.update { it.copy(decoderName = value.ifBlank { "software" }) }
            "audio-codec-name" -> _state.update { it.copy(audioBadge = audioBadgeFor(value)) }
        }
    }

    private fun applySeamlessFrameRate(fps: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (fps < 20f || fps > 120f) return
        if (kotlin.math.abs(fps - lastAppliedFps) < 0.05f) return
        val surface = currentSurface ?: return
        if (!surface.isValid) return
        try {
            lastAppliedFps = fps
            surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
        } catch (e: Exception) {
            Log.w(TAG, "setFrameRate skipped", e)
        }
    }

    private fun updateHdrBadge() {
        if (!isInitialized) return
        val gamma = MPVLib.getPropertyString("video-params/gamma")?.lowercase().orEmpty()
        val primaries = MPVLib.getPropertyString("video-params/primaries")?.lowercase().orEmpty()
        val badge = when {
            gamma.contains("pq") || gamma.contains("st2084") -> "HDR10"
            gamma.contains("hlg") -> "HLG"
            primaries.contains("bt.2020") -> "HDR"
            else -> ""
        }
        _state.update { it.copy(hdrBadge = badge) }
    }

    private fun refreshTracksAndMetadata() {
        if (!isInitialized) return
        try {
            val trackCount = MPVLib.getPropertyInt("track-list/count") ?: 0
            val audio = mutableListOf<MediaTrack>()
            val subs = mutableListOf<MediaTrack>()
            for (i in 0 until trackCount) {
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
            allAudio = audio
            allSubs = subs

            val langFilter = _state.value.preferredLanguages
            val filteredAudio = filterTracksByLanguage(audio, langFilter)
            val filteredSubs = filterTracksByLanguage(subs, langFilter)

            val chapCount = MPVLib.getPropertyInt("chapter-list/count") ?: 0
            val chapters = mutableListOf<MediaChapter>()
            for (i in 0 until chapCount) {
                val t = MPVLib.getPropertyDouble("chapter-list/$i/time") ?: -1.0
                if (t >= 0.0) {
                    val cTitle = MPVLib.getPropertyString("chapter-list/$i/title")?.takeIf { it.isNotBlank() } ?: "Chapter ${i + 1}"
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

            _state.update { current ->
                current.copy(
                    title = resolvedTitle,
                    audioTracks = filteredAudio,
                    subtitleTracks = filteredSubs,
                    chapters = chapters,
                    chapterPositions = chapters.map { it.timeSec }.filter { it > 0.0 }
                )
            }
            updateHdrBadge()
        } catch (e: Exception) {
            Log.w(TAG, "refreshTracksAndMetadata warning", e)
        }
    }
}

const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Google TV Streamer) AppleWebKit/537.36 GlassPlayer/2.0"
