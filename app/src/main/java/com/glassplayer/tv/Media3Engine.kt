package com.glassplayer.tv

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.TvProfile
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PlaybackBufferConfig(
    val minBufferMs: Int = 15_000,
    val maxBufferMs: Int = 60_000,
    val bufferForPlaybackMs: Int = 1_250,
    val bufferForPlaybackAfterRebufferMs: Int = 2_500,
    val backBufferMs: Int,
    val retainBackBufferFromKeyframe: Boolean
)

/**
 * Primary engine. MediaCodec decodes straight into the SurfaceView, so the HWC overlay plane gets
 * the native 3840x2160 buffer with its HDR10/HDR10+/HLG dataspace and the GPU barely works. Cinema
 * frame-rate matching is driven directly via [applySurfaceFrameRate] (seamless-only, see
 * [CINEMA_FRAME_RATE_CHANGE_STRATEGY]) with ExoPlayer's own switcher disabled.
 * Subtitles are not drawn by Media3: cues are exposed through [PlayerUiState.activeSubtitleText] /
 * [PlayerUiState.activeSubtitleImages] and rendered by Compose. Unplayable media calls
 * [onFallbackToMpv] with a full handoff.
 * All methods must be called on the main thread (the player's application looper).
 */
@OptIn(UnstableApi::class)
class Media3Engine(
    private val context: Context,
    private val request: MediaRequest,
    private val startHandoff: EngineHandoff = EngineHandoff(),
    private val onFallbackToMpv: (EngineHandoff) -> Unit
) : PlayerEngine {

    companion object {
        private const val TAG = "GlassPlayerMedia3"
        private const val TRACK_ID_STRIDE = 1000
        private const val SCRUB_SNAP_TOLERANCE_US = 1_500_000L
        private const val MIN_BUFFER_BYTES = 48 * 1024 * 1024
        private const val LOW_RAM_MAX_BUFFER_BYTES = 64 * 1024 * 1024
        private const val MAX_BUFFER_BYTES = 224 * 1024 * 1024
        private const val MIN_BUFFER_MS = 15_000
        private const val MAX_BUFFER_MS = 60_000
        private const val BUFFER_FOR_PLAYBACK_MS = 1_250
        private const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_500
        private const val LOW_RAM_BACK_BUFFER_MS = 6_000
        private const val STANDARD_BACK_BUFFER_MS = 12_000

        /**
         * Returns RAM-safe playback and rewind buffer timings for [DefaultLoadControl]:
         * - 1.25 s initial playback start and 2.5 s rebuffer resume.
         * - 12 s keyframe-retained back-buffer on standard/high-RAM TVs & phones for instant 0 ms
         *   `-10 s` rewind; compact 6 s back-buffer on low-RAM 1.5–2 GB sticks.
         */
        internal fun computePlaybackBufferConfig(isLowRamDevice: Boolean): PlaybackBufferConfig =
            PlaybackBufferConfig(
                minBufferMs = MIN_BUFFER_MS,
                maxBufferMs = MAX_BUFFER_MS,
                bufferForPlaybackMs = BUFFER_FOR_PLAYBACK_MS,
                bufferForPlaybackAfterRebufferMs = BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                backBufferMs = if (isLowRamDevice) LOW_RAM_BACK_BUFFER_MS else STANDARD_BACK_BUFFER_MS,
                retainBackBufferFromKeyframe = !isLowRamDevice
            )

        /**
         * Scales forward buffer to ~44% of VM maxHeap (at most 224 MiB; clamped to 64 MiB on
         * low-RAM 1.5–2 GB TV sticks so lmkd never kills playback). The caller further caps this to
         * the device-RAM budget ([DeviceMemoryBudget.media3BufferMiB]: 160 MiB on 4 GB-class boxes).
         */
        internal fun computeTargetBufferBytes(
            maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
            isLowRamDevice: Boolean = false
        ): Int {
            val maxCap = if (isLowRamDevice) LOW_RAM_MAX_BUFFER_BYTES else MAX_BUFFER_BYTES
            val scaled = (maxHeapBytes * 0.44).toLong()
            return scaled.coerceIn(MIN_BUFFER_BYTES.toLong(), maxCap.toLong()).toInt()
        }

        private val streamOkHttpClient: OkHttpClient by lazy {
            HubHttpClient.newBuilder()
                .cache(null)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .build()
        }
    }

    override val engineName = ENGINE_MEDIA3
    override val handlesAudioFocus = true

    private val prefs = PlayerPrefs(context)
    private val cleanInitialTitle = cleanTitle(request.title)
    private val mainHandler = Handler(Looper.getMainLooper())
    /** One Handler on the playback thread, reused by every seek's PTS-meter reset (was allocated per seek). */
    private val playbackHandler by lazy { Handler(player.playbackLooper) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var released = false
    private var fallbackTriggered = false
    private var firstReady = false
    private var firstFrameLogged = false
    private val engineCreatedElapsedMs = SystemClock.elapsedRealtime()
    /**
     * INVARIANT (see [ResumeSeekDriver]): while a resume seek is pending the reported position == the resume
     * target and nothing is rendered or heard at 0. Position reads use `resumeSeek.effectivePositionMs`; every
     * playWhenReady read/write uses `resumeSeek.intent`/`setIntent` (the player's own value is held false).
     */
    private val resumeSeek = ResumeSeekDriver(
        port = object : ResumeSeekPort {
            override fun setMediaItem(startPositionMs: Long?) {
                if (startPositionMs != null) player.setMediaItem(buildMediaItem(), startPositionMs) else player.setMediaItem(buildMediaItem())
            }
            override fun prepare() = player.prepare()
            override fun setSeekParameters(params: SeekParameters) = player.setSeekParameters(params)
            override fun seekTo(positionMs: Long) = player.seekTo(positionMs)
            override fun setPlayWhenReady(playWhenReady: Boolean) { player.playWhenReady = playWhenReady }
        },
        resumeMs = startHandoff.positionMs,
        scrubParams = SeekParameters(SCRUB_SNAP_TOLERANCE_US, 0L),
        initialPlayWhenReady = !startHandoff.isPaused,
        onResumeSeek = { target, landed ->
            GPStartup.mark("resume_seek", "target" to target, "landed" to landed)
            FlightRecorder.playback("resume_seek", "target=$target landed=$landed")
        }
    )
    private var rebufferCount = 0
    private var analyticsDropped = 0L
    private var attachedSurface: Surface? = null
    private var detectedFrameRate: Float = 0f
    private var lastAppliedFrameRate: Float = 0f
    /** The latest RAW colour signals (container, SPS VUI, decoder output); no verdicts are stored here. */
    private var signals = EvidenceSignals()
    /** HDR evidence for the frame-rate policy: always [evidenceOf] of [signals] (see [recomputeFrameRateEvidence]). */
    private var frameRateEvidence: ContentHdrEvidence = evidenceOf(signals)
    private var formatEvidenceReady = false
    /** The owner's per-title "Match frame rate" choice; changing it re-applies the match immediately. */
    private var frameRateOverride = startHandoff.frameRateOverride
    private var lastAppliedEvidence: ContentHdrEvidence? = null
    private var frameRateHold = false
    private var appliedWithDuration = false
    private var preHoldVolume = -1f
    // G1: policy-driven display mode matching; holds the loading screen (and mutes) during an ALWAYS switch.
    private val frameRateMatcher = FrameRateMatcher(context, prefs, { attachedSurface }, ::onFrameRateHold)
    @Volatile private var subtitleDelayUs = Math.round(startHandoff.subDelaySec * 1_000_000)
    private var httpFilename: String? = null
    private var probedTitle: String? = null
    /** The rate came from the decoder Format (or the container's DefaultDuration): no PTS measurement needed. */
    @Volatile private var fpsFromFormat = false
    @Volatile private var declaredFpsApplied = false
    @Volatile private var ptsFpsApplied = false
    /** Media3 Format.id of the selected video track (= Matroska TrackNumber) and the probed DefaultDurations to match it with. */
    @Volatile private var selectedVideoFormatId: String? = null
    private var probedVideoDurationsNs: Map<Long, Long> = emptyMap()
    /** Rate from rendered sample PTS spans (never wall-clock); add() AND reset() both run on the playback thread. */
    private val ptsMeter = PtsFrameRateMeter()
    private var bitrateFromFormat = false
    private val transferredBytes = java.util.concurrent.atomic.AtomicLong(0L)
    private var bitrateBaseBytes = 0L
    private var bitrateBaseMs = startHandoff.positionMs.coerceAtLeast(0L)
    private val extraSubtitles = mutableListOf<MediaItem.SubtitleConfiguration>()
    private val addedExternalSubtitlesById = mutableListOf<Pair<String, ExternalSubtitleSpec>>()
    private var liveSubtitleCounter = 0
    private var pendingSelectSubId: String? = null

    /** Counts media bytes on the loader thread so the HUD can show the real stream bitrate. */
    private val transferListener = object : androidx.media3.datasource.TransferListener {
        override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            transferredBytes.addAndGet(bytesTransferred.toLong())
        }
    }

    private val _state = MutableStateFlow(
        PlayerUiState(
            engineName = ENGINE_MEDIA3,
            supportedSettings = MEDIA3_SETTINGS,
            title = cleanInitialTitle.ifBlank { titleFromUrl(request.url).ifBlank { "Now Playing" } },
            isBuffering = true,
            aspectMode = prefs.aspectMode,
            subSize = prefs.subSize,
            subBrightness = prefs.subBrightness,
            preferredLanguages = prefs.preferredLanguages,
            nightMode = prefs.nightMode,
            dialogueBoost = prefs.dialogueBoost || prefs.nightMode,
            audioPassthrough = AudioDspGate.passthroughActive(resolvePassthroughFormats(context, prefs)),
            passthroughMode = prefs.passthroughMode,
            isPaused = startHandoff.isPaused,
            positionSec = resumeSeek.effectivePositionMs(0L).coerceAtLeast(0L) / 1000.0, // INVARIANT: resume target, not 0
            subDelaySec = startHandoff.subDelaySec,
            frameRateOverride = startHandoff.frameRateOverride,
            audioDelaySec = 0.0,
            autoSkipIntro = prefs.autoSkipIntro,
            showStats = prefs.showStats,
            playbackSpeed = startHandoff.playbackSpeed,
            hwdecMode = "mediacodec"
        )
    )
    override val state: StateFlow<PlayerUiState> = _state.asStateFlow().also { frameRateMatcher.followPlaybackStop(scope, it) }

    private val trackSelector = DefaultTrackSelector(context).apply {
        val initialSubLang = startHandoff.subLang
            ?: prefs.preferredSubtitleLanguage.takeUnless { it.equals("off", ignoreCase = true) }
        val disableSubsInitially = shouldDisableSubtitlesOnInit(startHandoff, prefs.preferredSubtitleLanguage)
        setParameters(
            buildUponParameters()
                // English first so an English film never opens on its Russian dub; carried-over choice wins
                .setPreferredAudioLanguages(*preferredLangs(startHandoff.audioLang, prefs.preferredLanguages))
                .setPreferredTextLanguages(*preferredLangs(initialSubLang, prefs.preferredLanguages))
                .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_FORCED)
                .setSelectUndeterminedTextLanguage(false)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, disableSubsInitially)
                .apply { startHandoff.media3Overrides.forEach { addOverride(it) } }
        )
    }

    private val player: ExoPlayer = run {
        // PREFER only matters if decoder extensions (ffmpeg/av1) are bundled; none are, so MediaCodec is used.
        val renderers = object : DefaultRenderersFactory(context) {
            @Suppress("DEPRECATION")
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): DefaultAudioSink {
                val resolved = resolvePassthroughFormats(context, prefs)
                val passthrough = AudioDspGate.passthroughActive(resolved)
                // A context-builder enables route detection and overrides explicit capabilities, so use the
                // no-context builder (PCM-only default) and hand it system capabilities filtered to the
                // resolved set: the same set mpv's audio-spdif list is built from.
                val builder = DefaultAudioSink.Builder()
                if (passthrough) {
                    val system = androidx.media3.exoplayer.audio.AudioCapabilities
                        .getCapabilities(context, AudioAttributes.DEFAULT, null)
                    builder.setAudioCapabilities(
                        androidx.media3.exoplayer.audio.AudioCapabilities(
                            PassthroughEncodings.advertised(resolved) { system.supportsEncoding(it) },
                            system.maxChannelCount
                        )
                    )
                }
                val dialogueBoostProcessor = DialogueBoostAudioProcessor().apply {
                    enabled = (prefs.dialogueBoost || prefs.nightMode) && !passthrough
                }
                return builder.setAudioProcessors(arrayOf(dialogueBoostProcessor))
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }

            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>
            ) {
                super.buildVideoRenderers(
                    context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                    eventHandler, eventListener, allowedVideoJoiningTimeMs, out
                )
                // Swap the stock MediaCodec video renderer for one that picks the DV decoder per Format
                // (profile known from format.codecs), instead of a mime-only selector + late hint.
                val i = out.indexOfFirst { it is androidx.media3.exoplayer.video.MediaCodecVideoRenderer }
                if (i >= 0) {
                    val renderer = DvAwareVideoRenderer(
                        DvAwareVideoRenderer.builder(
                            context, mediaCodecSelector, allowedVideoJoiningTimeMs,
                            enableDecoderFallback, eventHandler, eventListener, DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
                        ),
                        displayDv = { displaySupportsDolbyVision(context) }
                    )
                    renderer.outputEvidenceListener = { t, hdr10Plus -> mainHandler.post { onOutputSignals(t, hdr10Plus) } }
                    out[i] = renderer
                }
            }

            override fun buildTextRenderers(
                context: Context,
                output: TextOutput,
                looper: Looper,
                mode: Int,
                out: ArrayList<Renderer>
            ) {
                val start = out.size
                super.buildTextRenderers(context, output, looper, mode, out)
                for (i in start until out.size) {
                    out[i] = object : ForwardingRenderer(out[i]) {
                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                            super.render((positionUs - subtitleDelayUs).coerceAtLeast(0L), elapsedRealtimeUs)
                        }
                    }
                }
            }
        }
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        val memBudget = com.glassplayer.tv.hub.data.DisplayCapabilities.currentMemoryBudget(context)
        val bufferConfig = computePlaybackBufferConfig(isLowRamDevice = memBudget.isCompact)
        val targetBytes = computeTargetBufferBytes(
            isLowRamDevice = memBudget.isCompact
        ).coerceAtMost(memBudget.media3BufferMiB * 1024 * 1024)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                bufferConfig.minBufferMs,
                bufferConfig.maxBufferMs,
                bufferConfig.bufferForPlaybackMs,
                bufferConfig.bufferForPlaybackAfterRebufferMs
            )
            .setBackBuffer(bufferConfig.backBufferMs, bufferConfig.retainBackBufferFromKeyframe)
            .setTargetBufferBytes(targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val http = OkHttpDataSource.Factory(streamOkHttpClient)
            .setUserAgent(USER_AGENT)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http).setTransferListener(transferListener))
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))
            )
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            .build()
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _state.update { it.copy(isBuffering = true) }
                    if (firstReady) {
                        rebufferCount++
                        FlightRecorder.playback(
                            "rebuffer",
                            "engine=Media3 count=$rebufferCount posMs=${player.currentPosition} dropped=$analyticsDropped",
                            FlightRecorder.Level.WARN
                        )
                    }
                }
                Player.STATE_READY -> {
                    _state.update { it.copy(isBuffering = frameRateHold, hasEnded = false, errorMessage = null, errorCode = null) }
                    reevaluateFrameRateForDuration()
                    if (!firstReady) {
                        firstReady = true
                        GPStartup.mark("ready")
                        val ttffMs = (SystemClock.elapsedRealtime() - engineCreatedElapsedMs).coerceAtLeast(0L)
                        FlightRecorder.playback(
                            "first_frame",
                            "engine=Media3 ttff=${ttffMs}ms title=${cleanInitialTitle.take(40)}"
                        )
                        // Resume seek (PREVIOUS_SYNC) is done or finished here, then the safety net (position still
                        // < 5 s) and the scrub tolerance: scrubs may snap to a keyframe up to 1.5 s early but never
                        // further, so the overlay's scrub preview never snaps back.
                        resumeSeek.onReady({ player.currentPosition }, { player.duration })
                    }
                }
                Player.STATE_ENDED -> {
                    frameRateMatcher.cancelProof()
                    _state.update { it.copy(hasEnded = true, isBuffering = false) }
                }
                Player.STATE_IDLE -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            frameRateMatcher.setPlaying(isPlaying)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // INVARIANT: report the caller's intent; the hold (false) while a resume seek is pending must not flicker the UI
            resumeSeek.onPlayerPlayWhenReady(playWhenReady)
            _state.update { it.copy(isPaused = !resumeSeek.intent) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (tracks.groups.isEmpty()) return
            if (checkUnsupportedMedia(tracks)) return
            selectPendingExternalSubtitleIfPresent(tracks)
            rebuildTracks(tracks)
            val videoFormat = tracks.groups
                .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                ?.let { group ->
                    (0 until group.length)
                        .firstOrNull { group.isTrackSelected(it) }
                        ?.let { group.getTrackFormat(it) }
                }
            // Container colour info absent/unspecified is not evidence: do not latch the policy on it (decoder format follows).
            if (videoFormat != null) applyFormatSignals(containerSignalsOf(context, videoFormat), isFinal = false)
            selectedVideoFormatId = videoFormat?.id
            val videoFps = videoFormat?.frameRate
            if (videoFps != null && videoFps > 0f) {
                updateVideoFrameRate(videoFps)
            } else {
                applyDeclaredDefaultDuration(probedVideoDurationsNs)
            }
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues
                .filter { it.bitmap == null }
                .mapNotNull { it.text?.toString()?.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            val images = cueGroup.cues.mapNotNull(::toSubtitleImage)
            _state.update { it.copy(activeSubtitleText = text, activeSubtitleImages = images) }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            _state.update {
                it.copy(
                    videoWidth = videoSize.width,
                    videoHeight = videoSize.height,
                    pixelAspectRatio = videoSize.pixelWidthHeightRatio.takeIf { r -> r > 0f } ?: 1f,
                    resolutionBadge = resolutionBadgeFor(videoSize.width, videoSize.height)
                )
            }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = refreshTitle()

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            reevaluateFrameRateForDuration()
            val prepared = isTimelinePrepared(
                isEmpty = timeline.isEmpty,
                isPlaceholder = !timeline.isEmpty &&
                    timeline.getWindow(0, androidx.media3.common.Timeline.Window()).isPlaceholder
            )
            resumeSeek.onTimeline(prepared)
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "PlaybackException ${error.errorCodeName} (${error.errorCode})", error)
            frameRateMatcher.cancelProof()
            FlightRecorder.error(
                FlightRecorder.Category.PLAYBACK,
                "media3_error",
                "code=${error.errorCodeName} (${error.errorCode}) posMs=${player.currentPosition}",
                error
            )
            when {
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                    player.seekToDefaultPosition()
                    player.prepare()
                }
                isEngineLimitation(error.errorCode) -> triggerFallback("${error.errorCodeName}")
                else -> _state.update {
                    it.copy(isBuffering = false, errorCode = error.errorCode, errorMessage = context.getString(R.string.player_error_stream, error.errorCodeName.removePrefix("ERROR_CODE_")))
                }
            }
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            // The true time-to-first-frame: the decoder has put a frame on the surface
            GPStartup.finish("rendered_first_frame")
            if (startHandoff.positionMs > 0L && !firstFrameLogged) {
                firstFrameLogged = true
                // INVARIANT check: the first rendered frame is at/after the landed position, never 0. Numbers only.
                FlightRecorder.playback("resume_first_frame", "pos=${player.currentPosition} target=${startHandoff.positionMs}")
            }
        }

        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            analyticsDropped += droppedFrames
            _state.update { it.copy(droppedFrames = maxOf(it.droppedFrames, analyticsDropped)) }
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            Log.i(TAG, "Video decoder: $decoderName (${initializationDurationMs} ms)")
            _state.update { it.copy(decoderName = decoderName) }
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            val color = format.colorInfo
            val dvDecision = dolbyVisionDecision(
                format.sampleMimeType,
                format.codecs,
                { displaySupportsDolbyVision(context) },
                MediaCodecDecoderCapability
            )
            Log.i(TAG, "Video format: ${format.sampleMimeType} ${format.codecs} ${format.width}x${format.height} @${format.frameRate} color=$color dv=$dvDecision")
            // Decoder input format is the final container-side signal (nothing known stays UNKNOWN -> seamless-only, fail closed).
            applyFormatSignals(containerSignalsOf(context, format), isFinal = true)
            val hdr = hdrChipOf(frameRateEvidence, request.hdrTag, TvProfile.current(context).knownHdrTypes)
            format.id?.let { selectedVideoFormatId = it }
            FlightRecorder.playback(
                "video_format",
                "engine=Media3 ${format.width}x${format.height} hdr=${hdr.ifBlank { "SDR" }} codec=${videoCodecLabel(format)} fps=${"%.2f".format(format.frameRate)}"
            )
            // Fall back to the rate already detected so late evidence still triggers a re-evaluation.
            val evalFps = format.frameRate.takeIf { f -> f > 0f } ?: detectedFrameRate
            if (evalFps > 0f) {
                updateVideoFrameRate(evalFps)
            }
            _state.update {
                it.copy(
                    hdrBadge = hdr, contentHdr = isHdrContentEvidence(frameRateEvidence),
                    videoCodec = videoCodecLabel(format),
                    fps = format.frameRate.takeIf { f -> f > 0f }?.toDouble()?.also { fpsFromFormat = true } ?: it.fps,
                    bitrateMbps = format.bitrate.takeIf { b -> b > 0 }?.let { b -> bitrateFromFormat = true; b / 1_000_000.0 } ?: it.bitrateMbps
                )
            }
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            _state.update { it.copy(audioBadge = audioBadgeFor(format.sampleMimeType ?: format.codecs.orEmpty())) }
        }

        override fun onPositionDiscontinuity(
            eventTime: AnalyticsListener.EventTime,
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                bitrateBaseBytes = transferredBytes.get()
                bitrateBaseMs = maxOf(newPosition.positionMs, player.bufferedPosition)
                // First 2 s after a seek are discarded and the PTS window restarts.
                postMeterReset({ r -> playbackHandler.post(r) }, ptsMeter)
            }
        }
    }

    init {
        startHandoff.addedExternalSubtitles
            .filter { it.uri.isNotBlank() }
            .forEach { spec ->
                val n = ++liveSubtitleCounter
                val subId = "glass-ext-live-$n"
                val parsedUri = if (spec.uri.startsWith("/")) Uri.fromFile(java.io.File(spec.uri)) else Uri.parse(spec.uri)
                val selectThis = spec.selected && !startHandoff.subtitlesOff
                val config = MediaItem.SubtitleConfiguration.Builder(parsedUri)
                    .setMimeType(subtitleMimeFor(spec.uri))
                    .setId(subId)
                    .setLabel(spec.label.ifBlank { context.getString(R.string.player_track_online_number, n) })
                    .apply { spec.lang?.takeIf { it.isNotBlank() }?.let { setLanguage(it) } }
                    .apply { if (selectThis) setSelectionFlags(C.SELECTION_FLAG_DEFAULT) }
                    .build()
                extraSubtitles.add(config)
                addedExternalSubtitlesById.add(subId to spec.copy(selected = selectThis))
                if (selectThis) {
                    pendingSelectSubId = subId
                }
            }
        player.addListener(playerListener)
        player.addAnalyticsListener(analyticsListener)
        player.setVideoFrameMetadataListener { presentationTimeUs, _, _, _ -> onFramePts(presentationTimeUs) }
        player.setPlaybackSpeed(startHandoff.playbackSpeed.toFloat())
        // Resume lands on the previous keyframe: ResumeSeekDriver seeks with PREVIOUS_SYNC once the period is
        // prepared (SeekParameters do not govern a start position or a pre-prepare seek). The 1.5 s snap
        // tolerance replaces PREVIOUS_SYNC at first READY.
        // playWhenReady is applied by resumeSeek.start(): held false until the deferred seek when resuming.
        GPStartup.mark("engine_create", "resumeMs" to startHandoff.positionMs)
        resumeSeek.start()
        startTicker()
        probeChapters()
    }

    private fun buildMediaItem(): MediaItem {
        val initialSubs = request.externalSubtitles.filter { it.isNotBlank() }.mapIndexed { i, url ->
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
                .setMimeType(subtitleMimeFor(url))
                .setId("glass-ext-$i")
                .setLabel(context.getString(R.string.player_track_external_number, i + 1))
                .build()
        }
        val subs = initialSubs + extraSubtitles
        return MediaItem.Builder()
            .setUri(request.url)
            .setMimeType(containerMimeFor(request.mimeType, request.url))
            .setSubtitleConfigurations(subs)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(cleanInitialTitle.ifBlank { null }).build())
            .build()
    }

    private fun selectPendingExternalSubtitleIfPresent(tracks: Tracks) {
        val targetSubId = pendingSelectSubId ?: return
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (ti in 0 until group.length) {
                val f = group.getTrackFormat(ti)
                if (f.id?.contains(targetSubId) == true) {
                    pendingSelectSubId = null
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, ti))
                        .build()
                    return
                }
            }
        }
    }

    /** Position/buffer/dropped-frame poller: ExoPlayer pushes no position events. */
    private fun startTicker() {
        scope.launch {
            while (isActive && !released) {
                val counters = player.videoDecoderCounters
                counters?.ensureUpdated()
                val decoderDropped = counters?.droppedBufferCount?.toLong() ?: 0L
                measureBitrate()
                val durationMs = player.duration
                val curPosMs = player.currentPosition.coerceAtLeast(0L)
                val aheadSec = (player.bufferedPosition - curPosMs).coerceAtLeast(0L) / 1000.0
                // INVARIANT: the resume target while the deferred seek is pending
                val reportedPosMs = resumeSeek.effectivePositionMs(curPosMs).coerceAtLeast(0L)
                _state.update {
                    it.copy(
                        positionSec = reportedPosMs / 1000.0,
                        durationSec = if (durationMs == C.TIME_UNSET) it.durationSec else durationMs / 1000.0,
                        bufferPercent = player.bufferedPercentage,
                        bufferedAheadSec = aheadSec,
                        droppedFrames = maxOf(it.droppedFrames, decoderDropped, analyticsDropped)
                    )
                }
                delay(250)
            }
        }
    }

    /**
     * Progressive files (MKV/MP4 remuxes) declare no bitrate: average = media bytes loaded since the last
     * seek / media time they cover. Network throughput would overstate it on a fast LAN.
     */
    private fun measureBitrate() {
        if (bitrateFromFormat) return
        val spanMs = player.bufferedPosition - bitrateBaseMs
        if (spanMs < 4_000) return
        val bytes = transferredBytes.get() - bitrateBaseBytes
        if (bytes > 0) _state.update { it.copy(bitrateMbps = bytes * 8.0 / spanMs / 1000.0) }
    }

    /**
     * Fallback rate when neither the Format nor the container declares one: sample presentation timestamps of
     * rendered frames (>= 240 frames, first 2 s after start/seek discarded), never wall-clock render counts.
     * Called on the playback thread for every rendered frame.
     */
    private fun onFramePts(presentationTimeUs: Long) {
        if (fpsFromFormat || declaredFpsApplied || ptsFpsApplied || released) return
        val fps = ptsMeter.add(presentationTimeUs) ?: return
        mainHandler.post {
            if (released || fpsFromFormat || declaredFpsApplied || ptsFpsApplied) return@post
            ptsFpsApplied = true
            Log.i(TAG, "PTS-span cinema fps=$fps (>=${PtsFrameRateMeter.MIN_FRAMES} frames) for missing-FPS container")
            _state.update { it.copy(fps = fps.toDouble()) }
            updateVideoFrameRate(fps)
        }
    }

    /** Matroska DefaultDuration of the selected video track = the declared rate (same authority as Format.frameRate). */
    private fun applyDeclaredDefaultDuration(durationsNs: Map<Long, Long>) {
        if (released || fpsFromFormat || declaredFpsApplied || durationsNs.isEmpty()) return
        val ns = selectedDefaultDurationNs(durationsNs, selectedVideoFormatId)
            ?: return // the selected track declares none (or its id is unknown among several): never borrow another track's rate
        val fps = FrameRateSnap.fromDefaultDurationNs(ns) ?: return
        declaredFpsApplied = true
        Log.i(TAG, "DefaultDuration=${ns}ns -> fps=$fps")
        _state.update { it.copy(fps = fps.toDouble()) }
        updateVideoFrameRate(fps)
    }

    private fun probeChapters() {
        if (isAdaptive(request.mimeType, request.url)) return
        scope.launch {
            delay(1_500L)
            if (released) return@launch
            val result = withContext(Dispatchers.IO) {
                runCatching { MkvProbe.probe(context, request.url) }.getOrNull()
            } ?: return@launch
            if (released) return@launch
            httpFilename = result.httpFilename
            probedVideoDurationsNs = result.videoDefaultDurationsNs
            applyDeclaredDefaultDuration(probedVideoDurationsNs)
            probedTitle = cleanTitle(result.title).ifBlank { null }
            _state.update {
                it.copy(
                    chapters = result.chapters,
                    chapterPositions = result.chapters.map { c -> c.timeSec }.filter { t -> t > 0.0 }
                )
            }
            refreshTitle()
        }
    }

    private fun refreshTitle() {
        val resolved = listOf(
            cleanInitialTitle,
            cleanTitle(httpFilename),
            titleFromUrl(request.url),
            probedTitle.orEmpty(),
            cleanTitle(player.mediaMetadata.title?.toString())
        ).firstOrNull { it.isNotBlank() } ?: "Now Playing"
        _state.update { it.copy(title = resolved) }
    }

    /**
     * Media3 silently plays without video/audio when no renderer supports a track type. That would be
     * a dead player, so hand over to mpv (software decode, DV tone-mapping, TrueHD/DTS decode) instead.
     */
    private fun checkUnsupportedMedia(tracks: Tracks): Boolean {
        val preferredLanguages = _state.value.preferredLanguages
        val videoTracks = videoProbes(tracks)
        val audioTracks = audioProbes(tracks)
        val reason = unsupportedMediaReason(
            videoTracks = videoTracks,
            audioTracks = audioTracks,
            preferredLanguages = preferredLanguages,
            displaySupportsDolbyVision = { displaySupportsDolbyVision(context) },
            decoders = MediaCodecDecoderCapability
        ) ?: return false
        triggerFallback(reason, clearAudioChoice = hasUnsupportedPreferredAudio(audioTracks, preferredLanguages))
        return true
    }

    private fun isEngineLimitation(code: Int): Boolean =
        code == PlaybackException.ERROR_CODE_UNSPECIFIED ||
            code == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK ||
            code in 3000..3999 || // parsing: unsupported/malformed container
            code in 4000..4999 || // decoder init/decoding/format unsupported (incl. DV P5/P7 on non-DV panels)
            code in 5000..5999    // AudioTrack init/write

    private fun triggerFallback(reason: String, clearAudioChoice: Boolean = false) {
        if (fallbackTriggered || released) return
        fallbackTriggered = true
        val rawHandoff = handoff()
        val handoff = if (clearAudioChoice) rawHandoff.copy(audioLang = null) else rawHandoff
        Log.w(TAG, "Falling back to MPV at ${handoff.positionMs} ms: $reason")
        FlightRecorder.playback(
            "engine_fallback",
            "from=Media3 to=MPV posMs=${handoff.positionMs} reason=$reason",
            FlightRecorder.Level.WARN
        )
        player.stop()
        // Post: never tear the player down from inside its own listener callback
        mainHandler.post { if (!released) onFallbackToMpv(handoff) }
    }

    private fun rebuildTracks(tracks: Tracks) {
        val audio = mutableListOf<MediaTrack>()
        val subs = mutableListOf<MediaTrack>()
        tracks.groups.forEachIndexed { gi, group ->
            if (group.type != C.TRACK_TYPE_AUDIO && group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (ti in 0 until group.length) {
                // Hide tracks this device cannot decode: selecting them would be a dead knob (MPV can play them)
                if (!group.isTrackSupported(ti, /* allowExceedsCapabilities = */ true)) continue
                val f = group.getTrackFormat(ti)
                val external = f.id?.contains("glass-ext") == true
                val track = MediaTrack(
                    id = gi * TRACK_ID_STRIDE + ti,
                    type = if (group.type == C.TRACK_TYPE_AUDIO) "audio" else "sub",
                    title = f.label.orEmpty(),
                    lang = f.language?.takeUnless { it == C.LANGUAGE_UNDETERMINED }.orEmpty(),
                    codec = codecLabel(f),
                    channels = f.channelCount.coerceAtLeast(0),
                    selected = group.isTrackSelected(ti),
                    forced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                    sdh = f.roleFlags and C.ROLE_FLAG_CAPTION != 0,
                    external = external
                )
                if (group.type == C.TRACK_TYPE_AUDIO) audio += track else subs += track
            }
        }
        val filter = _state.value.preferredLanguages
        val filteredAudio = dedupeTracks(filterTracksByLanguage(audio, filter))
        val filteredSubs = dedupeTracks(filterTracksByLanguage(subs, filter, extraKeepLang = prefs.preferredSubtitleLanguage))
        Log.i(TAG, "Tracks: audio=${filteredAudio.size}/${audio.size} subs=${filteredSubs.size}/${subs.size} selectedAudio=${audio.firstOrNull { it.selected }?.lang} selectedSub=${subs.firstOrNull { it.selected }?.lang ?: "off"}")
        _state.update { it.copy(audioTracks = filteredAudio, subtitleTracks = filteredSubs) }
    }

    private fun updateVideoFrameRate(rawFps: Float) {
        val normalized = normalizeCinemaFrameRate(rawFps) ?: return
        detectedFrameRate = normalized
        _state.update { it.copy(videoFrameRate = normalized) }
        val surface = attachedSurface
        if (!canApplyFrameRate(frameRateOverride, formatEvidenceReady, normalized)) return
        // Re-evaluate when the rate OR the evidence changed: a latched rate must not mask late evidence.
        if (surface != null && shouldReapplyFrameRate(normalized, lastAppliedFrameRate, frameRateEvidence, lastAppliedEvidence)) {
            lastAppliedFrameRate = normalized
            applyFrameRateMatch(normalized)
        }
    }

    private fun applyFrameRateMatch(fps: Float) {
        val durMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        appliedWithDuration = durMs > 0L
        lastAppliedEvidence = frameRateEvidence
        frameRateMatcher.apply(fps, frameRateEvidence, durMs, request.hdrTag, frameRateOverride)?.let { d ->
            _state.update { it.copy(frameRateDecision = d) }
        }
    }

    /** The ONE place the verdict is derived: [evidenceOf] over the latest raw [signals]. */
    private fun recomputeFrameRateEvidence() {
        frameRateEvidence = evidenceOf(signals)
        // The HUD / pause-line chip is a pure function of the same verdict (single source).
        val chip = hdrChipOf(frameRateEvidence, request.hdrTag, TvProfile.current(context).knownHdrTypes)
        _state.update { isHdrContentEvidence(frameRateEvidence).let { ch -> if (it.hdrBadge == chip && it.contentHdr == ch) it else it.copy(hdrBadge = chip, contentHdr = ch) } }
    }

    /**
     * Records the container / decoder-input-format signals. Uninformative ones (absent / unspecified) never overwrite
     * known ones and only mark the format evidence ready when [final] (the decoder input format).
     */
    private fun applyFormatSignals(c: EvidenceSignals, isFinal: Boolean) {
        fun known(t: Transfer) = t != Transfer.ABSENT && t != Transfer.UNSPECIFIED
        val informative = c.nativeDv || c.lumaBitDepth == 8 || known(c.containerTransfer) || known(c.bitstreamTransfer)
        if (informative || (isFinal && !formatEvidenceReady)) {
            signals = signals.copy(
                containerTransfer = c.containerTransfer,
                bitstreamTransfer = c.bitstreamTransfer,
                nativeDv = c.nativeDv,
                lumaBitDepth = c.lumaBitDepth
            )
        }
        val wasReady = formatEvidenceReady
        if (informative || isFinal) formatEvidenceReady = true
        recomputeFrameRateEvidence()
        // A rate that arrived before the evidence (DefaultDuration, PTS) was only stored: apply it now.
        if (shouldReplayOnEvidenceReady(wasReady, formatEvidenceReady, detectedFrameRate)) updateVideoFrameRate(detectedFrameRate)
    }

    /** Decoder output MediaFormat signals (transfer, HDR10+ info present): PQ/HLG/HDR10+ only, never SDR; main thread. */
    private fun onOutputSignals(transfer: Transfer, hdr10PlusInfo: Boolean) {
        val next = signals.copy(decoderTransfer = transfer, decoderHdr10Plus = signals.decoderHdr10Plus || hdr10PlusInfo)
        if (released || next == signals) return
        signals = next
        recomputeFrameRateEvidence()
        if (formatEvidenceReady && detectedFrameRate > 0f) updateVideoFrameRate(detectedFrameRate)
    }

    /** Owner's per-title choice (Settings sheet). Applies at once: restore the display, then re-run the one decision. */
    private fun setFrameRateOverride(next: TitleFrameRateOverride) {
        if (released || next == frameRateOverride) return
        frameRateOverride = next
        _state.update { it.copy(frameRateOverride = next) }
        val durMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        frameRateMatcher.restoreForOverride(
            attachedSurface, _state.value.frameRateDecision?.policy, detectedFrameRate, frameRateEvidence, durMs, request.hdrTag, next
        )
        lastAppliedFrameRate = 0f
        lastAppliedEvidence = null
        if (detectedFrameRate > 0f) updateVideoFrameRate(detectedFrameRate)
    }

    /**
     * frameRatePolicy depends on duration (short clips stay seamless-only). If the rate was applied
     * before the duration was known, re-evaluate once it is (STATE_READY / timeline change).
     */
    private fun reevaluateFrameRateForDuration() {
        if (released || appliedWithDuration) return
        if (attachedSurface == null || !canApplyFrameRate(frameRateOverride, formatEvidenceReady, detectedFrameRate)) return
        val dur = player.duration
        if (dur == C.TIME_UNSET || dur <= 0L) return
        lastAppliedFrameRate = detectedFrameRate
        applyFrameRateMatch(detectedFrameRate)
    }

    /** Loading screen + silence while an app-driven display mode switch is in flight (<= 3 s). */
    private fun onFrameRateHold(hold: Boolean) {
        if (released) return
        if (hold == frameRateHold) return
        frameRateHold = hold
        if (hold) {
            preHoldVolume = player.volume
            player.volume = 0f
            _state.update { it.copy(isBuffering = true) }
        } else {
            if (preHoldVolume >= 0f) player.volume = preHoldVolume
            preHoldVolume = -1f
            if (player.playbackState == Player.STATE_READY) _state.update { it.copy(isBuffering = false) }
        }
    }

    override fun attachSurface(surface: Surface) {
        if (released) return
        attachedSurface = surface
        player.setVideoSurface(surface)
        if (canApplyFrameRate(frameRateOverride, formatEvidenceReady, detectedFrameRate)) {
            lastAppliedFrameRate = detectedFrameRate
            applyFrameRateMatch(detectedFrameRate)
        }
    }

    override fun detachSurface() {
        if (released) return
        frameRateMatcher.restoreAndReset(attachedSurface)
        attachedSurface = null
        lastAppliedFrameRate = 0f
        lastAppliedEvidence = null
        appliedWithDuration = false
        player.clearVideoSurface()
    }

    /** MediaCodec output buffers keep the native video size; the view size only sets the HWC dest rect. */
    override fun onSurfaceSizeChanged(width: Int, height: Int) = Unit

    override fun togglePlayPause() {
        if (released) return
        if (shouldResumePlayAfterEndedSeek(player.playbackState == Player.STATE_ENDED)) {
            // Replay after the end: seek to 0 and keep playing (toggling would leave playWhenReady=false).
            player.seekTo(0)
            resumeSeek.cancelPending()
            resumeSeek.setIntent(true)
            _state.update { it.copy(hasEnded = false, positionSec = 0.0) }
            return
        }
        resumeSeek.setIntent(!resumeSeek.intent) // INVARIANT: intent, not the held player value
        syncPausedFromIntent()
    }

    override fun setPaused(paused: Boolean) {
        if (released) return
        resumeSeek.setIntent(!paused)
        syncPausedFromIntent()
    }

    /** While a resume seek is pending the player's playWhenReady never changes, so no listener callback updates the UI. */
    private fun syncPausedFromIntent() {
        _state.update { it.copy(isPaused = !resumeSeek.intent) }
    }

    override fun seekRelative(seconds: Double) {
        if (released) return
        seekAbsolute(resumeSeek.effectivePositionMs(player.currentPosition) / 1000.0 + seconds)
    }

    override fun seekAbsolute(seconds: Double) {
        if (released) return
        val durSec = _state.value.durationSec
        val clamped = if (durSec > 0) seconds.coerceIn(0.0, durSec) else seconds.coerceAtLeast(0.0)
        Log.i(TAG, "seek -> ${"%.1f".format(clamped)} s")
        player.seekTo((clamped * 1000).toLong())
        resumeSeek.cancelPending() // the user's seek wins over the deferred resume seek; un-hold only after it
        _state.update { it.copy(positionSec = clamped, hasEnded = false) }
    }

    override fun selectAudioTrack(trackId: Int) = selectTrack(C.TRACK_TYPE_AUDIO, trackId)

    override fun selectSubtitleTrack(trackId: Int?) {
        if (released) return
        if (trackId == null) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            _state.update { it.copy(activeSubtitleText = "", activeSubtitleImages = emptyList()) }
        } else {
            selectTrack(C.TRACK_TYPE_TEXT, trackId)
        }
    }

    override fun addAndSelectExternalSubtitle(uri: String, label: String, language: String?) {
        if (released || uri.isBlank()) return
        val n = ++liveSubtitleCounter
        val subId = "glass-ext-live-$n"
        val parsedUri = if (uri.startsWith("/")) Uri.fromFile(java.io.File(uri)) else Uri.parse(uri)
        val config = MediaItem.SubtitleConfiguration.Builder(parsedUri)
            .setMimeType(subtitleMimeFor(uri))
            .setId(subId)
            .setLabel(label.ifBlank { context.getString(R.string.player_track_online_number, n) })
            .apply { language?.takeIf { it.isNotBlank() }?.let { setLanguage(it) } }
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        extraSubtitles.add(config)
        for (i in addedExternalSubtitlesById.indices) {
            val (existingId, existingSpec) = addedExternalSubtitlesById[i]
            if (existingSpec.selected) {
                addedExternalSubtitlesById[i] = existingId to existingSpec.copy(selected = false)
            }
        }
        addedExternalSubtitlesById.removeAll { it.second.uri == uri }
        addedExternalSubtitlesById.add(
            subId to ExternalSubtitleSpec(
                uri = uri,
                label = label.ifBlank { "Online $n" },
                lang = language?.takeIf { it.isNotBlank() },
                selected = true
            )
        )
        pendingSelectSubId = subId

        // INVARIANT: effective position / driver intent, not the held player values. Re-setting the item with an
        // exact start supersedes the deferred resume seek, so cancel it AFTER setMediaItem; cancelPending() itself
        // restores playWhenReady from the driver intent (which this method never changes).
        val pos = resumeSeek.effectivePositionMs(player.currentPosition).coerceAtLeast(0L)
        player.setMediaItem(buildMediaItem(), pos)
        resumeSeek.cancelPending()
        player.prepare()
    }

    private fun selectTrack(type: Int, trackId: Int) {
        if (released) return
        val gi = trackId / TRACK_ID_STRIDE
        val ti = trackId % TRACK_ID_STRIDE
        val group = player.currentTracks.groups.getOrNull(gi) ?: return
        if (group.type != type || ti >= group.length) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, ti))
            .build()
    }

    override fun adjustSubDelay(deltaSec: Double) {
        if (released) return
        val tenths = Math.round((_state.value.subDelaySec + deltaSec) * 10).coerceIn(-600L, 600L)
        subtitleDelayUs = tenths * 100_000L
        _state.update { it.copy(subDelaySec = tenths / 10.0) }
    }

    override fun togglePreferredLanguage(code: String?) {
        if (released) return
        val next = toggledLanguages(_state.value.preferredLanguages, code)
        prefs.preferredLanguages = next
        _state.update { it.copy(preferredLanguages = next) }
        // Affects future track auto-selection only; the track playing now is never interrupted.
        val carried = _state.value
        trackSelector.setParameters(
            trackSelector.buildUponParameters()
                .setPreferredAudioLanguages(*preferredLangs(carried.audioTracks.firstOrNull { it.selected }?.lang, next))
                .setPreferredTextLanguages(*preferredLangs(carried.subtitleTracks.firstOrNull { it.selected }?.lang, next))
        )
        rebuildTracks(player.currentTracks)
    }

    override fun setPlaybackSpeed(speed: Double) {
        if (released) return
        val clamped = speed.coerceIn(0.25, 4.0)
        player.setPlaybackSpeed(clamped.toFloat())
        _state.update { it.copy(playbackSpeed = clamped) }
    }

    override fun setNightMode(enabled: Boolean) {
        if (released) return
        prefs.nightMode = enabled
        _state.update {
            it.copy(
                nightMode = enabled,
                dialogueBoost = prefs.dialogueBoost || enabled
            )
        }
    }

    override fun cycleSetting(setting: PlayerSetting) {
        if (released) return
        val cur = _state.value
        when (setting) {
            PlayerSetting.NIGHT_MODE -> setNightMode(!cur.nightMode)
            PlayerSetting.SLEEP_TIMER -> Unit // managed by MainActivity / MinimalGlassOverlay
            PlayerSetting.LANGUAGE_FILTER -> Unit // the overlay opens the Languages sheet instead
            PlayerSetting.SUB_SIZE -> {
                val next = SUB_SIZES.nextAfter { it.first == cur.subSize }.first
                prefs.subSize = next
                _state.update { it.copy(subSize = next) }
            }
            PlayerSetting.SUB_BRIGHTNESS -> {
                val next = SUB_BRIGHTNESS.nextAfter { it.first == cur.subBrightness }.first
                prefs.subBrightness = next
                _state.update { it.copy(subBrightness = next) }
            }
            PlayerSetting.SPEED -> {
                val next = PLAYBACK_SPEEDS.nextAfter { kotlin.math.abs(it - cur.playbackSpeed) < 0.05 }
                setPlaybackSpeed(next)
            }
            PlayerSetting.ASPECT -> {
                // Applied by MainActivity resizing the SurfaceView (letterbox / crop / forced ratio)
                val next = ASPECT_MODES.nextAfter { it == cur.aspectMode }
                prefs.aspectMode = next
                _state.update { it.copy(aspectMode = next) }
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
            // ENGINE is swapped by MainActivity; the rest are MPV-only and never shown here
            PlayerSetting.SUB_DELAY -> adjustSubDelay(-cur.subDelaySec)
            PlayerSetting.FRAME_RATE_OVERRIDE -> setFrameRateOverride(frameRateOverride.next())
            PlayerSetting.ENGINE, PlayerSetting.HWDEC -> Unit
        }
    }

    override fun handoff(): EngineHandoff {
        if (released) {
            val s = _state.value
            return EngineHandoff(
                positionMs = (s.positionSec * 1000).toLong().coerceAtLeast(0L),
                playbackSpeed = s.playbackSpeed,
                isPaused = s.isPaused,
                subDelaySec = s.subDelaySec,
                frameRateOverride = frameRateOverride,
                audioDelaySec = 0.0,
                externalAudioUrl = startHandoff.externalAudioUrl ?: request.externalAudioUrl,
                externalAudioLabel = startHandoff.externalAudioLabel ?: request.externalAudioLabel,
                addedExternalSubtitles = addedExternalSubtitlesById.map { it.second }
            )
        }
        val tracks = player.currentTracks
        fun selectedFormat(type: Int): Format? = tracks.groups.firstOrNull { it.type == type && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
        val textDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val sub = selectedFormat(C.TRACK_TYPE_TEXT)
        val selectedSubId = sub?.id
        val carriedSubtitles = addedExternalSubtitlesById.map { (subId, spec) ->
            val isSelected = !textDisabled && (
                selectedSubId?.contains(subId) == true ||
                    (selectedSubId == null && pendingSelectSubId == subId)
                )
            spec.copy(selected = isSelected)
        }
        return EngineHandoff(
            // INVARIANT: resume target while the seek is pending (MPV fallback / source switch must not restart at 0)
            positionMs = resumeSeek.effectivePositionMs(player.currentPosition).coerceAtLeast(0L),
            playbackSpeed = _state.value.playbackSpeed,
            audioLang = selectedFormat(C.TRACK_TYPE_AUDIO)?.language,
            subLang = sub?.language,
            isPaused = !resumeSeek.intent,
            subDelaySec = _state.value.subDelaySec,
            frameRateOverride = frameRateOverride,
            audioDelaySec = 0.0,
            media3Overrides = player.trackSelectionParameters.overrides.values.toList(),
            subtitlesOff = textDisabled,
            externalAudioUrl = startHandoff.externalAudioUrl ?: request.externalAudioUrl,
            externalAudioLabel = startHandoff.externalAudioLabel ?: request.externalAudioLabel,
            addedExternalSubtitles = carriedSubtitles
        )
    }

    override fun getPositionMs(): Long =
        if (!released && Looper.myLooper() == Looper.getMainLooper()) {
            resumeSeek.effectivePositionMs(player.currentPosition).coerceAtLeast(0L) // INVARIANT: resume target while pending
        } else {
            (_state.value.positionSec * 1000.0).toLong().coerceAtLeast(0L)
        }

    override fun getDurationMs(): Long = (_state.value.durationSec * 1000).toLong().coerceAtLeast(0L)

    override fun release() {
        if (released) return
        frameRateMatcher.restoreAndReset(attachedSurface)
        resumeSeek.cancelPending(restoreIntent = false) // never un-hold a player that is being released
        released = true
        attachedSurface = null
        lastAppliedFrameRate = 0f
        scope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        player.removeListener(playerListener)
        player.removeAnalyticsListener(analyticsListener)
        player.release()
    }

    /** Carried-over choice first, then the user's Language Filter picks; English when nothing is picked. */
    private fun preferredLangs(carried: String?, picked: Set<String>): Array<String> {
        val lang = normalizedLang(carried).takeUnless { it.isBlank() || it == "und" }
        val base = LANGUAGE_OPTIONS.map { it.code }.filter { it in picked }.ifEmpty { listOf("en") }
        val ordered = listOfNotNull(lang?.let { l -> LANGUAGE_OPTIONS.firstOrNull { l in it.aliases }?.code ?: l }) + base
        return ordered.distinct().toTypedArray()
    }

    private fun toSubtitleImage(cue: Cue): SubtitleImage? {
        val bmp = cue.bitmap ?: return null
        val w = cue.size.takeIf { it != Cue.DIMEN_UNSET } ?: 0.5f
        val h = cue.bitmapHeight.takeIf { it != Cue.DIMEN_UNSET } ?: -1f
        var x = cue.position.takeIf { it != Cue.DIMEN_UNSET } ?: 0.5f
        val y = cue.line.takeIf { it != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION } ?: 0.85f
        when (cue.positionAnchor) {
            Cue.ANCHOR_TYPE_MIDDLE -> x -= w / 2f
            Cue.ANCHOR_TYPE_END -> x -= w
        }
        return SubtitleImage(bmp, x, y, w, h, cue.lineAnchor)
    }
}

internal data class VideoTrackProbe(
    val sampleMimeType: String?,
    val codecs: String?,
    val supported: Boolean,
    val selected: Boolean
)

internal data class AudioTrackProbe(
    val language: String?,
    val label: String?,
    val roleFlags: Int,
    val supported: Boolean
)

internal fun displaySupportsDolbyVision(context: Context): Boolean =
    TvProfile.current(context).supportsDolbyVision

/**
 * Decision for a Dolby Vision video track via [DolbyVisionPolicy.route]; null when the track is not DV.
 * An unparseable DV codecs string routes to MPV (never assumed supported).
 */
internal fun dolbyVisionDecision(
    sampleMimeType: String?,
    codecs: String?,
    displayDv: () -> Boolean,
    decoders: DecoderCapability
): DvDecision? {
    if (sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) return null
    return DolbyVisionPolicy.route(codecs, displayDv(), decoders).decision
}

internal fun isCommentaryAudio(label: String?, roleFlags: Int): Boolean =
    (roleFlags and (C.ROLE_FLAG_COMMENTARY or C.ROLE_FLAG_DESCRIBES_VIDEO)) != 0 ||
        label.orEmpty().contains("commentary", ignoreCase = true)

internal fun hasUnsupportedPreferredAudio(
    audioTracks: List<AudioTrackProbe>,
    preferredLanguages: Set<String>
): Boolean {
    if (audioTracks.isEmpty()) return false
    val allowedLangs = languageAliases(preferredLanguages.ifEmpty { setOf("en") })
    val preferred = audioTracks.filter {
        normalizedLang(it.language) in allowedLangs && !isCommentaryAudio(it.label, it.roleFlags)
    }
    return preferred.isNotEmpty() && preferred.none { it.supported }
}

internal fun unsupportedMediaReason(
    videoTracks: List<VideoTrackProbe>,
    audioTracks: List<AudioTrackProbe>,
    preferredLanguages: Set<String>,
    displaySupportsDolbyVision: () -> Boolean,
    decoders: DecoderCapability = MediaCodecDecoderCapability
): String? {
    if (videoTracks.isNotEmpty() && videoTracks.none { it.supported }) {
        return "no supported video decoder"
    }
    val activeOrOnlyVideo = videoTracks.firstOrNull { it.selected } ?: videoTracks.singleOrNull()
    if (activeOrOnlyVideo != null &&
        dolbyVisionDecision(
            activeOrOnlyVideo.sampleMimeType,
            activeOrOnlyVideo.codecs,
            displaySupportsDolbyVision,
            decoders
        ) == DvDecision.HANDOFF_MPV
    ) {
        return "Dolby Vision has no decodable native/base-layer path; needs mpv"
    }
    if (audioTracks.isNotEmpty()) {
        if (audioTracks.none { it.supported }) {
            return "no supported audio decoder"
        }
        if (hasUnsupportedPreferredAudio(audioTracks, preferredLanguages)) {
            return "no supported preferred-language audio decoder"
        }
    }
    return null
}

@OptIn(UnstableApi::class)
private fun videoProbes(tracks: Tracks): List<VideoTrackProbe> =
    tracks.groups
        .filter { it.type == C.TRACK_TYPE_VIDEO }
        .flatMap { group ->
            (0 until group.length).map { ti ->
                val format = group.getTrackFormat(ti)
                VideoTrackProbe(
                    sampleMimeType = format.sampleMimeType,
                    codecs = format.codecs,
                    supported = group.isTrackSupported(ti, /* allowExceedsCapabilities = */ true),
                    selected = group.isTrackSelected(ti)
                )
            }
        }

@OptIn(UnstableApi::class)
private fun audioProbes(tracks: Tracks): List<AudioTrackProbe> =
    tracks.groups
        .filter { it.type == C.TRACK_TYPE_AUDIO }
        .flatMap { group ->
            (0 until group.length).map { ti ->
                val format = group.getTrackFormat(ti)
                AudioTrackProbe(
                    language = format.language,
                    label = format.label,
                    roleFlags = format.roleFlags,
                    supported = group.isTrackSupported(ti, /* allowExceedsCapabilities = */ true)
                )
            }
        }

internal fun isAdaptive(mime: String?, url: String): Boolean {
    val m = mime.orEmpty().lowercase()
    val path = Uri.parse(url).path.orEmpty().lowercase()
    return m.contains("mpegurl") || m.contains("dash") || path.endsWith(".m3u8") || path.endsWith(".mpd")
}

private fun containerMimeFor(intentMime: String?, url: String): String? {
    val m = intentMime.orEmpty().lowercase()
    val path = Uri.parse(url).path.orEmpty().lowercase()
    return when {
        m.contains("mpegurl") || path.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
        m.contains("dash") || path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
        else -> null // progressive: let the extractors sniff (Stremio proxy URLs often have no extension)
    }
}

private fun subtitleMimeFor(url: String): String {
    val path = Uri.parse(url).path.orEmpty().lowercase()
    return when {
        path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
        path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
        path.endsWith(".ttml") || path.endsWith(".dfxp") || path.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}

private fun videoCodecLabel(f: Format): String = when (f.sampleMimeType) {
    MimeTypes.VIDEO_H265 -> "HEVC"
    MimeTypes.VIDEO_H264 -> "H264"
    MimeTypes.VIDEO_AV1 -> "AV1"
    MimeTypes.VIDEO_VP9 -> "VP9"
    MimeTypes.VIDEO_DOLBY_VISION -> "DOVI"
    else -> f.sampleMimeType.orEmpty().substringAfter('/').uppercase().take(12)
}

/** Subtitles parsed during extraction report APPLICATION_MEDIA3_CUES; the source format is in codecs. */
private fun codecLabel(f: Format): String = when (
    if (f.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) f.codecs else f.sampleMimeType
) {
    MimeTypes.AUDIO_E_AC3 -> "EAC3"
    MimeTypes.AUDIO_E_AC3_JOC -> "EAC3-JOC"
    MimeTypes.AUDIO_AC3 -> "AC3"
    MimeTypes.AUDIO_TRUEHD -> "TRUEHD"
    MimeTypes.AUDIO_AAC -> "AAC"
    MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
    MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS"
    MimeTypes.APPLICATION_SUBRIP -> "SRT"
    MimeTypes.TEXT_SSA -> "ASS"
    MimeTypes.TEXT_VTT -> "VTT"
    MimeTypes.APPLICATION_PGS -> "PGS"
    MimeTypes.APPLICATION_VOBSUB -> "VOBSUB"
    else -> (f.codecs ?: f.sampleMimeType.orEmpty()).substringAfter('/').removePrefix("x-").uppercase().take(10)
}
