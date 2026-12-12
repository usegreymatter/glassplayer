package com.glassplayer.tv

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import com.glassplayer.tv.hub.ui.isVoiceShortcutKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class ActiveSheet { NONE, SUBTITLES, ONLINE_SUBTITLES, AUDIO, SOURCES, CHAPTERS, CAST, SETTINGS, LANGUAGES }

private enum class HudPill { PLAY, REPLAY_10S, FAMILY_SKIP, NEXT_EPISODE, SUBTITLES, AUDIO, SOURCES, CHAPTERS, CAST, TOUCH_LOCK, SETTINGS }

private enum class TouchGestureMode { UNDECIDED, BRIGHTNESS, VOLUME, SCRUB, SPEED_2X, PINCH }

private enum class TouchVerticalIndicator { BRIGHTNESS, VOLUME }

private enum class AudioTapSyncStage { IDLE, WAITING_FOR_LIPS, WAITING_FOR_SOUND }

private val AUDIO_SYNC_PRESETS = listOf(
    "Bluetooth (-150ms)" to -150,
    "Soundbar (-80ms)" to -80
)

private sealed interface AudioSheetRow {
    data class ActiveExternalBanner(val label: String) : AudioSheetRow
    data class Track(val track: MediaTrack, val idx: Int) : AudioSheetRow
    data object TapToSync : AudioSheetRow
    data object QuickPresets : AudioSheetRow
    data object SoundTooEarly : AudioSheetRow
    data object SoundTooLate : AudioSheetRow
    data object ResetSync : AudioSheetRow
    data object ExternalAudioToggle : AudioSheetRow
    data class ExternalAudioCandidate(val id: String, val label: String, val idx: Int) : AudioSheetRow
}

private val AI_TRANSLATE_LANGS = listOf(
    "ar" to "Arabic",
    "en" to "English",
    "es" to "Spanish",
    "fr" to "French"
)

private val ONLINE_SUB_LANG_OPTIONS = listOf(
    "all" to "All",
    "en" to "English (en)",
    "ar" to "Arabic (ar)",
    "es" to "Spanish (es)",
    "fr" to "French (fr)",
    "de" to "German (de)",
    "tr" to "Turkish (tr)",
    "pt" to "Portuguese (pt)",
    "it" to "Italian (it)",
    "ja" to "Japanese (ja)",
    "ko" to "Korean (ko)",
    "hi" to "Hindi (hi)"
)

private val GlassFill = Color(0xB8111318)
private val GlassFillFocused = Color(0xE61F232C)
private val GlassBorder = Color(0x38FFFFFF)
private val GlassBorderFocused = Color(0xF5FFFFFF)

/** Neutral luminous accent used until the first video sample arrives. */
val DefaultMoodAccent = Color(0xFFDDE3EE)

private const val EXIT_GUARD_MS = 2_200L
private const val SCRUB_END_GUARD_SEC = 3.0
private const val UP_NEXT_TRIGGER_REMAINING_SEC = 15.0
private const val UP_NEXT_COUNTDOWN_SECONDS = 10
private val CREDITS_CHAPTER_REGEX = Regex("\\b(end\\s+)?(credits|outro)\\b", RegexOption.IGNORE_CASE)
private val POST_CREDITS_SCENE_REGEX = Regex("\\b(post|mid|after)[-\\s]?credits\\b", RegexOption.IGNORE_CASE)

private fun isPureCreditsChapterTitle(title: String): Boolean =
    CREDITS_CHAPTER_REGEX.containsMatchIn(title) && !POST_CREDITS_SCENE_REGEX.containsMatchIn(title)

internal fun findCreditsChapterStartSec(
    chapters: List<MediaChapter>,
    durationSec: Double
): Double? {
    if (durationSec <= 0.0 || chapters.isEmpty()) return null
    val minStartSec = durationSec * 0.84
    val sorted = chapters.sortedBy { it.timeSec }
    for (i in sorted.indices) {
        val ch = sorted[i]
        if (ch.timeSec < minStartSec) continue
        if (!isPureCreditsChapterTitle(ch.title)) continue
        val hasLaterNonCredits = sorted.drop(i + 1).any { later ->
            !isPureCreditsChapterTitle(later.title)
        }
        if (!hasLaterNonCredits) return ch.timeSec
    }
    return null
}

@Composable
fun MinimalGlassOverlay(
    state: PlayerUiState,
    onSetPaused: (Boolean) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekRelative: (Double) -> Unit,
    onSeekAbsolute: (Double) -> Unit,
    onSelectAudio: (Int) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onCycleSetting: (PlayerSetting) -> Unit,
    onToggleLanguage: (String?) -> Unit,
    onAdjustSubDelay: (Double) -> Unit,
    onExit: () -> Unit,
    onAdjustAudioDelay: (Double) -> Unit = {},
    moodAccent: Color = DefaultMoodAccent,
    engineToast: String? = null,
    onChromeVisibilityChanged: (Boolean) -> Unit = {},
    onVoiceClick: (() -> Unit)? = null,
    voiceOverlayVisible: Boolean = false,
    availableSources: List<SwitchableSource> = emptyList(),
    activeSourceId: String? = null,
    onSwitchSource: ((SwitchableSource, Long) -> Unit)? = null,
    nextEpisodeLabel: String? = null,
    onPlayNextEpisode: (() -> Unit)? = null,
    onSetPlaybackSpeed: ((Double) -> Unit)? = null,
    externalSkipSegments: List<SkippableSegment> = emptyList(),
    onlineSubtitles: List<OnlineSubtitleOption> = emptyList(),
    isSearchingOnlineSubtitles: Boolean = false,
    onSearchOnlineSubtitles: (() -> Unit)? = null,
    onSearchOnlineSubtitlesForLang: ((langCode: String) -> Unit)? = null,
    onSelectOnlineSubtitle: ((OnlineSubtitleOption, onLoaded: (uri: String, label: String, lang: String?) -> Unit) -> Unit)? = null,
    onAddAndSelectExternalSubtitle: ((uri: String, label: String, language: String?) -> Unit)? = null,
    sleepTimerMode: SleepTimerMode = SleepTimerMode.OFF,
    sleepTimerRemainingMs: Long? = null,
    onSetSleepTimer: ((SleepTimerMode) -> Unit)? = null,
    castMembers: List<XRayCastMember> = emptyList(),
    onSubDelayChanged: ((Double) -> Unit)? = null,
    onSetSubDelay: ((Double) -> Unit)? = null,
    onWhatDidTheySay: (() -> Unit)? = null,
    onRequestNextSrtCue: ((positionSec: Double) -> Pair<Double, String>?)? = null,
    isTranslatingSubtitles: Boolean = false,
    onTranslateSubtitles: ((targetLang: String, onLoaded: (uri: String, label: String, lang: String) -> Unit) -> Unit)? = null,
    aiChapters: List<MediaChapter> = emptyList(),
    isGeneratingAiChapters: Boolean = false,
    onGenerateAiChapters: (() -> Unit)? = null,
    watchPartyRoomCode: String? = null,
    audioOutputBadge: String = "",
    onApplyAudioDelayMs: ((Int) -> Unit)? = null,
    externalAudioCandidates: List<Pair<String, String>> = emptyList(),
    activeExternalAudioLabel: String? = null,
    isMergingExternalAudio: Boolean = false,
    onSelectExternalAudioId: ((String) -> Unit)? = null,
    onClearExternalAudio: (() -> Unit)? = null,
    onUpNextVisible: (() -> Unit)? = null,
    panicSkipSeconds: Int = 45,
    isInPictureInPicture: Boolean = false
) {
    if (isInPictureInPicture) {
        LaunchedEffect(Unit) { onChromeVisibilityChanged(false) }
        return
    }

    var hudVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf(ActiveSheet.NONE) }
    var focusedPill by remember { mutableStateOf(HudPill.PLAY) }
    var focusOnTimeline by remember { mutableStateOf(false) }
    var sheetFocusIndex by remember { mutableIntStateOf(0) }
    var exitArmed by remember { mutableStateOf(false) }
    var exitArmNonce by remember { mutableIntStateOf(0) }
    var dismissedSkipSegmentId by remember { mutableStateOf<String?>(null) }
    var seekToast by remember { mutableStateOf<String?>(null) }
    var seekToastNonce by remember { mutableIntStateOf(0) }
    var scrubPreviewSec by remember { mutableStateOf<Double?>(null) }
    var scrubBaseSec by remember { mutableDoubleStateOf(0.0) }
    var scrubStreak by remember { mutableIntStateOf(0) }
    var scrubDir by remember { mutableIntStateOf(0) }
    var scrubCommitNonce by remember { mutableIntStateOf(0) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var tapSyncCue by remember { mutableStateOf<Pair<Double, String>?>(null) }
    var tapSyncFocusConfirm by remember { mutableStateOf(true) }
    var aiTranslateLangIndex by remember { mutableIntStateOf(0) }
    var onlineSubLangIndex by remember { mutableIntStateOf(0) }
    var audioTapSyncStage by remember { mutableStateOf(AudioTapSyncStage.IDLE) }
    var audioTapVisualMs by remember { mutableLongStateOf(0L) }
    var audioTapConfirmMsg by remember { mutableStateOf<String?>(null) }
    var audioTapConfirmNonce by remember { mutableIntStateOf(0) }
    var audioPresetIndex by remember { mutableIntStateOf(0) }
    var externalAudioExpanded by remember { mutableStateOf(false) }
    var isTouchLocked by remember { mutableStateOf(false) }
    var unlockPillVisible by remember { mutableStateOf(false) }
    var unlockPillNonce by remember { mutableIntStateOf(0) }
    val focusRequester = remember { FocusRequester() }

    val audioSheetRows = remember(
        activeExternalAudioLabel,
        state.audioTracks,
        state.audioDelaySec,
        externalAudioCandidates,
        externalAudioExpanded
    ) {
        buildList {
            if (!activeExternalAudioLabel.isNullOrBlank()) {
                add(AudioSheetRow.ActiveExternalBanner(activeExternalAudioLabel))
            }
            state.audioTracks.forEachIndexed { idx, track ->
                add(AudioSheetRow.Track(track, idx))
            }
            add(AudioSheetRow.TapToSync)
            add(AudioSheetRow.QuickPresets)
            add(AudioSheetRow.SoundTooEarly)
            add(AudioSheetRow.SoundTooLate)
            if (abs(state.audioDelaySec) > 0.005) {
                add(AudioSheetRow.ResetSync)
            }
            if (externalAudioCandidates.isNotEmpty()) {
                add(AudioSheetRow.ExternalAudioToggle)
                if (externalAudioExpanded) {
                    externalAudioCandidates.forEachIndexed { idx, (id, label) ->
                        add(AudioSheetRow.ExternalAudioCandidate(id, label, idx))
                    }
                }
            }
        }
    }

    val resolvedChapters = remember(state.chapters, aiChapters) {
        effectiveChapters(state.chapters, aiChapters)
    }
    val resolvedChapterPositions = remember(state.chapterPositions, resolvedChapters) {
        if (state.chapterPositions.isNotEmpty()) state.chapterPositions else resolvedChapters.map { it.timeSec }
    }
    val chaptersPillVisible = resolvedChapters.isNotEmpty() || onGenerateAiChapters != null

    val hasOnlineSubSearch = onSearchOnlineSubtitles != null || onSearchOnlineSubtitlesForLang != null
    val subTrackCount = state.subtitleTracks.size
    val subSearchRowIdx = if (hasOnlineSubSearch) subTrackCount + 1 else -1
    val subTimingRowIdx = subTrackCount + 1 + (if (hasOnlineSubSearch) 1 else 0)
    val subTapSyncRowIdx = if (onRequestNextSrtCue != null) {
        subTimingRowIdx + 1
    } else -1
    val subAiTranslateRowIdx = if (onTranslateSubtitles != null) {
        subTimingRowIdx + 1 + (if (onRequestNextSrtCue != null) 1 else 0)
    } else -1
    val subSheetMaxIdx = subTimingRowIdx +
        (if (onRequestNextSrtCue != null) 1 else 0) +
        (if (onTranslateSubtitles != null) 1 else 0)

    val effectiveNextLabel = nextEpisodeLabel
    val effectivePlayNext = onPlayNextEpisode
    val nextEpPillVisible = !effectiveNextLabel.isNullOrBlank() && effectivePlayNext != null
    var upNextCancelled by remember(effectiveNextLabel) { mutableStateOf(false) }
    var upNextTriggered by remember(effectiveNextLabel) { mutableStateOf(false) }
    var upNextCountdownSec by remember(effectiveNextLabel) { mutableIntStateOf(UP_NEXT_COUNTDOWN_SECONDS) }
    var upNextFocusPlay by remember(effectiveNextLabel) { mutableStateOf(true) }

    // Keep seek tracking helper cleanly no-op (floating Buffering Rescue pill removed to avoid distracting movie overlays)
    fun seekAbsoluteWithTracking(targetSec: Double) {
        onSeekAbsolute(targetSec)
    }

    fun seekRelativeWithTracking(deltaSec: Double) {
        onSeekRelative(deltaSec)
    }

    fun adjustSubDelayWithCallback(deltaSec: Double) {
        val nextDelay = Math.round((state.subDelaySec + deltaSec) * 10).coerceIn(-600L, 600L) / 10.0
        onAdjustSubDelay(deltaSec)
        onSubDelayChanged?.invoke(nextDelay)
    }

    fun setSubDelayExact(targetSec: Double) {
        val clamped = Math.round(targetSec * 100.0).coerceIn(-6000L, 6000L) / 100.0
        if (onSetSubDelay != null) {
            onSetSubDelay(clamped)
        } else {
            onAdjustSubDelay(clamped - state.subDelaySec)
        }
        onSubDelayChanged?.invoke(clamped)
    }

    fun triggerOnlineSubSearch(langCode: String) {
        if (onSearchOnlineSubtitlesForLang != null) {
            onSearchOnlineSubtitlesForLang(langCode)
        } else {
            onSearchOnlineSubtitles?.invoke()
        }
    }

    fun cycleOnlineSubLang(delta: Int) {
        val size = ONLINE_SUB_LANG_OPTIONS.size
        val nextIdx = (onlineSubLangIndex + delta + size) % size
        onlineSubLangIndex = nextIdx
        triggerOnlineSubSearch(ONLINE_SUB_LANG_OPTIONS[nextIdx].first)
    }

    fun applyTapSync(cueStartSec: Double) {
        val delay = computeTapSyncDelaySec(cueStartSec, state.positionSec)
        if (onSetSubDelay != null) {
            onSetSubDelay(delay)
        } else {
            onAdjustSubDelay(delay - state.subDelaySec)
        }
        onSubDelayChanged?.invoke(delay)
        tapSyncCue = null
        seekToast = String.format(Locale.US, "Subtitles synced (%+.1fs)", delay)
        seekToastNonce++
    }

    fun startTapToSync() {
        val cue = onRequestNextSrtCue?.invoke(state.positionSec)
        activeSheet = ActiveSheet.NONE
        if (cue != null) {
            tapSyncCue = cue
            tapSyncFocusConfirm = true
            hudVisible = false
        } else {
            seekToast = "No upcoming SRT cue found"
            seekToastNonce++
            hudVisible = true
            interactionNonce++
        }
    }

    fun applyAudioDelayMs(targetMs: Int) {
        val clampedMs = AudioSyncHelper.clampAndRoundDelayMs(targetMs)
        if (onApplyAudioDelayMs != null) {
            onApplyAudioDelayMs(clampedMs)
        } else {
            onAdjustAudioDelay((clampedMs / 1000.0) - state.audioDelaySec)
        }
    }

    fun applyAudioPreset(presetIdx: Int) {
        val (label, delayMs) = AUDIO_SYNC_PRESETS[presetIdx.coerceIn(0, AUDIO_SYNC_PRESETS.lastIndex)]
        audioPresetIndex = presetIdx.coerceIn(0, AUDIO_SYNC_PRESETS.lastIndex)
        audioTapSyncStage = AudioTapSyncStage.IDLE
        applyAudioDelayMs(delayMs)
        seekToast = "Audio sync: $label"
        seekToastNonce++
    }

    LaunchedEffect(audioTapSyncStage) {
        if (audioTapSyncStage == AudioTapSyncStage.WAITING_FOR_SOUND) {
            delay(3_000)
            audioTapSyncStage = AudioTapSyncStage.IDLE
            seekToast = "Tap-to-sync timed out — try again"
            seekToastNonce++
        }
    }

    fun handleAudioTapSyncClick() {
        if (state.isPaused) {
            audioTapSyncStage = AudioTapSyncStage.IDLE
            seekToast = "Unpause to use Tap to Sync"
            seekToastNonce++
            return
        }
        when (audioTapSyncStage) {
            AudioTapSyncStage.IDLE -> {
                audioTapConfirmMsg = null
                audioTapSyncStage = AudioTapSyncStage.WAITING_FOR_LIPS
            }
            AudioTapSyncStage.WAITING_FOR_LIPS -> {
                audioTapVisualMs = SystemClock.elapsedRealtime()
                audioTapSyncStage = AudioTapSyncStage.WAITING_FOR_SOUND
            }
            AudioTapSyncStage.WAITING_FOR_SOUND -> {
                val audioTapMs = SystemClock.elapsedRealtime()
                val rawGapMs = audioTapMs - audioTapVisualMs
                if (rawGapMs > 2_500L) {
                    audioTapSyncStage = AudioTapSyncStage.IDLE
                    seekToast = "Tap-to-sync timed out — try again"
                    seekToastNonce++
                    return
                }
                // Ignore tiny <=35ms double-tap jitter without biasing real lip-sync offsets.
                val effectiveGapMs = if (rawGapMs <= 35L) 0L else rawGapMs
                val adjustedAudioTapMs = audioTapVisualMs + effectiveGapMs
                val deltaMs = AudioSyncHelper.computeTapSyncDeltaMs(audioTapVisualMs, adjustedAudioTapMs)
                val currentDelayMs = Math.round(state.audioDelaySec * 1000.0).toInt()
                val nextDelayMs = AudioSyncHelper.clampAndRoundDelayMs(currentDelayMs + deltaMs)
                applyAudioDelayMs(nextDelayMs)
                val msg = when {
                    deltaMs == 0 -> "Synced! Already in sync"
                    deltaMs < 0 -> "Synced! Shifted ${-deltaMs}ms earlier"
                    else -> "Synced! Shifted ${deltaMs}ms later"
                }
                audioTapConfirmMsg = msg
                audioTapConfirmNonce++
                seekToast = msg
                seekToastNonce++
                audioTapSyncStage = AudioTapSyncStage.IDLE
            }
        }
    }

    fun triggerAiTranslate(langCode: String, langLabel: String) {
        if (isTranslatingSubtitles) return
        val translate = onTranslateSubtitles ?: return
        translate(langCode) { uri, label, lang ->
            onAddAndSelectExternalSubtitle?.invoke(uri, label, lang)
        }
        seekToast = "Translating subtitles to $langLabel..."
        seekToastNonce++
    }

    LaunchedEffect(hudVisible, activeSheet, voiceOverlayVisible, tapSyncCue != null) {
        if (!voiceOverlayVisible) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    LaunchedEffect(chaptersPillVisible) {
        if (!chaptersPillVisible && focusedPill == HudPill.CHAPTERS) {
            focusedPill = HudPill.SETTINGS
        }
    }

    LaunchedEffect(nextEpPillVisible) {
        if (!nextEpPillVisible && focusedPill == HudPill.NEXT_EPISODE) {
            focusedPill = HudPill.PLAY
        }
    }

    LaunchedEffect(availableSources.size) {
        if (availableSources.size <= 1) {
            if (focusedPill == HudPill.SOURCES) focusedPill = HudPill.SETTINGS
            if (activeSheet == ActiveSheet.SOURCES) activeSheet = ActiveSheet.NONE
        }
    }

    LaunchedEffect(castMembers.isNotEmpty()) {
        if (castMembers.isEmpty()) {
            if (focusedPill == HudPill.CAST) focusedPill = HudPill.SETTINGS
            if (activeSheet == ActiveSheet.CAST) activeSheet = ActiveSheet.NONE
        }
    }

    LaunchedEffect(onlineSubtitles.size, isSearchingOnlineSubtitles) {
        if (activeSheet == ActiveSheet.ONLINE_SUBTITLES) {
            val maxIdx = if (isSearchingOnlineSubtitles) 0 else onlineSubtitles.size
            sheetFocusIndex = sheetFocusIndex.coerceIn(0, maxIdx)
        }
    }

    LaunchedEffect(activeSheet, audioSheetRows.size) {
        if (activeSheet == ActiveSheet.AUDIO) {
            sheetFocusIndex = sheetFocusIndex.coerceIn(0, (audioSheetRows.lastIndex).coerceAtLeast(0))
        } else {
            audioTapSyncStage = AudioTapSyncStage.IDLE
        }
    }

    LaunchedEffect(audioTapConfirmNonce) {
        if (audioTapConfirmNonce > 0) {
            delay(2_800L)
            audioTapConfirmMsg = null
        }
    }

    val accent by animateColorAsState(moodAccent, animationSpec = tween(900), label = "moodAccent")
    val chromeVisible = hudVisible || activeSheet != ActiveSheet.NONE
    LaunchedEffect(chromeVisible) { onChromeVisibilityChanged(chromeVisible) }

    // Smart Skip Intro / Skip Recap detection (chapters first, fallback to external segments like IntroDB)
    val currentChapterIdx = resolvedChapters.indexOfLast { state.positionSec >= it.timeSec }
    val positionMs = (state.positionSec * 1000.0).toLong().coerceAtLeast(0L)
    val durationMs = (state.durationSec * 1000.0).toLong().coerceAtLeast(0L)
    val activeSkipSegment = remember(resolvedChapters, positionMs, durationMs, externalSkipSegments) {
        findActiveSkipSegment(resolvedChapters, positionMs, durationMs, externalSkipSegments)
    }
    LaunchedEffect(activeSkipSegment?.id) {
        if (dismissedSkipSegmentId != null && activeSkipSegment?.id != dismissedSkipSegmentId) {
            dismissedSkipSegmentId = null
        }
    }
    LaunchedEffect(activeSkipSegment?.id, state.autoSkipIntro) {
        val seg = activeSkipSegment ?: return@LaunchedEffect
        if (state.autoSkipIntro && seg.id != dismissedSkipSegmentId) {
            dismissedSkipSegmentId = seg.id
            onSeekAbsolute(seg.endMs / 1000.0)
            seekToast = "Auto-skipped ${seg.title.ifBlank { "Intro" }}"
            seekToastNonce++
        }
    }
    val skipPillActive = activeSkipSegment != null && activeSkipSegment.id != dismissedSkipSegmentId

    // Cancelable 10-second "Up Next" card when playback ends, enters the final 15s, or enters an end-credits chapter
    val remainingSec = if (state.durationSec > 0.0) (state.durationSec - state.positionSec).coerceAtLeast(0.0) else Double.MAX_VALUE
    val inFinal15Sec = state.durationSec > UP_NEXT_TRIGGER_REMAINING_SEC && remainingSec <= UP_NEXT_TRIGGER_REMAINING_SEC
    val creditsChapterStartSec = remember(resolvedChapters, state.durationSec) {
        findCreditsChapterStartSec(resolvedChapters, state.durationSec)
    }
    val inCreditsChapter = creditsChapterStartSec != null && state.positionSec >= creditsChapterStartSec
    val upNextEligible = !effectiveNextLabel.isNullOrBlank() && effectivePlayNext != null &&
        sleepTimerMode != SleepTimerMode.END_OF_EPISODE &&
        scrubPreviewSec == null &&
        !upNextCancelled && !upNextTriggered && (state.hasEnded || inFinal15Sec || inCreditsChapter)
    val upNextCardVisible = upNextEligible && activeSheet == ActiveSheet.NONE
    val showUpNext = upNextCardVisible && !hudVisible

    LaunchedEffect(showUpNext) {
        if (showUpNext) onUpNextVisible?.invoke()
    }

    LaunchedEffect(upNextEligible) {
        if (upNextEligible) {
            upNextCountdownSec = UP_NEXT_COUNTDOWN_SECONDS
            upNextFocusPlay = true
            hudVisible = false
        } else {
            upNextCountdownSec = UP_NEXT_COUNTDOWN_SECONDS
            upNextFocusPlay = true
        }
    }

    LaunchedEffect(upNextCardVisible, hudVisible, state.isPaused, state.hasEnded) {
        if (!upNextCardVisible || hudVisible) return@LaunchedEffect
        while (!state.isPaused || state.hasEnded) {
            if (upNextCountdownSec <= 0) {
                upNextTriggered = true
                effectivePlayNext?.invoke()
                break
            }
            delay(1_000L)
            upNextCountdownSec = (upNextCountdownSec - 1).coerceAtLeast(0)
        }
    }

    // Close Tap-to-Sync / sheet -> hide HUD -> dismiss Up Next / Skip pill -> "Press Back again" guard -> exit player
    fun handleBack() {
        when {
            isTouchLocked -> {
                unlockPillVisible = true
                unlockPillNonce++
            }
            tapSyncCue != null -> {
                tapSyncCue = null
            }
            activeSheet == ActiveSheet.ONLINE_SUBTITLES -> {
                activeSheet = ActiveSheet.SUBTITLES
                sheetFocusIndex = subSearchRowIdx.coerceAtLeast(0)
                interactionNonce++
            }
            activeSheet == ActiveSheet.LANGUAGES -> {
                // Back from the language picker returns to Settings, focused on its Language Filter row
                activeSheet = ActiveSheet.SETTINGS
                sheetFocusIndex = state.supportedSettings.indexOf(PlayerSetting.LANGUAGE_FILTER).coerceAtLeast(0)
                interactionNonce++
            }
            activeSheet == ActiveSheet.AUDIO && audioTapSyncStage != AudioTapSyncStage.IDLE -> {
                audioTapSyncStage = AudioTapSyncStage.IDLE
                interactionNonce++
            }
            activeSheet != ActiveSheet.NONE -> {
                audioTapSyncStage = AudioTapSyncStage.IDLE
                activeSheet = ActiveSheet.NONE
                hudVisible = true
                interactionNonce++
            }
            upNextCardVisible && !hudVisible -> {
                upNextCancelled = true
            }
            !hudVisible && skipPillActive -> {
                dismissedSkipSegmentId = activeSkipSegment?.id
            }
            hudVisible -> hudVisible = false
            exitArmed -> onExit()
            else -> {
                exitArmed = true
                exitArmNonce++
            }
        }
    }
    BackHandler(enabled = !voiceOverlayVisible) { handleBack() }

    LaunchedEffect(exitArmNonce) {
        if (exitArmNonce > 0) {
            delay(EXIT_GUARD_MS)
            exitArmed = false
        }
    }

    // Auto-hide HUD after 4.5s while playing and no sheet open
    LaunchedEffect(hudVisible, state.isPaused, activeSheet, interactionNonce, scrubPreviewSec) {
        if (hudVisible && !state.isPaused && activeSheet == ActiveSheet.NONE && scrubPreviewSec == null) {
            delay(4500)
            hudVisible = false
        }
    }

    val context = LocalContext.current
    val isCompactWidth = LocalConfiguration.current.screenWidthDp < 600
    val use24h = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }
    val isTouchscreenDevice = remember(context) {
        val pm = context.packageManager
        val isTv = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
                Configuration.UI_MODE_TYPE_TELEVISION
        !isTv && pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val coroutineScope = rememberCoroutineScope()

    val latestPositionSec by rememberUpdatedState(state.positionSec)
    val latestDurationSec by rememberUpdatedState(state.durationSec)
    val latestPlaybackSpeed by rememberUpdatedState(state.playbackSpeed)
    val latestAspectMode by rememberUpdatedState(state.aspectMode)
    val latestHudVisible by rememberUpdatedState(hudVisible)
    val latestActiveSheet by rememberUpdatedState(activeSheet)
    val latestTapSyncCue by rememberUpdatedState(tapSyncCue)

    // Progressive hold-to-scrub & quick-action states
    var holdScrubActive by remember { mutableStateOf(false) }
    var holdScrubPendingDelta by remember { mutableDoubleStateOf(0.0) }
    var holdScrubHeartbeatNonce by remember { mutableIntStateOf(0) }
    var scrubPendingWaitTarget by remember { mutableStateOf<Double?>(null) }
    var ffLongPressTriggered by remember { mutableStateOf(false) }

    // Self-contained fallback timer for "What Did They Say?" (-10s + temp 15s subtitles)
    var localTempSubActive by remember { mutableStateOf(false) }
    var localTempSubNonce by remember { mutableIntStateOf(0) }

    // Family Panic Skip temporary mute restoration
    var panicMuteNonce by remember { mutableIntStateOf(0) }
    var panicShouldRestoreMute by remember { mutableStateOf(false) }

    // Phone/Tablet touch gesture states (zero interference on TV)
    var touchScrubActive by remember { mutableStateOf(false) }
    var isHoldSpeed2x by remember { mutableStateOf(false) }
    var touchIndicatorKind by remember { mutableStateOf(TouchVerticalIndicator.BRIGHTNESS) }
    var touchIndicatorVisible by remember { mutableStateOf(false) }
    var touchIndicatorLevel by remember { mutableFloatStateOf(0f) }
    var touchIndicatorHideNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(localTempSubNonce) {
        if (localTempSubNonce > 0 && localTempSubActive) {
            delay(15_000L)
            if (localTempSubActive) {
                localTempSubActive = false
                onSelectSubtitle(null)
            }
        }
    }

    LaunchedEffect(panicMuteNonce) {
        if (panicMuteNonce > 0 && panicShouldRestoreMute) {
            delay(1_200L)
            if (panicShouldRestoreMute) {
                panicShouldRestoreMute = false
                runCatching {
                    audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (panicShouldRestoreMute) {
                panicShouldRestoreMute = false
                runCatching {
                    audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                }
            }
        }
    }

    LaunchedEffect(unlockPillNonce) {
        if (unlockPillNonce > 0 && unlockPillVisible) {
            delay(3_000L)
            unlockPillVisible = false
        }
    }

    LaunchedEffect(touchIndicatorHideNonce) {
        if (touchIndicatorHideNonce > 0) {
            delay(750L)
            touchIndicatorVisible = false
        }
    }

    fun bumpHud() {
        if (isTouchLocked) return
        hudVisible = true
        interactionNonce++
    }

    fun commitPendingScrub(target: Double) {
        holdScrubActive = false
        holdScrubPendingDelta = 0.0
        touchScrubActive = false
        scrubStreak = 0
        scrubDir = 0
        scrubPendingWaitTarget = target
        seekAbsoluteWithTracking(target)
        scrubCommitNonce++
    }

    // Keep scrub preview locked after commit until playback catches up (no snap-back on large remuxes)
    LaunchedEffect(scrubCommitNonce) {
        if (scrubCommitNonce > 0) {
            val target = scrubPendingWaitTarget ?: return@LaunchedEffect
            val waitStart = System.currentTimeMillis()
            while (scrubPreviewSec == target && System.currentTimeMillis() - waitStart < 5000L) {
                if (abs(latestPositionSec - target) < 4.0) break
                delay(50)
            }
            if (scrubPreviewSec == target) {
                scrubPreviewSec = null
                scrubPendingWaitTarget = null
            }
        }
    }

    // Safety fallback: if ACTION_UP is ever dropped during a remote hold, commit after 1.2s of silence
    LaunchedEffect(holdScrubHeartbeatNonce) {
        if (holdScrubHeartbeatNonce > 0 && holdScrubActive) {
            delay(1_200L)
            if (holdScrubActive) {
                val target = scrubPreviewSec
                if (target != null) {
                    commitPendingScrub(target)
                } else if (abs(holdScrubPendingDelta) > 0.1) {
                    val delta = holdScrubPendingDelta
                    holdScrubActive = false
                    holdScrubPendingDelta = 0.0
                    seekRelativeWithTracking(delta)
                    seekToast = formatScrubDelta(delta)
                    seekToastNonce++
                } else {
                    holdScrubActive = false
                }
            }
        }
    }

    // Always clear quick-seek toast 1.1s after the most recent seek/action
    LaunchedEffect(seekToastNonce) {
        if (seekToastNonce > 0) {
            delay(1_100L)
            seekToast = null
        }
    }

    fun handleQuickSeekTap(dir: Int) {
        val delta = dir * 10.0
        holdScrubActive = false
        holdScrubPendingDelta = 0.0
        scrubPreviewSec = null
        scrubPendingWaitTarget = null
        scrubStreak = 0
        scrubDir = 0
        if (state.durationSec > 0.0) {
            val target = (state.positionSec + delta)
                .coerceIn(0.0, (state.durationSec - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0))
            seekAbsoluteWithTracking(target)
        } else {
            seekRelativeWithTracking(delta)
        }
        seekToast = if (delta >= 0.0) "+10s" else "−10s"
        seekToastNonce++
        bumpHud()
    }

    fun stepHoldScrub(dir: Int, repeatCount: Int) {
        val stepSec = holdScrubStepSeconds(repeatCount)
        if (state.durationSec <= 0.0) {
            holdScrubActive = true
            holdScrubPendingDelta += dir * stepSec
            seekToast = formatScrubDelta(holdScrubPendingDelta)
            seekToastNonce++
            holdScrubHeartbeatNonce++
            bumpHud()
            return
        }
        if (!holdScrubActive || scrubPreviewSec == null) {
            scrubBaseSec = state.positionSec
            scrubPreviewSec = state.positionSec
        }
        holdScrubActive = true
        scrubStreak = repeatCount
        scrubDir = dir
        val current = scrubPreviewSec ?: state.positionSec
        // Stop just short of the end: an over-eager hold must not finish the film and report it watched
        val target = (current + dir * stepSec).coerceIn(0.0, (state.durationSec - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0))
        scrubPreviewSec = target
        scrubPendingWaitTarget = null
        seekToast = null
        holdScrubHeartbeatNonce++
        hudVisible = true
        focusOnTimeline = true
        interactionNonce++
    }

    fun jumpChapter(delta: Int): Boolean {
        if (resolvedChapters.isEmpty()) return false
        val targetIdx = if (delta > 0) {
            (currentChapterIdx + 1).coerceAtMost(resolvedChapters.lastIndex)
        } else {
            (currentChapterIdx - 1).coerceAtLeast(0)
        }
        val target = resolvedChapters.getOrNull(targetIdx) ?: return false
        seekAbsoluteWithTracking(target.timeSec)
        val title = target.title.ifBlank { "Chapter ${targetIdx + 1}" }
        seekToast = if (delta > 0) "⏭ $title" else "⏮ $title"
        seekToastNonce++
        bumpHud()
        return true
    }

    fun triggerReplayWhatDidTheySay() {
        if (onWhatDidTheySay != null) {
            onWhatDidTheySay()
            seekToast = "Replay −10s · Temp Subtitles"
            seekToastNonce++
            bumpHud()
            return
        }
        val targetSec = (state.positionSec - 10.0).coerceAtLeast(0.0)
        seekAbsoluteWithTracking(targetSec)
        onSetPaused(false)
        val subsOff = state.subtitleTracks.none { it.selected }
        if (subsOff) {
            val firstTrack = state.subtitleTracks.firstOrNull()
            if (firstTrack != null) {
                onSelectSubtitle(firstTrack.id)
                localTempSubActive = true
                localTempSubNonce++
                seekToast = "Replay −10s · Temp Subtitles (15s)"
            } else {
                seekToast = "Replay −10s"
            }
        } else if (localTempSubActive) {
            localTempSubNonce++
            seekToast = "Replay −10s · Temp Subtitles (15s)"
        } else {
            seekToast = "Replay −10s"
        }
        seekToastNonce++
        bumpHud()
    }

    fun triggerFamilyPanicSkip() {
        val skipSec = panicSkipSeconds.coerceAtLeast(1)
        runCatching {
            val am = audioManager
            if (am != null) {
                val alreadyMuted = am.isStreamMute(AudioManager.STREAM_MUSIC)
                if (!alreadyMuted || panicShouldRestoreMute) {
                    if (!alreadyMuted) {
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                    }
                    panicShouldRestoreMute = true
                    panicMuteNonce++
                }
            }
        }
        if (state.durationSec > 0.0) {
            val target = (state.positionSec + skipSec)
                .coerceIn(0.0, (state.durationSec - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0))
            seekAbsoluteWithTracking(target)
        } else {
            seekRelativeWithTracking(skipSec.toDouble())
        }
        seekToast = "Family Skip +${skipSec}s"
        seekToastNonce++
        bumpHud()
    }

    fun togglePinchAspect(pinchOut: Boolean) {
        val targetMode = if (pinchOut) "Fill" else "Fit"
        val curIdx = ASPECT_MODES.indexOf(latestAspectMode).takeIf { it >= 0 } ?: 0
        val targetIdx = ASPECT_MODES.indexOf(targetMode).takeIf { it >= 0 } ?: 0
        val steps = (targetIdx - curIdx).mod(ASPECT_MODES.size)
        if (steps > 0) {
            repeat(steps) { onCycleSetting(PlayerSetting.ASPECT) }
        }
        seekToast = "Aspect: $targetMode"
        seekToastNonce++
    }

    fun openTrackSheet(sheet: ActiveSheet) {
        sheetFocusIndex = if (sheet == ActiveSheet.SUBTITLES) {
            state.subtitleTracks.indexOfFirst { it.selected } + 1
        } else {
            val selectedRowIdx = audioSheetRows.indexOfFirst { it is AudioSheetRow.Track && it.track.selected }
            if (selectedRowIdx >= 0) selectedRowIdx else 0
        }
        activeSheet = sheet
        bumpHud()
    }

    fun openSourcesSheet() {
        if (availableSources.size > 1) {
            sheetFocusIndex = availableSources.indexOfFirst { it.id == activeSourceId }.coerceAtLeast(0)
            activeSheet = ActiveSheet.SOURCES
            bumpHud()
        }
    }

    fun visiblePills(): List<HudPill> = buildList {
        add(HudPill.PLAY)
        add(HudPill.REPLAY_10S)
        add(HudPill.FAMILY_SKIP)
        if (nextEpPillVisible) add(HudPill.NEXT_EPISODE)
        add(HudPill.SUBTITLES)
        add(HudPill.AUDIO)
        if (availableSources.size > 1) add(HudPill.SOURCES)
        if (chaptersPillVisible) add(HudPill.CHAPTERS)
        if (castMembers.isNotEmpty()) add(HudPill.CAST)
        if (isTouchscreenDevice) add(HudPill.TOUCH_LOCK)
        add(HudPill.SETTINGS)
    }

    // Settings rows differ per engine; keep focus valid when a live engine switch shortens the list.
    // Resolved at key-event time from the live focus index: a value captured during composition goes
    // stale when D-pad presses arrive faster than recomposition (Down x6 + OK would act on the old row).
    fun focusedSetting(): PlayerSetting? = state.supportedSettings.getOrNull(sheetFocusIndex)
    LaunchedEffect(state.supportedSettings) {
        if (activeSheet == ActiveSheet.SETTINGS) {
            sheetFocusIndex = sheetFocusIndex.coerceIn(0, state.supportedSettings.lastIndex.coerceAtLeast(0))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (voiceOverlayVisible) return@onPreviewKeyEvent false

                // Commit progressive hold-to-scrub & handle quick-tap fast-forward on ACTION_UP
                if (keyEvent.type == KeyEventType.KeyUp) {
                    val keyCode = keyEvent.nativeKeyEvent.keyCode
                    if (keyEvent.key == Key.DirectionLeft || keyEvent.key == Key.DirectionRight) {
                        if (holdScrubActive) {
                            val target = scrubPreviewSec
                            if (target != null) {
                                commitPendingScrub(target)
                            } else if (abs(holdScrubPendingDelta) > 0.1) {
                                val delta = holdScrubPendingDelta
                                holdScrubActive = false
                                holdScrubPendingDelta = 0.0
                                seekRelativeWithTracking(delta)
                                seekToast = formatScrubDelta(delta)
                                seekToastNonce++
                            } else {
                                holdScrubActive = false
                            }
                            return@onPreviewKeyEvent true
                        }
                    } else if (keyCode == AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD || keyEvent.key == Key.MediaFastForward) {
                        val wasLong = ffLongPressTriggered
                        ffLongPressTriggered = false
                        if (!wasLong) {
                            seekRelativeWithTracking(10.0)
                            seekToast = "+10s"
                            seekToastNonce++
                            bumpHud()
                        }
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }

                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

                val nativeKeyCode = keyEvent.nativeKeyEvent.keyCode
                if (nativeKeyCode == AndroidKeyEvent.KEYCODE_CHANNEL_UP || nativeKeyCode == AndroidKeyEvent.KEYCODE_MEDIA_NEXT) {
                    if (keyEvent.nativeKeyEvent.repeatCount == 0 && activeSheet == ActiveSheet.NONE) {
                        if (jumpChapter(+1)) return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent nativeKeyCode == AndroidKeyEvent.KEYCODE_MEDIA_NEXT
                }
                if (nativeKeyCode == AndroidKeyEvent.KEYCODE_CHANNEL_DOWN || nativeKeyCode == AndroidKeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                    if (keyEvent.nativeKeyEvent.repeatCount == 0 && activeSheet == ActiveSheet.NONE) {
                        if (jumpChapter(-1)) return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent nativeKeyCode == AndroidKeyEvent.KEYCODE_MEDIA_PREVIOUS
                }

                when (keyEvent.key) {
                    Key.MediaPlay, Key.MediaPause -> {
                        onSetPaused(keyEvent.key == Key.MediaPause)
                        bumpHud()
                        true
                    }
                    Key.MediaFastForward -> {
                        val rep = keyEvent.nativeKeyEvent.repeatCount
                        if (rep == 0) {
                            ffLongPressTriggered = false
                        } else if (rep == 1 && !ffLongPressTriggered) {
                            ffLongPressTriggered = true
                            triggerFamilyPanicSkip()
                        }
                        true
                    }
                    Key.MediaRewind -> {
                        seekRelativeWithTracking(-10.0)
                        seekToast = "−10s"
                        seekToastNonce++
                        bumpHud()
                        true
                    }
                    Key.Search, Key.Bookmark, Key.Menu, Key.Info, Key.Guide -> {
                        val allowWithHud = keyEvent.key == Key.Search || keyEvent.key == Key.Bookmark
                        if (isVoiceShortcutKey(keyEvent.key) &&
                            keyEvent.nativeKeyEvent.repeatCount == 0 &&
                            activeSheet == ActiveSheet.NONE &&
                            (allowWithHud || !hudVisible) &&
                            onVoiceClick != null
                        ) {
                            hudVisible = false
                            onVoiceClick()
                            true
                        } else false
                    }
                    Key.Captions -> {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0) {
                            openTrackSheet(ActiveSheet.SUBTITLES)
                        }
                        true
                    }
                    Key.MediaPlayPause, Key.Spacebar -> {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0) {
                            onTogglePlayPause()
                            bumpHud()
                        }
                        true
                    }
                    Key.Back, Key.Escape -> {
                        // Ignore auto-repeat so holding Back can't blow through the exit guard
                        if (keyEvent.nativeKeyEvent.repeatCount == 0) handleBack()
                        true
                    }
                    Key.DirectionLeft -> {
                        when {
                            tapSyncCue != null -> {
                                tapSyncFocusConfirm = true
                                true
                            }
                            activeSheet == ActiveSheet.SUBTITLES && sheetFocusIndex == subTimingRowIdx -> {
                                setSubDelayExact(state.subDelaySec - 0.25)
                                true
                            }
                            activeSheet == ActiveSheet.SUBTITLES && sheetFocusIndex == subAiTranslateRowIdx -> {
                                aiTranslateLangIndex = (aiTranslateLangIndex - 1).coerceAtLeast(0)
                                true
                            }
                            activeSheet == ActiveSheet.ONLINE_SUBTITLES && sheetFocusIndex == 0 -> {
                                cycleOnlineSubLang(-1)
                                true
                            }
                            activeSheet == ActiveSheet.AUDIO && audioSheetRows.getOrNull(sheetFocusIndex) == AudioSheetRow.QuickPresets -> {
                                audioPresetIndex = (audioPresetIndex - 1).coerceAtLeast(0)
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SLEEP_TIMER -> {
                                onSetSleepTimer?.invoke(sleepTimerMode.previous())
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SUB_DELAY -> {
                                adjustSubDelayWithCallback(-0.1)
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SPEED -> {
                                val curIdx = PLAYBACK_SPEEDS.indexOfFirst { abs(it - state.playbackSpeed) < 0.05 }
                                    .takeIf { it >= 0 } ?: PLAYBACK_SPEEDS.indexOf(1.0).coerceAtLeast(0)
                                val nextSpeed = PLAYBACK_SPEEDS[(curIdx - 1).coerceAtLeast(0)]
                                onSetPlaybackSpeed?.invoke(nextSpeed)
                                true
                            }
                            activeSheet != ActiveSheet.NONE -> true
                            !hudVisible && upNextCardVisible -> {
                                upNextFocusPlay = true
                                true
                            }
                            !hudVisible || focusOnTimeline -> {
                                val rep = keyEvent.nativeKeyEvent.repeatCount
                                if (rep == 0) handleQuickSeekTap(-1) else stepHoldScrub(-1, rep)
                                true
                            }
                            else -> {
                                val pills = visiblePills()
                                val idx = pills.indexOf(focusedPill).coerceAtLeast(0)
                                focusedPill = pills[(idx - 1).coerceAtLeast(0)]
                                bumpHud()
                                true
                            }
                        }
                    }
                    Key.DirectionRight -> {
                        when {
                            tapSyncCue != null -> {
                                tapSyncFocusConfirm = false
                                true
                            }
                            activeSheet == ActiveSheet.SUBTITLES && sheetFocusIndex == subTimingRowIdx -> {
                                setSubDelayExact(state.subDelaySec + 0.25)
                                true
                            }
                            activeSheet == ActiveSheet.SUBTITLES && sheetFocusIndex == subAiTranslateRowIdx -> {
                                aiTranslateLangIndex = (aiTranslateLangIndex + 1).coerceAtMost(AI_TRANSLATE_LANGS.lastIndex)
                                true
                            }
                            activeSheet == ActiveSheet.ONLINE_SUBTITLES && sheetFocusIndex == 0 -> {
                                cycleOnlineSubLang(+1)
                                true
                            }
                            activeSheet == ActiveSheet.AUDIO && audioSheetRows.getOrNull(sheetFocusIndex) == AudioSheetRow.QuickPresets -> {
                                audioPresetIndex = (audioPresetIndex + 1).coerceAtMost(AUDIO_SYNC_PRESETS.lastIndex)
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SLEEP_TIMER -> {
                                onSetSleepTimer?.invoke(sleepTimerMode.next())
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SUB_DELAY -> {
                                adjustSubDelayWithCallback(0.1)
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SPEED -> {
                                val curIdx = PLAYBACK_SPEEDS.indexOfFirst { abs(it - state.playbackSpeed) < 0.05 }
                                    .takeIf { it >= 0 } ?: PLAYBACK_SPEEDS.indexOf(1.0).coerceAtLeast(0)
                                val nextSpeed = PLAYBACK_SPEEDS[(curIdx + 1).coerceAtMost(PLAYBACK_SPEEDS.lastIndex)]
                                onSetPlaybackSpeed?.invoke(nextSpeed)
                                true
                            }
                            activeSheet != ActiveSheet.NONE -> true
                            !hudVisible && upNextCardVisible -> {
                                upNextFocusPlay = false
                                true
                            }
                            !hudVisible || focusOnTimeline -> {
                                val rep = keyEvent.nativeKeyEvent.repeatCount
                                if (rep == 0) handleQuickSeekTap(1) else stepHoldScrub(1, rep)
                                true
                            }
                            else -> {
                                val pills = visiblePills()
                                val idx = pills.indexOf(focusedPill).coerceAtLeast(0)
                                focusedPill = pills[(idx + 1).coerceAtMost(pills.lastIndex)]
                                bumpHud()
                                true
                            }
                        }
                    }
                    Key.DirectionUp -> {
                        when {
                            tapSyncCue != null -> true
                            activeSheet != ActiveSheet.NONE -> {
                                sheetFocusIndex = (sheetFocusIndex - 1).coerceAtLeast(0)
                                true
                            }
                            !hudVisible -> {
                                bumpHud()
                                true
                            }
                            else -> {
                                focusOnTimeline = true
                                bumpHud()
                                true
                            }
                        }
                    }
                    Key.DirectionDown -> {
                        when {
                            tapSyncCue != null -> true
                            activeSheet != ActiveSheet.NONE -> {
                                val maxIdx = when (activeSheet) {
                                    ActiveSheet.SUBTITLES -> subSheetMaxIdx
                                    ActiveSheet.ONLINE_SUBTITLES -> if (isSearchingOnlineSubtitles) 0 else onlineSubtitles.size
                                    ActiveSheet.AUDIO -> (audioSheetRows.lastIndex).coerceAtLeast(0)
                                    ActiveSheet.SOURCES -> (availableSources.size - 1).coerceAtLeast(0)
                                    ActiveSheet.CHAPTERS -> (resolvedChapters.size - 1).coerceAtLeast(0)
                                    ActiveSheet.CAST -> (castMembers.size - 1).coerceAtLeast(0)
                                    ActiveSheet.SETTINGS -> state.supportedSettings.lastIndex
                                    ActiveSheet.LANGUAGES -> LANGUAGE_OPTIONS.size // row 0 is All Languages
                                    ActiveSheet.NONE -> 0
                                }
                                sheetFocusIndex = (sheetFocusIndex + 1).coerceAtMost(maxIdx)
                                true
                            }
                            !hudVisible -> {
                                focusOnTimeline = false
                                bumpHud()
                                true
                            }
                            else -> {
                                focusOnTimeline = false
                                bumpHud()
                                true
                            }
                        }
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        if (keyEvent.nativeKeyEvent.repeatCount != 0) return@onPreviewKeyEvent true
                        when {
                            tapSyncCue != null -> {
                                val cue = tapSyncCue!!
                                if (tapSyncFocusConfirm) applyTapSync(cue.first) else tapSyncCue = null
                                true
                            }
                            activeSheet == ActiveSheet.SUBTITLES -> {
                                when {
                                    sheetFocusIndex == 0 -> {
                                        localTempSubActive = false
                                        onSelectSubtitle(null)
                                        activeSheet = ActiveSheet.NONE
                                        bumpHud()
                                    }
                                    subSearchRowIdx >= 0 && sheetFocusIndex == subSearchRowIdx -> {
                                        sheetFocusIndex = 0
                                        activeSheet = ActiveSheet.ONLINE_SUBTITLES
                                        val (code, _) = ONLINE_SUB_LANG_OPTIONS[onlineSubLangIndex.coerceIn(0, ONLINE_SUB_LANG_OPTIONS.lastIndex)]
                                        triggerOnlineSubSearch(code)
                                        bumpHud()
                                    }
                                    sheetFocusIndex == subTimingRowIdx -> {
                                        if (abs(state.subDelaySec) > 0.005) {
                                            setSubDelayExact(0.0)
                                            seekToast = "Subtitle timing reset (0.0s)"
                                            seekToastNonce++
                                        }
                                        bumpHud()
                                    }
                                    subTapSyncRowIdx >= 0 && sheetFocusIndex == subTapSyncRowIdx -> {
                                        startTapToSync()
                                    }
                                    subAiTranslateRowIdx >= 0 && sheetFocusIndex == subAiTranslateRowIdx -> {
                                        val (code, label) = AI_TRANSLATE_LANGS[aiTranslateLangIndex.coerceIn(0, AI_TRANSLATE_LANGS.lastIndex)]
                                        triggerAiTranslate(code, label)
                                        bumpHud()
                                    }
                                    else -> {
                                        state.subtitleTracks.getOrNull(sheetFocusIndex - 1)?.let {
                                            localTempSubActive = false
                                            onSelectSubtitle(it.id)
                                        }
                                        activeSheet = ActiveSheet.NONE
                                        bumpHud()
                                    }
                                }
                                true
                            }
                            activeSheet == ActiveSheet.ONLINE_SUBTITLES -> {
                                if (sheetFocusIndex == 0) {
                                    cycleOnlineSubLang(+1)
                                    bumpHud()
                                } else if (!isSearchingOnlineSubtitles) {
                                    onlineSubtitles.getOrNull(sheetFocusIndex - 1)?.let { option ->
                                        onSelectOnlineSubtitle?.invoke(option) { uri, label, lang ->
                                            onAddAndSelectExternalSubtitle?.invoke(uri, label, lang)
                                        }
                                        activeSheet = ActiveSheet.NONE
                                        bumpHud()
                                    }
                                }
                                true
                            }
                            activeSheet == ActiveSheet.AUDIO -> {
                                when (val row = audioSheetRows.getOrNull(sheetFocusIndex)) {
                                    is AudioSheetRow.ActiveExternalBanner -> {
                                        onClearExternalAudio?.invoke()
                                        seekToast = "Restored original audio"
                                        seekToastNonce++
                                    }
                                    is AudioSheetRow.Track -> {
                                        onSelectAudio(row.track.id)
                                        activeSheet = ActiveSheet.NONE
                                    }
                                    AudioSheetRow.TapToSync -> {
                                        handleAudioTapSyncClick()
                                    }
                                    AudioSheetRow.QuickPresets -> {
                                        applyAudioPreset(audioPresetIndex)
                                    }
                                    AudioSheetRow.SoundTooEarly -> {
                                        // Sound is Too Early -> shift audio +50ms later
                                        onAdjustAudioDelay(+0.05)
                                    }
                                    AudioSheetRow.SoundTooLate -> {
                                        // Sound is Too Late -> shift audio -50ms earlier
                                        onAdjustAudioDelay(-0.05)
                                    }
                                    AudioSheetRow.ResetSync -> {
                                        // Reset audio sync back to 0ms
                                        applyAudioDelayMs(0)
                                    }
                                    AudioSheetRow.ExternalAudioToggle -> {
                                        externalAudioExpanded = !externalAudioExpanded
                                    }
                                    is AudioSheetRow.ExternalAudioCandidate -> {
                                        if (!isMergingExternalAudio) {
                                            onSelectExternalAudioId?.invoke(row.id)
                                        }
                                    }
                                    null -> Unit
                                }
                                bumpHud()
                                true
                            }
                            activeSheet == ActiveSheet.SOURCES -> {
                                availableSources.getOrNull(sheetFocusIndex)?.let { source ->
                                    if (source.id != activeSourceId) {
                                        onSwitchSource?.invoke(source, positionMs)
                                    }
                                }
                                activeSheet = ActiveSheet.NONE
                                bumpHud()
                                true
                            }
                            activeSheet == ActiveSheet.CHAPTERS -> {
                                if (resolvedChapters.isEmpty()) {
                                    if (!isGeneratingAiChapters) {
                                        onGenerateAiChapters?.invoke()
                                    }
                                    bumpHud()
                                } else {
                                    resolvedChapters.getOrNull(sheetFocusIndex)?.let {
                                        seekAbsoluteWithTracking(it.timeSec)
                                    }
                                    activeSheet = ActiveSheet.NONE
                                    bumpHud()
                                }
                                true
                            }
                            activeSheet == ActiveSheet.CAST -> {
                                // Stay open while browsing cast over the paused frame
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS -> {
                                val setting = focusedSetting()
                                when (setting) {
                                    PlayerSetting.LANGUAGE_FILTER -> {
                                        sheetFocusIndex = 0
                                        activeSheet = ActiveSheet.LANGUAGES
                                    }
                                    PlayerSetting.SLEEP_TIMER -> {
                                        onSetSleepTimer?.invoke(sleepTimerMode.next())
                                    }
                                    PlayerSetting.SUB_DELAY -> {
                                        onCycleSetting(PlayerSetting.SUB_DELAY)
                                        onSubDelayChanged?.invoke(0.0)
                                    }
                                    else -> setting?.let(onCycleSetting)
                                }
                                true
                            }
                            activeSheet == ActiveSheet.LANGUAGES -> {
                                // Stay open so several languages can be toggled in a row
                                onToggleLanguage(LANGUAGE_OPTIONS.getOrNull(sheetFocusIndex - 1)?.code)
                                true
                            }
                            !hudVisible && upNextCardVisible -> {
                                if (upNextFocusPlay) {
                                    upNextTriggered = true
                                    effectivePlayNext?.invoke()
                                } else {
                                    upNextCancelled = true
                                }
                                true
                            }
                            !hudVisible && skipPillActive -> {
                                activeSkipSegment?.let { seg ->
                                    seekAbsoluteWithTracking(seg.endMs / 1000.0)
                                    dismissedSkipSegmentId = seg.id
                                }
                                true
                            }
                            !hudVisible -> {
                                onTogglePlayPause()
                                focusOnTimeline = false
                                focusedPill = HudPill.PLAY
                                bumpHud()
                                true
                            }
                            focusOnTimeline -> {
                                onTogglePlayPause()
                                bumpHud()
                                true
                            }
                            else -> {
                                when (focusedPill) {
                                    HudPill.PLAY -> onTogglePlayPause()
                                    HudPill.REPLAY_10S -> triggerReplayWhatDidTheySay()
                                    HudPill.FAMILY_SKIP -> triggerFamilyPanicSkip()
                                    HudPill.NEXT_EPISODE -> {
                                        if (nextEpPillVisible) {
                                            upNextTriggered = true
                                            effectivePlayNext?.invoke()
                                        }
                                    }
                                    HudPill.SUBTITLES -> openTrackSheet(ActiveSheet.SUBTITLES)
                                    HudPill.AUDIO -> openTrackSheet(ActiveSheet.AUDIO)
                                    HudPill.SOURCES -> openSourcesSheet()
                                    HudPill.CHAPTERS -> {
                                        if (chaptersPillVisible) {
                                            sheetFocusIndex = currentChapterIdx.coerceAtLeast(0)
                                            activeSheet = ActiveSheet.CHAPTERS
                                        }
                                    }
                                    HudPill.CAST -> {
                                        if (castMembers.isNotEmpty()) {
                                            sheetFocusIndex = 0
                                            activeSheet = ActiveSheet.CAST
                                        }
                                    }
                                    HudPill.TOUCH_LOCK -> {
                                        isTouchLocked = true
                                        hudVisible = false
                                        activeSheet = ActiveSheet.NONE
                                        unlockPillVisible = true
                                        unlockPillNonce++
                                    }
                                    HudPill.SETTINGS -> {
                                        sheetFocusIndex = 0
                                        activeSheet = ActiveSheet.SETTINGS
                                    }
                                }
                                if (focusedPill != HudPill.TOUCH_LOCK) bumpHud()
                                true
                            }
                        }
                    }
                    else -> false
                }
            }
            .pointerInput(isTouchscreenDevice, isTouchLocked) {
                if (!isTouchscreenDevice) {
                    detectTapGestures(
                        onTap = {
                            if (latestActiveSheet != ActiveSheet.NONE) {
                                activeSheet = ActiveSheet.NONE
                            } else if (latestHudVisible) {
                                hudVisible = false
                            } else {
                                bumpHud()
                            }
                        },
                        onDoubleTap = { offset ->
                            if (latestActiveSheet == ActiveSheet.NONE) {
                                val delta = if (offset.x < size.width / 2f) -10.0 else 10.0
                                onSeekRelative(delta)
                                seekToast = if (delta < 0) "−10s" else "+10s"
                                seekToastNonce++
                                bumpHud()
                            }
                        }
                    )
                } else if (isTouchLocked) {
                    detectTapGestures(
                        onTap = {
                            unlockPillVisible = true
                            unlockPillNonce++
                        }
                    )
                } else {
                    var lastTapTimeMs = 0L
                    var lastTapPos = Offset.Zero
                    var pendingSingleTapJob: Job? = null
                    val doubleTapDistancePx = with(this) { 96.dp.toPx() }
                    val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis
                    val touchSlop = viewConfiguration.touchSlop

                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        val startTimeMs = SystemClock.uptimeMillis()
                        val viewW = size.width.toFloat().coerceAtLeast(1f)
                        val viewH = size.height.toFloat().coerceAtLeast(1f)
                        val sheetOpenAtStart = latestActiveSheet != ActiveSheet.NONE || latestTapSyncCue != null

                        var mode = TouchGestureMode.UNDECIDED
                        var priorSpeed = latestPlaybackSpeed
                        var speedBoostActive = false
                        var currentBrightness = 0.5f
                        var currentVolume = 0.5f
                        var maxVolume = 15
                        var touchScrubStartSec = latestPositionSec
                        var touchScrubTargetSec = latestPositionSec
                        var initialPinchDist = 0f
                        var pinchHandled = false
                        var movedBeyondSlop = false

                        val activity = context.findActivity()

                        try {
                            while (true) {
                                val canHold2x = !sheetOpenAtStart &&
                                    mode == TouchGestureMode.UNDECIDED &&
                                    !movedBeyondSlop &&
                                    onSetPlaybackSpeed != null &&
                                    startPos.x >= viewW * 0.5f

                                val event = if (canHold2x) {
                                    val elapsed = SystemClock.uptimeMillis() - startTimeMs
                                    val remaining = 380L - elapsed
                                    if (remaining > 0L) {
                                        withTimeoutOrNull(remaining) { awaitPointerEvent() }
                                    } else {
                                        null
                                    }
                                } else {
                                    awaitPointerEvent()
                                }

                                if (event == null) {
                                    // Long-press threshold reached on right half -> temporary 2.0x speed
                                    pendingSingleTapJob?.cancel()
                                    pendingSingleTapJob = null
                                    mode = TouchGestureMode.SPEED_2X
                                    priorSpeed = latestPlaybackSpeed
                                    speedBoostActive = true
                                    isHoldSpeed2x = true
                                    onSetPlaybackSpeed?.invoke(2.0)
                                    continue
                                }

                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) {
                                    break
                                }

                                // 2-finger pinch-to-zoom -> Fit <-> Fill aspect toggle
                                if (!sheetOpenAtStart && pressed.size >= 2 && (mode == TouchGestureMode.UNDECIDED || mode == TouchGestureMode.PINCH)) {
                                    val p0 = pressed[0].position
                                    val p1 = pressed[1].position
                                    val dist = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat()
                                    if (initialPinchDist <= 0f) {
                                        initialPinchDist = dist.coerceAtLeast(1f)
                                    } else if (!pinchHandled) {
                                        val scale = dist / initialPinchDist
                                        if (scale > 1.15f || scale < 0.85f) {
                                            mode = TouchGestureMode.PINCH
                                            pinchHandled = true
                                            pendingSingleTapJob?.cancel()
                                            pendingSingleTapJob = null
                                            togglePinchAspect(pinchOut = scale > 1.0f)
                                        }
                                    }
                                    pressed.forEach { it.consume() }
                                    continue
                                }

                                val change = pressed.first()
                                val totalDx = change.position.x - startPos.x
                                val totalDy = change.position.y - startPos.y
                                val stepDelta = change.positionChange()

                                if (!movedBeyondSlop && (abs(totalDx) > touchSlop || abs(totalDy) > touchSlop)) {
                                    movedBeyondSlop = true
                                    pendingSingleTapJob?.cancel()
                                    pendingSingleTapJob = null
                                }

                                if (!sheetOpenAtStart && mode == TouchGestureMode.UNDECIDED && movedBeyondSlop) {
                                    if (abs(totalDx) > abs(totalDy) * 1.15f) {
                                        mode = TouchGestureMode.SCRUB
                                        touchScrubStartSec = latestPositionSec
                                        touchScrubTargetSec = latestPositionSec
                                        scrubBaseSec = touchScrubStartSec
                                        scrubPreviewSec = touchScrubTargetSec
                                        touchScrubActive = true
                                    } else if (abs(totalDy) >= abs(totalDx)) {
                                        if (startPos.x < viewW / 3f) {
                                            mode = TouchGestureMode.BRIGHTNESS
                                            currentBrightness = runCatching {
                                                val winB = activity?.window?.attributes?.screenBrightness ?: -1f
                                                if (winB in 0f..1f) winB else {
                                                    val sysB = Settings.System.getInt(
                                                        context.contentResolver,
                                                        Settings.System.SCREEN_BRIGHTNESS,
                                                        128
                                                    )
                                                    (sysB / 255f).coerceIn(0.05f, 1f)
                                                }
                                            }.getOrDefault(0.5f)
                                            touchIndicatorKind = TouchVerticalIndicator.BRIGHTNESS
                                            touchIndicatorLevel = currentBrightness
                                            touchIndicatorVisible = true
                                        } else if (startPos.x > viewW * 2f / 3f) {
                                            mode = TouchGestureMode.VOLUME
                                            maxVolume = runCatching {
                                                audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15
                                            }.getOrDefault(15).coerceAtLeast(1)
                                            currentVolume = runCatching {
                                                val cur = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC)
                                                    ?: (maxVolume / 2)
                                                (cur.toFloat() / maxVolume.toFloat()).coerceIn(0f, 1f)
                                            }.getOrDefault(0.5f)
                                            touchIndicatorKind = TouchVerticalIndicator.VOLUME
                                            touchIndicatorLevel = currentVolume
                                            touchIndicatorVisible = true
                                        }
                                    }
                                }

                                when (mode) {
                                    TouchGestureMode.BRIGHTNESS -> {
                                        val deltaFrac = -stepDelta.y / (viewH * 0.65f)
                                        currentBrightness = (currentBrightness + deltaFrac).coerceIn(0.01f, 1.0f)
                                        runCatching {
                                            val w = activity?.window ?: return@runCatching
                                            val lp = w.attributes
                                            lp.screenBrightness = currentBrightness
                                            w.attributes = lp
                                        }
                                        touchIndicatorKind = TouchVerticalIndicator.BRIGHTNESS
                                        touchIndicatorLevel = currentBrightness
                                        touchIndicatorVisible = true
                                        change.consume()
                                    }
                                    TouchGestureMode.VOLUME -> {
                                        val deltaFrac = -stepDelta.y / (viewH * 0.65f)
                                        currentVolume = (currentVolume + deltaFrac).coerceIn(0f, 1f)
                                        runCatching {
                                            val targetIdx = (currentVolume * maxVolume).roundToInt().coerceIn(0, maxVolume)
                                            audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetIdx, 0)
                                        }
                                        touchIndicatorKind = TouchVerticalIndicator.VOLUME
                                        touchIndicatorLevel = currentVolume
                                        touchIndicatorVisible = true
                                        change.consume()
                                    }
                                    TouchGestureMode.SCRUB -> {
                                        val dur = latestDurationSec
                                        val spanSec = if (dur > 0.0) {
                                            minOf(180.0, dur * 0.45).coerceAtLeast(45.0)
                                        } else {
                                            90.0
                                        }
                                        val deltaSec = (totalDx / viewW) * spanSec
                                        touchScrubTargetSec = if (dur > 0.0) {
                                            (touchScrubStartSec + deltaSec)
                                                .coerceIn(0.0, (dur - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0))
                                        } else {
                                            (touchScrubStartSec + deltaSec).coerceAtLeast(0.0)
                                        }
                                        scrubPreviewSec = touchScrubTargetSec
                                        change.consume()
                                    }
                                    TouchGestureMode.SPEED_2X, TouchGestureMode.PINCH -> {
                                        change.consume()
                                    }
                                    TouchGestureMode.UNDECIDED -> Unit
                                }
                            }
                        } finally {
                            if (speedBoostActive) {
                                isHoldSpeed2x = false
                                onSetPlaybackSpeed?.invoke(priorSpeed)
                            }
                        }

                        when (mode) {
                            TouchGestureMode.SCRUB -> {
                                if (latestDurationSec > 0.0) {
                                    commitPendingScrub(touchScrubTargetSec)
                                } else {
                                    touchScrubActive = false
                                    scrubPreviewSec = null
                                    val rel = touchScrubTargetSec - touchScrubStartSec
                                    if (abs(rel) >= 1.0) {
                                        seekRelativeWithTracking(rel)
                                        seekToast = formatScrubDelta(rel)
                                        seekToastNonce++
                                    }
                                }
                            }
                            TouchGestureMode.BRIGHTNESS, TouchGestureMode.VOLUME -> {
                                touchIndicatorHideNonce++
                            }
                            TouchGestureMode.UNDECIDED -> {
                                if (!movedBeyondSlop) {
                                    val nowMs = SystemClock.uptimeMillis()
                                    val isDoubleTap = !sheetOpenAtStart &&
                                        (nowMs - lastTapTimeMs) <= doubleTapTimeoutMs &&
                                        hypot(
                                            (startPos.x - lastTapPos.x).toDouble(),
                                            (startPos.y - lastTapPos.y).toDouble()
                                        ) <= doubleTapDistancePx
                                    if (isDoubleTap) {
                                        pendingSingleTapJob?.cancel()
                                        pendingSingleTapJob = null
                                        lastTapTimeMs = 0L
                                        val delta = if (startPos.x < viewW / 2f) -10.0 else 10.0
                                        onSeekRelative(delta)
                                        seekToast = if (delta < 0) "−10s" else "+10s"
                                        seekToastNonce++
                                        bumpHud()
                                    } else {
                                        lastTapTimeMs = nowMs
                                        lastTapPos = startPos
                                        pendingSingleTapJob?.cancel()
                                        pendingSingleTapJob = coroutineScope.launch {
                                            delay(doubleTapTimeoutMs)
                                            if (latestActiveSheet != ActiveSheet.NONE) {
                                                activeSheet = ActiveSheet.NONE
                                            } else if (latestHudVisible) {
                                                hudVisible = false
                                            } else {
                                                bumpHud()
                                            }
                                        }
                                    }
                                }
                            }
                            TouchGestureMode.SPEED_2X, TouchGestureMode.PINCH -> Unit
                        }
                    }
                }
            }
    ) {
        // Media3 subtitles, drawn by Compose (MPV burns its own libass subtitles into the video surface)
        if (state.engineName == ENGINE_MEDIA3) {
            ComposeSubtitles(state = state, liftForHud = hudVisible)
        }

        // Engine switch / fallback toast (top-center glass pill)
        AnimatedVisibility(
            visible = engineToast != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 36.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(GlassFillFocused)
                    .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 22.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.SwapHoriz, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Text(engineToast.orEmpty(), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Optional compact stats pill (top-right)
        AnimatedVisibility(
            visible = state.showStats,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 36.dp, end = 48.dp)
        ) {
            val fpsText = if (state.fps > 0.1) String.format(Locale.US, "%.3f fps", state.fps) else ""
            val brText = if (state.bitrateMbps > 0.1) String.format(Locale.US, "%.1f Mbps", state.bitrateMbps) else ""
            val bufText = if (state.bufferedAheadSec > 0.1) String.format(Locale.US, "buf: %.1fs", state.bufferedAheadSec) else ""
            val dropsText = "drops: ${state.droppedFrames}"
            val res = if (state.videoWidth > 0) "${state.videoWidth}x${state.videoHeight}" else state.resolutionBadge
            val decoder = state.decoderName.ifBlank { state.hwdecMode }
            val summary = listOf(res, state.videoCodec, state.hdrBadge, brText, bufText, fpsText, dropsText, "${state.engineName}:$decoder")
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(GlassFill)
                    .border(1.dp, GlassBorder, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = summary.ifBlank { "${state.engineName} Active" },
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        // Center Buffering Indicator
        if (state.isBuffering && state.errorMessage == null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(CircleShape)
                    .background(GlassFill)
                    .border(1.dp, GlassBorder, CircleShape)
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        // Quick-Seek Toast
        AnimatedVisibility(
            visible = scrubPreviewSec == null && seekToast != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(GlassFill)
                    .border(1.dp, GlassBorder, RoundedCornerShape(999.dp))
                    .padding(horizontal = 24.dp, vertical = 10.dp)
            ) {
                Text(
                    text = seekToast.orEmpty(),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Error Banner
        if (state.errorMessage != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE6181014))
                    .border(1.dp, Color(0x88FF6B6B), RoundedCornerShape(16.dp))
                    .padding(horizontal = 28.dp, vertical = 20.dp)
            ) {
                Text(
                    text = state.errorMessage,
                    color = Color.White,
                    fontSize = 16.sp
                )
            }
        }

        // Main Minimal Glass HUD (Top + Bottom vignettes & controls)
        AnimatedVisibility(
            visible = hudVisible && !isTouchLocked,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(200)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top soft obsidian vignette
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)
                            )
                        )
                )

                // Top-left Title + Monochrome Badges
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 52.dp, top = 40.dp, end = 240.dp)
                ) {
                    Text(
                        text = state.title,
                        color = Color.White,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    val fpsBadge = formatCinemaFrameRateBadge(state.videoFrameRate)
                    val speedBadge = if (abs(state.playbackSpeed - 1.0) > 0.01) "${state.playbackSpeed}x" else ""
                    val nightBadge = if (state.nightMode) "🌙 Night" else ""
                    val sleepBadge = when (sleepTimerMode) {
                        SleepTimerMode.OFF -> ""
                        SleepTimerMode.END_OF_EPISODE -> "🌙 End of Ep"
                        else -> {
                            val remMs = sleepTimerRemainingMs ?: sleepTimerMode.durationMs ?: 0L
                            val mins = ((remMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                            "🌙 ${mins}m"
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            state.resolutionBadge,
                            state.hdrBadge,
                            fpsBadge,
                            state.audioBadge,
                            speedBadge,
                            nightBadge,
                            sleepBadge,
                            state.engineName
                        )
                            .filter { it.isNotBlank() }
                            .forEach { badge ->
                                GlassBadge(text = badge)
                            }
                    }
                }

                // Bottom soft obsidian vignette
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(250.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                            )
                        )
                )

                // Bottom Timeline + Glass Pills
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 52.dp, vertical = 38.dp)
                ) {
                    // Progress Timeline (shows live scrubPreviewSec while accelerating!)
                    val displayPos = scrubPreviewSec ?: state.positionSec
                    val progress = if (state.durationSec > 0.0) {
                        (displayPos / state.durationSec).toFloat().coerceIn(0f, 1f)
                    } else 0f

                    val preview = scrubPreviewSec
                    if (preview != null) {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val width = minOf(200.dp, maxWidth)
                            val left = (maxWidth * progress - width / 2).coerceIn(0.dp, maxWidth - width)
                            val chapter = resolvedChapters.lastOrNull { it.timeSec <= preview }?.title
                            val shape = RoundedCornerShape(12.dp)
                            Column(
                                Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset(x = left).width(width)
                                    .background(GlassFill, shape).border(1.dp, GlassBorder, shape)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = formatTime(preview),
                                    color = Color.White,
                                    style = TextStyle(
                                        fontSize = 16.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum"
                                    )
                                )
                                Text(
                                    text = formatScrubDelta(preview - scrubBaseSec),
                                    color = Color.White.copy(alpha = 0.72f),
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        fontFeatureSettings = "tnum"
                                    )
                                )
                                if (!chapter.isNullOrBlank()) {
                                    Text(chapter, color = Color.White, fontSize = 12.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    } else Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatTime(displayPos),
                            color = Color.White.copy(alpha = 0.92f),
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum"
                            )
                        )
                        val remainingSec = (state.durationSec - displayPos).coerceAtLeast(0.0)
                        Text(
                            text = if (state.durationSec > 0) {
                                "-${formatTime(remainingSec)} · Ends ${formatEndsAt(remainingSec / state.playbackSpeed.coerceAtLeast(0.1), use24h)}"
                            } else "--:--",
                            color = Color.White.copy(alpha = 0.72f),
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum"
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val bufferedProgress = if (state.durationSec > 0.0 && state.bufferedAheadSec > 0.0) {
                        ((state.positionSec + state.bufferedAheadSec) / state.durationSec).toFloat().coerceIn(0f, 1f)
                    } else 0f

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
                            val cy = size.height / 2f
                            val trackH = if (focusOnTimeline) 6.dp.toPx() else 4.dp.toPx()
                            val dotRadius = if (focusOnTimeline) 8.dp.toPx() else 5.5.dp.toPx()
                            val trackStart = dotRadius
                            val trackEnd = (size.width - dotRadius).coerceAtLeast(trackStart)
                            val trackSpan = (trackEnd - trackStart).coerceAtLeast(0f)

                            // Layer 1: Subtle frosted base track
                            drawLine(
                                color = Color.White.copy(alpha = 0.20f),
                                start = Offset(trackStart, cy),
                                end = Offset(trackEnd, cy),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round
                            )

                            // Layer 2: Translucent read-ahead buffered segment
                            if (bufferedProgress > progress && trackSpan > 0f) {
                                val bufferedX = trackStart + trackSpan * bufferedProgress
                                drawLine(
                                    color = Color.White.copy(alpha = 0.42f),
                                    start = Offset(trackStart, cy),
                                    end = Offset(bufferedX, cy),
                                    strokeWidth = trackH,
                                    cap = StrokeCap.Round
                                )
                            }

                            // Chapter ticks
                            if (state.durationSec > 0.0 && trackSpan > 0f) {
                                resolvedChapterPositions.forEach { chap ->
                                    val x = trackStart + ((chap / state.durationSec).toFloat().coerceIn(0f, 1f)) * trackSpan
                                    drawLine(
                                        color = Color.White.copy(alpha = 0.45f),
                                        start = Offset(x, cy - 5.dp.toPx()),
                                        end = Offset(x, cy + 5.dp.toPx()),
                                        strokeWidth = 1.5.dp.toPx()
                                    )
                                }
                            }

                            // Layer 3: Crisp pure-white active progress track + smooth focus dot
                            val activeX = trackStart + trackSpan * progress
                            drawLine(
                                color = Color.White,
                                start = Offset(trackStart, cy),
                                end = Offset(activeX, cy),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round
                            )

                            // Soft halo + crisp white scrub dot
                            drawCircle(
                                color = accent.copy(alpha = if (focusOnTimeline) 0.45f else 0.28f),
                                radius = dotRadius * 1.9f,
                                center = Offset(activeX, cy)
                            )
                            drawCircle(
                                color = Color.White,
                                radius = dotRadius,
                                center = Offset(activeX, cy)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Minimal Glass Control Pills
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassControlPill(
                            icon = if (state.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            label = if (state.isPaused) "Play" else "Pause",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.PLAY,
                            onClick = { onTogglePlayPause(); bumpHud() }
                        )
                        GlassControlPill(
                            icon = Icons.Rounded.Replay10,
                            label = "Replay 10s",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.REPLAY_10S,
                            onClick = { triggerReplayWhatDidTheySay() }
                        )
                        GlassControlPill(
                            icon = Icons.Rounded.FastForward,
                            label = "Family Skip",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.FAMILY_SKIP,
                            onClick = { triggerFamilyPanicSkip() }
                        )
                        if (nextEpPillVisible) {
                            GlassControlPill(
                                icon = Icons.Rounded.SkipNext,
                                label = "Next Ep",
                                accent = accent,
                                focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.NEXT_EPISODE,
                                onClick = {
                                    upNextTriggered = true
                                    effectivePlayNext?.invoke()
                                }
                            )
                        }
                        GlassControlPill(
                            icon = Icons.Rounded.Subtitles,
                            label = "Subs",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.SUBTITLES,
                            onClick = { openTrackSheet(ActiveSheet.SUBTITLES) }
                        )
                        GlassControlPill(
                            icon = Icons.Rounded.GraphicEq,
                            label = "Audio",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.AUDIO,
                            onClick = { openTrackSheet(ActiveSheet.AUDIO) }
                        )
                        if (availableSources.size > 1) {
                            GlassControlPill(
                                icon = Icons.Rounded.SwapHoriz,
                                label = "Sources",
                                accent = accent,
                                focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.SOURCES,
                                onClick = { openSourcesSheet() }
                            )
                        }
                        if (chaptersPillVisible) {
                            GlassControlPill(
                                icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                                label = "Chapters",
                                accent = accent,
                                focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.CHAPTERS,
                                onClick = { sheetFocusIndex = currentChapterIdx.coerceAtLeast(0); activeSheet = ActiveSheet.CHAPTERS; bumpHud() }
                            )
                        }
                        if (castMembers.isNotEmpty()) {
                            GlassControlPill(
                                icon = Icons.Rounded.People,
                                label = "Cast",
                                accent = accent,
                                focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.CAST,
                                onClick = { sheetFocusIndex = 0; activeSheet = ActiveSheet.CAST; bumpHud() }
                            )
                        }
                        if (isTouchscreenDevice) {
                            GlassControlPill(
                                icon = Icons.Rounded.Lock,
                                label = "Lock",
                                accent = accent,
                                focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.TOUCH_LOCK,
                                onClick = {
                                    isTouchLocked = true
                                    hudVisible = false
                                    activeSheet = ActiveSheet.NONE
                                    unlockPillVisible = true
                                    unlockPillNonce++
                                }
                            )
                        }
                        GlassControlPill(
                            icon = Icons.Rounded.Tune,
                            label = "Settings",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.SETTINGS,
                            onClick = { sheetFocusIndex = 0; activeSheet = ActiveSheet.SETTINGS; bumpHud() }
                        )
                    }
                }
            }
        }

        // Subtle Watch Party status pill (top-right when HUD is visible)
        AnimatedVisibility(
            visible = !watchPartyRoomCode.isNullOrBlank() && hudVisible && activeSheet == ActiveSheet.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 36.dp, end = 48.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xCC0A0C10))
                    .border(1.dp, Color(0x557CE8A8), RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF7CE8A8))
                )
                Text(
                    text = "Watch Party · ${watchPartyRoomCode.orEmpty()}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Amazon Prime-style X-Ray Cast Strip when paused (clean, zero clutter)
        AnimatedVisibility(
            visible = state.isPaused && !hudVisible && activeSheet == ActiveSheet.NONE && castMembers.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 48.dp, top = 36.dp, end = 48.dp)
        ) {
            val summary = remember(castMembers) {
                castMembers.take(4).joinToString("  ·  ") { c ->
                    if (!c.character.isNullOrBlank()) "${c.name} (${c.character})" else c.name
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xCC0A0C10))
                    .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "X-RAY",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
                Text(
                    text = summary,
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Smart Skip Intro / Skip Recap floating pill (bottom-right, clears subtitle zone)
        AnimatedVisibility(
            visible = skipPillActive && !upNextCardVisible && !hudVisible && !isTouchLocked && activeSheet == ActiveSheet.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 52.dp, bottom = 140.dp)
        ) {
            val seg = activeSkipSegment
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White)
                    .clickable {
                        if (seg != null) {
                            seekAbsoluteWithTracking(seg.endMs / 1000.0)
                            dismissedSkipSegmentId = seg.id
                        }
                    }
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.SkipNext, contentDescription = null, tint = Color.Black, modifier = Modifier.size(20.dp))
                Text(
                    text = seg?.kind?.label ?: SkipSegmentKind.INTRO.label,
                    color = Color.Black,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Cancelable 10-second "Up Next" Minimal Glass Card (credits chapter, final 15s, or playback end)
        AnimatedVisibility(
            visible = showUpNext && !isTouchLocked,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(200)),
            modifier = Modifier
                .align(if (isCompactWidth) Alignment.BottomCenter else Alignment.BottomEnd)
                .padding(
                    start = if (isCompactWidth) 12.dp else 0.dp,
                    end = if (isCompactWidth) 12.dp else 52.dp,
                    bottom = if (isCompactWidth) 28.dp else 68.dp
                )
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth(0.92f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xEB0E1016))
                    .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "UP NEXT",
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp
                    )
                    Text(
                        text = "Starting in ${upNextCountdownSec}s",
                        color = Color.White.copy(alpha = 0.72f),
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            fontFeatureSettings = "tnum"
                        )
                    )
                }
                Text(
                    text = effectiveNextLabel.orEmpty(),
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val countdownFraction = (upNextCountdownSec.toFloat() / UP_NEXT_COUNTDOWN_SECONDS.toFloat()).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.16f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(countdownFraction)
                            .background(accent)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (upNextFocusPlay) Color.White else GlassFill)
                            .border(
                                width = if (upNextFocusPlay) 2.dp else 1.dp,
                                color = if (upNextFocusPlay) Color.White else GlassBorder,
                                shape = RoundedCornerShape(999.dp)
                            )
                            .clickable {
                                upNextTriggered = true
                                effectivePlayNext?.invoke()
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = if (upNextFocusPlay) Color.Black else Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Play Now",
                            color = if (upNextFocusPlay) Color.Black else Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (!upNextFocusPlay) GlassFillFocused else GlassFill)
                            .border(
                                width = if (!upNextFocusPlay) 2.dp else 1.dp,
                                color = if (!upNextFocusPlay) GlassBorderFocused else GlassBorder,
                                shape = RoundedCornerShape(999.dp)
                            )
                            .clickable { upNextCancelled = true }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Cancel",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = if (!upNextFocusPlay) FontWeight.SemiBold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Floating "Tap-to-Sync Subtitles" Card
        AnimatedVisibility(
            visible = tapSyncCue != null && activeSheet == ActiveSheet.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 12.dp, end = 12.dp, bottom = if (isCompactWidth) 48.dp else 110.dp)
        ) {
            val cue = tapSyncCue
            if (cue != null) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 380.dp)
                        .fillMaxWidth(0.92f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xEB0E1016))
                        .border(1.5.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "TAP-TO-SYNC SUBTITLES",
                        color = accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp
                    )
                    Text(
                        text = "Press OK the moment you hear: \"${cue.second}\"",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (tapSyncFocusConfirm) Color.White else GlassFill)
                                .border(
                                    width = if (tapSyncFocusConfirm) 2.dp else 1.dp,
                                    color = if (tapSyncFocusConfirm) Color.White else GlassBorder,
                                    shape = RoundedCornerShape(999.dp)
                                )
                                .clickable { applyTapSync(cue.first) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "OK · Sync Now",
                                color = if (tapSyncFocusConfirm) Color.Black else Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (!tapSyncFocusConfirm) GlassFillFocused else GlassFill)
                                .border(
                                    width = if (!tapSyncFocusConfirm) 2.dp else 1.dp,
                                    color = if (!tapSyncFocusConfirm) GlassBorderFocused else GlassBorder,
                                    shape = RoundedCornerShape(999.dp)
                                )
                                .clickable { tapSyncCue = null }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Cancel",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = if (!tapSyncFocusConfirm) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        // "Press Back again to exit" guard toast
        AnimatedVisibility(
            visible = exitArmed,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 150.dp) // sits above subtitles, never on top of them
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(GlassFill)
                    .border(1.dp, GlassBorder, RoundedCornerShape(999.dp))
                    .padding(horizontal = 22.dp, vertical = 10.dp)
            ) {
                Text("Press Back again to exit", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Minimal Glass Floating Sheet (Subtitles / Audio / Sources / Chapters / Settings)
        AnimatedVisibility(
            visible = activeSheet != ActiveSheet.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (isCompactWidth) Alignment.Center else Alignment.CenterEnd)
                .padding(
                    start = if (isCompactWidth) 12.dp else 0.dp,
                    end = if (isCompactWidth) 12.dp else 52.dp
                )
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth(0.92f)
                    .heightIn(max = 460.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xE80D0F14))
                    .border(1.dp, accent.copy(alpha = 0.34f), RoundedCornerShape(20.dp))
                    .padding(22.dp)
            ) {
                when (activeSheet) {
                    ActiveSheet.SUBTITLES -> {
                        Column {
                            Text("Subtitles", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                item(key = "sub-off") {
                                    val noneSelected = state.subtitleTracks.none { it.selected }
                                    GlassSheetRow(
                                        title = "Off",
                                        subtitle = "Disable subtitles",
                                        selected = noneSelected,
                                        focused = sheetFocusIndex == 0,
                                        onClick = {
                                            localTempSubActive = false
                                            onSelectSubtitle(null)
                                            activeSheet = ActiveSheet.NONE
                                            bumpHud()
                                        }
                                    )
                                }
                                itemsIndexed(
                                    items = state.subtitleTracks,
                                    key = { idx, track -> "sub-${track.id}-$idx" }
                                ) { idx, track ->
                                    GlassSheetRow(
                                        title = track.title.ifBlank { track.lang.uppercase().ifBlank { "Track ${track.id}" } },
                                        subtitle = listOf(track.lang.uppercase(), track.codec.uppercase()).filter { it.isNotBlank() }.joinToString(" · "),
                                        badges = buildList {
                                            if (track.forced) add("FORCED")
                                            if (track.sdh) add("SDH")
                                            if (track.external) add("EXT")
                                        },
                                        selected = track.selected,
                                        focused = sheetFocusIndex == idx + 1,
                                        onClick = {
                                            localTempSubActive = false
                                            onSelectSubtitle(track.id)
                                            activeSheet = ActiveSheet.NONE
                                            bumpHud()
                                        }
                                    )
                                }
                                if (hasOnlineSubSearch) {
                                    item(key = "sub-search-online") {
                                        GlassSheetRow(
                                            title = "Search Online Subtitles...",
                                            subtitle = "Download & load live in any language",
                                            badges = listOf("ONLINE"),
                                            selected = false,
                                            focused = sheetFocusIndex == subSearchRowIdx,
                                            onClick = {
                                                sheetFocusIndex = 0
                                                activeSheet = ActiveSheet.ONLINE_SUBTITLES
                                                val (code, _) = ONLINE_SUB_LANG_OPTIONS[onlineSubLangIndex.coerceIn(0, ONLINE_SUB_LANG_OPTIONS.lastIndex)]
                                                triggerOnlineSubSearch(code)
                                                bumpHud()
                                            }
                                        )
                                    }
                                }
                                item(key = "sub-timing") {
                                    val hasOffset = abs(state.subDelaySec) > 0.005
                                    GlassSheetRow(
                                        title = "Subtitle Timing · ${formatSubDelay(state.subDelaySec)}",
                                        subtitle = if (hasOffset) "◀ -0.25s   |   +0.25s ▶  ·  OK to reset" else "◀ -0.25s   |   +0.25s ▶",
                                        badges = if (hasOffset) listOf("RESET") else emptyList(),
                                        selected = false,
                                        focused = sheetFocusIndex == subTimingRowIdx,
                                        onClick = {
                                            if (hasOffset) {
                                                setSubDelayExact(0.0)
                                                seekToast = "Subtitle timing reset (0.0s)"
                                                seekToastNonce++
                                            }
                                            bumpHud()
                                        }
                                    )
                                }
                                if (onRequestNextSrtCue != null) {
                                    item(key = "sub-tap-sync") {
                                        GlassSheetRow(
                                            title = "Tap-to-Sync Subtitles",
                                            subtitle = "Press OK when you hear the next line",
                                            badges = listOf("SYNC"),
                                            selected = false,
                                            focused = sheetFocusIndex == subTapSyncRowIdx,
                                            onClick = { startTapToSync() }
                                        )
                                    }
                                }
                                if (onTranslateSubtitles != null) {
                                    item(key = "sub-ai-translate") {
                                        val rowFocused = sheetFocusIndex == subAiTranslateRowIdx
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(if (rowFocused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
                                                .border(
                                                    width = if (rowFocused) 1.5.dp else 1.dp,
                                                    color = if (rowFocused) Color.White else Color(0x22FFFFFF),
                                                    shape = RoundedCornerShape(12.dp)
                                                )
                                                .padding(horizontal = 14.dp, vertical = 11.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "AI Translate Subtitles →",
                                                    color = Color.White,
                                                    fontSize = 14.sp,
                                                    fontWeight = if (rowFocused) FontWeight.SemiBold else FontWeight.Medium
                                                )
                                                if (isTranslatingSubtitles) {
                                                    CircularProgressIndicator(
                                                        color = Color.White,
                                                        strokeWidth = 2.dp,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                AI_TRANSLATE_LANGS.forEachIndexed { pillIdx, (code, label) ->
                                                    val pillFocused = rowFocused && aiTranslateLangIndex == pillIdx
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .background(
                                                                if (pillFocused) Color.White else Color(0x26FFFFFF)
                                                            )
                                                            .border(
                                                                width = if (pillFocused) 1.5.dp else 1.dp,
                                                                color = if (pillFocused) Color.White else Color(0x33FFFFFF),
                                                                shape = RoundedCornerShape(999.dp)
                                                            )
                                                            .clickable(enabled = !isTranslatingSubtitles) {
                                                                aiTranslateLangIndex = pillIdx
                                                                triggerAiTranslate(code, label)
                                                                bumpHud()
                                                            }
                                                            .padding(vertical = 6.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            text = label,
                                                            color = if (pillFocused) Color.Black else Color.White,
                                                            fontSize = 11.sp,
                                                            fontWeight = if (pillFocused) FontWeight.SemiBold else FontWeight.Medium,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ActiveSheet.ONLINE_SUBTITLES -> {
                        val (activeLangCode, activeLangLabel) = ONLINE_SUB_LANG_OPTIONS[
                            onlineSubLangIndex.coerceIn(0, ONLINE_SUB_LANG_OPTIONS.lastIndex)
                        ]
                        Column {
                            Text("Online Subtitles", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                item(key = "online-sub-lang-filter") {
                                    GlassSheetRow(
                                        title = "Language: $activeLangLabel  ◀ / ▶ to switch",
                                        subtitle = if (isSearchingOnlineSubtitles) {
                                            "Searching..."
                                        } else {
                                            "${onlineSubtitles.size} result${if (onlineSubtitles.size == 1) "" else "s"} · Press OK or ◀ / ▶"
                                        },
                                        badges = listOf(activeLangCode.uppercase()),
                                        selected = false,
                                        focused = sheetFocusIndex == 0,
                                        onClick = {
                                            cycleOnlineSubLang(+1)
                                            bumpHud()
                                        }
                                    )
                                }
                                when {
                                    isSearchingOnlineSubtitles -> {
                                        item(key = "online-sub-loading") {
                                            Row(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                CircularProgressIndicator(
                                                    color = Color.White,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                Text(
                                                    text = "Searching $activeLangLabel subtitles...",
                                                    color = Color.White.copy(alpha = 0.78f),
                                                    fontSize = 14.sp
                                                )
                                            }
                                        }
                                    }
                                    onlineSubtitles.isEmpty() -> {
                                        item(key = "online-sub-empty") {
                                            Text(
                                                text = "No online subtitles found for $activeLangLabel",
                                                color = Color.White.copy(alpha = 0.6f),
                                                fontSize = 14.sp,
                                                modifier = Modifier.padding(vertical = 12.dp)
                                            )
                                        }
                                    }
                                    else -> {
                                        itemsIndexed(
                                            items = onlineSubtitles,
                                            key = { idx, opt -> "online-sub-${opt.id}-$idx" }
                                        ) { idx, opt ->
                                            GlassSheetRow(
                                                title = opt.label,
                                                subtitle = listOf(opt.language.uppercase(), opt.source)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" · "),
                                                badges = if (opt.isHearingImpaired) listOf("HI") else emptyList(),
                                                selected = false,
                                                focused = sheetFocusIndex == idx + 1,
                                                onClick = {
                                                    onSelectOnlineSubtitle?.invoke(opt) { uri, label, lang ->
                                                        onAddAndSelectExternalSubtitle?.invoke(uri, label, lang)
                                                    }
                                                    activeSheet = ActiveSheet.NONE
                                                    bumpHud()
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ActiveSheet.AUDIO -> {
                        Column {
                            Text("Audio & Sync", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Sync: ${formatPlainAudioSync(state.audioDelaySec)}",
                                color = if (abs(state.audioDelaySec) > 0.005) Color(0xFF93C5FD) else Color.White.copy(alpha = 0.6f),
                                fontSize = 12.sp
                            )
                            if (audioOutputBadge.isNotBlank()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(Color(0x1EFFFFFF))
                                        .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(999.dp))
                                        .padding(horizontal = 11.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.GraphicEq,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = audioOutputBadge,
                                        color = Color.White.copy(alpha = 0.9f),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            val currentDelayMs = Math.round(state.audioDelaySec * 1000.0).toInt()
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                itemsIndexed(
                                    items = audioSheetRows,
                                    key = { _, row ->
                                        when (row) {
                                            is AudioSheetRow.ActiveExternalBanner -> "audio_ext_banner"
                                            is AudioSheetRow.Track -> "audio-${row.track.id}-${row.idx}"
                                            AudioSheetRow.TapToSync -> "audio_tap_sync"
                                            AudioSheetRow.QuickPresets -> "audio_quick_presets"
                                            AudioSheetRow.SoundTooEarly -> "audio_sync_early"
                                            AudioSheetRow.SoundTooLate -> "audio_sync_late"
                                            AudioSheetRow.ResetSync -> "audio_sync_reset"
                                            AudioSheetRow.ExternalAudioToggle -> "audio_ext_toggle"
                                            is AudioSheetRow.ExternalAudioCandidate -> "audio_ext_${row.id}_${row.idx}"
                                        }
                                    }
                                ) { rowIdx, row ->
                                    val rowFocused = sheetFocusIndex == rowIdx
                                    when (row) {
                                        is AudioSheetRow.ActiveExternalBanner -> {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(if (rowFocused) Color(0x3D4ADE80) else Color(0x2422C55E))
                                                    .border(
                                                        width = if (rowFocused) 1.5.dp else 1.dp,
                                                        color = if (rowFocused) Color(0xFF86EFAC) else Color(0x664ADE80),
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                    .clickable {
                                                        sheetFocusIndex = rowIdx
                                                        onClearExternalAudio?.invoke()
                                                        seekToast = "Restored original audio"
                                                        seekToastNonce++
                                                        bumpHud()
                                                    }
                                                    .padding(horizontal = 14.dp, vertical = 11.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = "Using audio from: ${row.label}",
                                                    color = Color(0xFFDCFCE7),
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(999.dp))
                                                            .background(if (rowFocused) Color.White else Color(0x33FFFFFF))
                                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                                    ) {
                                                        Text(
                                                            text = "Back to Original Audio",
                                                            color = if (rowFocused) Color.Black else Color.White,
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.SemiBold
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        is AudioSheetRow.Track -> {
                                            val (friendlyTitle, friendlySubtitle) = formatFriendlyAudioTrack(row.track)
                                            GlassSheetRow(
                                                title = friendlyTitle,
                                                subtitle = friendlySubtitle,
                                                selected = row.track.selected,
                                                focused = rowFocused,
                                                onClick = {
                                                    onSelectAudio(row.track.id)
                                                    activeSheet = ActiveSheet.NONE
                                                    bumpHud()
                                                }
                                            )
                                        }
                                        AudioSheetRow.TapToSync -> {
                                            val (title, subtitle, badge) = when (audioTapSyncStage) {
                                                AudioTapSyncStage.IDLE -> Triple(
                                                    "Tap to Sync",
                                                    audioTapConfirmMsg ?: "Auto-measure delay in 2 taps",
                                                    "2-TAP"
                                                )
                                                AudioTapSyncStage.WAITING_FOR_LIPS -> Triple(
                                                    "1. Tap when lips move / clap",
                                                    "Press OK or tap at the exact visual cue",
                                                    "STEP 1/2"
                                                )
                                                AudioTapSyncStage.WAITING_FOR_SOUND -> Triple(
                                                    "2. Tap when you hear the sound",
                                                    "Press OK or tap the instant you hear it",
                                                    "STEP 2/2"
                                                )
                                            }
                                            GlassSheetRow(
                                                title = title,
                                                subtitle = subtitle,
                                                badges = listOf(badge),
                                                selected = audioTapSyncStage != AudioTapSyncStage.IDLE,
                                                focused = rowFocused,
                                                onClick = {
                                                    sheetFocusIndex = rowIdx
                                                    handleAudioTapSyncClick()
                                                    bumpHud()
                                                }
                                            )
                                        }
                                        AudioSheetRow.QuickPresets -> {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(if (rowFocused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
                                                    .border(
                                                        width = if (rowFocused) 1.5.dp else 1.dp,
                                                        color = if (rowFocused) Color.White else Color(0x22FFFFFF),
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = "Quick Presets",
                                                    color = Color.White.copy(alpha = 0.78f),
                                                    fontSize = 12.sp,
                                                    fontWeight = if (rowFocused) FontWeight.SemiBold else FontWeight.Medium
                                                )
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    AUDIO_SYNC_PRESETS.forEachIndexed { chipIdx, (label, delayMs) ->
                                                        val chipFocused = rowFocused && audioPresetIndex == chipIdx
                                                        val isCurrentPreset = currentDelayMs == delayMs
                                                        Box(
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .clip(RoundedCornerShape(999.dp))
                                                                .background(
                                                                    when {
                                                                        chipFocused -> Color.White
                                                                        isCurrentPreset -> Color(0x4093C5FD)
                                                                        else -> Color(0x26FFFFFF)
                                                                    }
                                                                )
                                                                .border(
                                                                    width = if (chipFocused) 1.5.dp else 1.dp,
                                                                    color = when {
                                                                        chipFocused -> Color.White
                                                                        isCurrentPreset -> Color(0x9993C5FD)
                                                                        else -> Color(0x33FFFFFF)
                                                                    },
                                                                    shape = RoundedCornerShape(999.dp)
                                                                )
                                                                .clickable {
                                                                    sheetFocusIndex = rowIdx
                                                                    applyAudioPreset(chipIdx)
                                                                    bumpHud()
                                                                }
                                                                .padding(horizontal = 8.dp, vertical = 7.dp),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            Text(
                                                                text = label,
                                                                color = if (chipFocused) Color.Black else Color.White,
                                                                fontSize = 11.sp,
                                                                fontWeight = if (chipFocused || isCurrentPreset) FontWeight.SemiBold else FontWeight.Medium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        AudioSheetRow.SoundTooEarly -> {
                                            GlassSheetRow(
                                                title = "Sound is Too Early",
                                                subtitle = "Push audio 50ms later so voices match lips",
                                                selected = false,
                                                focused = rowFocused,
                                                onClick = {
                                                    sheetFocusIndex = rowIdx
                                                    onAdjustAudioDelay(+0.05)
                                                    bumpHud()
                                                }
                                            )
                                        }
                                        AudioSheetRow.SoundTooLate -> {
                                            GlassSheetRow(
                                                title = "Sound is Too Late",
                                                subtitle = "Pull audio 50ms earlier so voices match lips",
                                                selected = false,
                                                focused = rowFocused,
                                                onClick = {
                                                    sheetFocusIndex = rowIdx
                                                    onAdjustAudioDelay(-0.05)
                                                    bumpHud()
                                                }
                                            )
                                        }
                                        AudioSheetRow.ResetSync -> {
                                            GlassSheetRow(
                                                title = "Reset Audio Sync (0 ms)",
                                                subtitle = "Return to original timing",
                                                selected = false,
                                                focused = rowFocused,
                                                onClick = {
                                                    sheetFocusIndex = rowIdx
                                                    applyAudioDelayMs(0)
                                                    bumpHud()
                                                }
                                            )
                                        }
                                        AudioSheetRow.ExternalAudioToggle -> {
                                            val count = externalAudioCandidates.size
                                            GlassSheetRow(
                                                title = "Upgrade Audio From Another Version",
                                                subtitle = when {
                                                    isMergingExternalAudio -> "Merging audio..."
                                                    externalAudioExpanded -> "Pick a version to borrow its sound"
                                                    else -> "$count version${if (count == 1) "" else "s"} with better audio"
                                                },
                                                badges = listOf(
                                                    when {
                                                        isMergingExternalAudio -> "MERGING"
                                                        externalAudioExpanded -> "HIDE"
                                                        else -> "SHOW"
                                                    }
                                                ),
                                                selected = false,
                                                focused = rowFocused,
                                                onClick = {
                                                    sheetFocusIndex = rowIdx
                                                    externalAudioExpanded = !externalAudioExpanded
                                                    bumpHud()
                                                }
                                            )
                                        }
                                        is AudioSheetRow.ExternalAudioCandidate -> {
                                            val isSelected = !activeExternalAudioLabel.isNullOrBlank() &&
                                                activeExternalAudioLabel == row.label
                                            GlassSheetRow(
                                                title = row.label,
                                                subtitle = if (isMergingExternalAudio) "Merging audio..." else "Use audio from this version",
                                                badges = if (isMergingExternalAudio) listOf("...") else emptyList(),
                                                selected = isSelected,
                                                focused = rowFocused,
                                                onClick = {
                                                    sheetFocusIndex = rowIdx
                                                    if (!isMergingExternalAudio) {
                                                        onSelectExternalAudioId?.invoke(row.id)
                                                    }
                                                    bumpHud()
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ActiveSheet.SOURCES -> {
                        Column {
                            Text("Switch Source", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                itemsIndexed(
                                    items = availableSources,
                                    key = { idx, source -> "source-${source.id}-$idx" }
                                ) { idx, source ->
                                    val isActive = source.id == activeSourceId
                                    GlassSheetRow(
                                        title = source.label,
                                        subtitle = listOf(source.sizeBadge, source.audioBadge)
                                            .filter { it.isNotBlank() }
                                            .joinToString(" · "),
                                        badges = listOf(source.qualityBadge).filter { it.isNotBlank() },
                                        selected = isActive,
                                        focused = sheetFocusIndex == idx,
                                        onClick = {
                                            if (!isActive) {
                                                onSwitchSource?.invoke(source, positionMs)
                                            }
                                            activeSheet = ActiveSheet.NONE
                                            bumpHud()
                                        }
                                    )
                                }
                            }
                        }
                    }
                    ActiveSheet.CHAPTERS -> {
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Chapters", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                if (state.chapters.isEmpty() && aiChapters.isNotEmpty()) {
                                    GlassBadge(text = "AI")
                                }
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            when {
                                resolvedChapters.isNotEmpty() -> {
                                    GlassSheetList(focusIndex = sheetFocusIndex) {
                                        itemsIndexed(
                                            items = resolvedChapters,
                                            key = { idx, chap -> "chap-${chap.index}-$idx" }
                                        ) { idx, chap ->
                                            val isCurrent = idx == currentChapterIdx
                                            GlassSheetRow(
                                                title = chap.title,
                                                subtitle = formatTime(chap.timeSec),
                                                badges = if (isCurrent) listOf("NOW") else emptyList(),
                                                selected = isCurrent,
                                                focused = sheetFocusIndex == idx,
                                                onClick = {
                                                    seekAbsoluteWithTracking(chap.timeSec)
                                                    activeSheet = ActiveSheet.NONE
                                                    bumpHud()
                                                }
                                            )
                                        }
                                    }
                                }
                                isGeneratingAiChapters -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = "Generating AI chapters...",
                                            color = Color.White.copy(alpha = 0.78f),
                                            fontSize = 14.sp
                                        )
                                    }
                                }
                                onGenerateAiChapters != null -> {
                                    GlassSheetRow(
                                        title = "✨ Generate AI Chapters",
                                        subtitle = "Auto-detect key scenes & timestamps",
                                        badges = listOf("AI"),
                                        selected = false,
                                        focused = sheetFocusIndex == 0,
                                        onClick = {
                                            onGenerateAiChapters()
                                            bumpHud()
                                        }
                                    )
                                }
                                else -> {
                                    Text(
                                        text = "No chapters available",
                                        color = Color.White.copy(alpha = 0.6f),
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    }
                    ActiveSheet.CAST -> {
                        val density = LocalDensity.current
                        val avatarPx = with(density) { 44.dp.roundToPx().coerceAtLeast(1) }
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Cast", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                GlassBadge(text = "X-RAY")
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                itemsIndexed(
                                    items = castMembers,
                                    key = { idx, member -> "cast-${member.name}-$idx" }
                                ) { idx, member ->
                                    val focused = sheetFocusIndex == idx
                                    val imageRequest = remember(context, member.photoUrl, avatarPx) {
                                        member.photoUrl?.takeIf { it.isNotBlank() }?.let { url ->
                                            ImageRequest.Builder(context)
                                                .data(url)
                                                .size(avatarPx, avatarPx)
                                                .allowRgb565(true)
                                                .crossfade(false)
                                                .memoryCachePolicy(CachePolicy.ENABLED)
                                                .diskCachePolicy(CachePolicy.ENABLED)
                                                .build()
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
                                            .border(
                                                width = if (focused) 1.5.dp else 1.dp,
                                                color = if (focused) Color.White else Color(0x22FFFFFF),
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                            .clickable {
                                                sheetFocusIndex = idx
                                                bumpHud()
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(CircleShape)
                                                .background(Color(0x26FFFFFF))
                                                .border(1.dp, Color(0x33FFFFFF), CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (imageRequest != null) {
                                                AsyncImage(
                                                    model = imageRequest,
                                                    contentDescription = member.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize().clip(CircleShape)
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Rounded.Person,
                                                    contentDescription = null,
                                                    tint = Color.White.copy(alpha = 0.72f),
                                                    modifier = Modifier.size(22.dp)
                                                )
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = member.name,
                                                color = Color.White,
                                                fontSize = 14.sp,
                                                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (!member.character.isNullOrBlank()) {
                                                Text(
                                                    text = member.character,
                                                    color = Color.White.copy(alpha = 0.62f),
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    ActiveSheet.SETTINGS -> {
                        Column {
                            Text("Player Settings", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                itemsIndexed(
                                    items = state.supportedSettings,
                                    key = { _, setting -> "setting-${setting.name}" }
                                ) { idx, setting ->
                                    val (value, on) = when (setting) {
                                        PlayerSetting.NIGHT_MODE -> {
                                            val dialogueBoostActive = state.supportedSettings.contains(PlayerSetting.DIALOGUE_BOOST) &&
                                                !state.audioPassthrough
                                            val nightLabel = when {
                                                !state.nightMode -> "Off"
                                                dialogueBoostActive -> "On · Dialogue Boost + Dim Subs"
                                                else -> "On · Dim Subs"
                                            }
                                            nightLabel to state.nightMode
                                        }
                                        PlayerSetting.SLEEP_TIMER -> {
                                            val label = when (sleepTimerMode) {
                                                SleepTimerMode.OFF -> "Off"
                                                SleepTimerMode.END_OF_EPISODE -> "End of Episode"
                                                else -> {
                                                    val remMs = sleepTimerRemainingMs ?: sleepTimerMode.durationMs ?: 0L
                                                    val mins = ((remMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                                                    "${mins} min"
                                                }
                                            }
                                            label to (sleepTimerMode != SleepTimerMode.OFF)
                                        }
                                        PlayerSetting.ENGINE -> engineLabel(state.engineName) to false
                                        PlayerSetting.LANGUAGE_FILTER -> formatLanguageFilter(state.preferredLanguages) to false
                                        PlayerSetting.SUB_SIZE -> state.subSize to false
                                        PlayerSetting.SUB_BRIGHTNESS -> state.subBrightness to false
                                        PlayerSetting.SUB_DELAY -> String.format(Locale.US, "%+.1fs", state.subDelaySec) to false
                                        PlayerSetting.SPEED -> "${state.playbackSpeed}x" to false
                                        PlayerSetting.ASPECT -> state.aspectMode to false
                                        PlayerSetting.HWDEC -> state.hwdecMode to false
                                        PlayerSetting.AUDIO_PASSTHROUGH ->
                                            (if (state.audioPassthrough) "On" else "Off") to state.audioPassthrough
                                        PlayerSetting.AUTO_SKIP_INTRO ->
                                            (if (state.autoSkipIntro) "On (Automatic)" else "Off (Show Button)") to state.autoSkipIntro
                                        PlayerSetting.DIALOGUE_BOOST -> when {
                                            state.audioPassthrough -> "Off (Passthrough)" to false
                                            state.dialogueBoost -> "On" to true
                                            else -> "Off" to false
                                        }
                                        PlayerSetting.STATS -> (if (state.showStats) "On" else "Off") to state.showStats
                                    }
                                    GlassSheetRow(
                                        title = setting.label,
                                        subtitle = value,
                                        selected = on,
                                        focused = sheetFocusIndex == idx,
                                        onClick = {
                                            sheetFocusIndex = idx
                                            when (setting) {
                                                PlayerSetting.LANGUAGE_FILTER -> {
                                                    sheetFocusIndex = 0
                                                    activeSheet = ActiveSheet.LANGUAGES
                                                }
                                                PlayerSetting.SLEEP_TIMER -> {
                                                    onSetSleepTimer?.invoke(sleepTimerMode.next())
                                                }
                                                PlayerSetting.SUB_DELAY -> {
                                                    onCycleSetting(PlayerSetting.SUB_DELAY)
                                                    onSubDelayChanged?.invoke(0.0)
                                                }
                                                else -> onCycleSetting(setting)
                                            }
                                            bumpHud()
                                        }
                                    )
                                }
                            }
                        }
                    }
                    ActiveSheet.LANGUAGES -> {
                        Column {
                            Text("Language Filter", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                item(key = "lang-all") {
                                    GlassSheetRow(
                                        title = "All Languages",
                                        subtitle = "Show every audio & subtitle track",
                                        selected = state.preferredLanguages.isEmpty(),
                                        focused = sheetFocusIndex == 0,
                                        onClick = {
                                            sheetFocusIndex = 0
                                            onToggleLanguage(null)
                                            bumpHud()
                                        }
                                    )
                                }
                                itemsIndexed(
                                    items = LANGUAGE_OPTIONS,
                                    key = { _, option -> "lang-${option.code}" }
                                ) { idx, option ->
                                    GlassSheetRow(
                                        title = option.label,
                                        subtitle = option.code.uppercase(),
                                        selected = option.code in state.preferredLanguages,
                                        focused = sheetFocusIndex == idx + 1,
                                        onClick = {
                                            sheetFocusIndex = idx + 1
                                            onToggleLanguage(option.code)
                                            bumpHud()
                                        }
                                    )
                                }
                            }
                        }
                    }
                    ActiveSheet.NONE -> {}
                }
            }
        }

        // Floating Touch Precision Scrub Preview Pill (when horizontal dragging with HUD hidden)
        AnimatedVisibility(
            visible = isTouchscreenDevice && touchScrubActive && !hudVisible && !isTouchLocked && scrubPreviewSec != null,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val preview = scrubPreviewSec
            if (preview != null) {
                val chapter = resolvedChapters.lastOrNull { it.timeSec <= preview }?.title
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(GlassFillFocused)
                        .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = formatTime(preview),
                        color = Color.White,
                        style = TextStyle(
                            fontSize = 20.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        )
                    )
                    Text(
                        text = formatScrubDelta(preview - scrubBaseSec),
                        color = accent,
                        style = TextStyle(
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        )
                    )
                    if (!chapter.isNullOrBlank()) {
                        Text(
                            text = chapter,
                            color = Color.White.copy(alpha = 0.82f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Press-and-Hold "2x Speed" Floating Glass Pill (touchscreens)
        AnimatedVisibility(
            visible = isTouchscreenDevice && isHoldSpeed2x && !isTouchLocked,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 36.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(GlassFillFocused)
                    .border(1.dp, accent.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 20.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.FastForward,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "2x Speed",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Liquid Glass Vertical Indicator Pill for Touch Brightness (left) / Volume (right)
        AnimatedVisibility(
            visible = isTouchscreenDevice && touchIndicatorVisible && !isTouchLocked,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(
                    if (touchIndicatorKind == TouchVerticalIndicator.BRIGHTNESS) Alignment.CenterStart
                    else Alignment.CenterEnd
                )
                .padding(horizontal = 36.dp)
        ) {
            TouchVerticalLevelPill(
                kind = touchIndicatorKind,
                level = touchIndicatorLevel,
                accent = accent
            )
        }

        // Translucent Touch Lock "Unlock" Pill (touchscreens only)
        AnimatedVisibility(
            visible = isTouchscreenDevice && isTouchLocked && unlockPillVisible,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(220)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 44.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x99111318))
                    .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                    .clickable {
                        isTouchLocked = false
                        unlockPillVisible = false
                        seekToast = "Controls unlocked"
                        seekToastNonce++
                    }
                    .padding(horizontal = 20.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.LockOpen,
                    contentDescription = "Unlock controls",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Unlock",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/**
 * Soft-HDR subtitle renderer for Media3 cues. Sizes mirror mpv's sub-font-size (scaled px at 720 lines,
 * so px * 0.75 = sp on a 540 dp tall TV canvas). A dark stroke plus a soft shadow keeps text legible on
 * bright HDR highlights without the white-box look of Media3's default SubtitleView.
 */
@Composable
private fun BoxScope.ComposeSubtitles(state: PlayerUiState, liftForHud: Boolean) {
    val bottomPad by androidx.compose.animation.core.animateDpAsState(
        if (liftForHud) 200.dp else 54.dp, animationSpec = tween(250), label = "subLift"
    )
    val color = if (state.nightMode) {
        Color(NIGHT_MODE_SUB_COLOR_INT)
    } else {
        Color(
            android.graphics.Color.parseColor(
                SUB_BRIGHTNESS.firstOrNull { it.first == state.subBrightness }?.second ?: SUB_BRIGHTNESS.first().second
            )
        )
    }
    if (state.activeSubtitleImages.isNotEmpty()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val videoSize = media3VideoSize(state, maxWidth.value, maxHeight.value)
            val videoWidth = videoSize?.first?.dp ?: maxWidth
            val videoHeight = videoSize?.second?.dp ?: maxHeight
            val originX = (maxWidth - videoWidth) / 2
            val originY = (maxHeight - videoHeight) / 2
            state.activeSubtitleImages.forEach { img ->
                val w = videoWidth * img.width
                val h = if (img.height > 0f) videoHeight * img.height
                else w * (img.bitmap.height.toFloat() / img.bitmap.width.coerceAtLeast(1))
                val anchor = when (img.lineAnchor) {
                    androidx.media3.common.text.Cue.ANCHOR_TYPE_END -> h
                    androidx.media3.common.text.Cue.ANCHOR_TYPE_MIDDLE -> h / 2
                    else -> 0.dp
                }
                val top = originY + videoHeight * img.y - anchor
                val y = if (liftForHud && img.y > 0.65f) minOf(top, maxHeight - bottomPad - h) else top
                Image(
                    colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color, androidx.compose.ui.graphics.BlendMode.Modulate),
                    bitmap = img.bitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .align(AbsoluteAlignment.TopLeft)
                        .absoluteOffset(x = originX + videoWidth * img.x, y = y.coerceAtLeast(0.dp))
                        .size(w, h)
                )
            }
        }
    }
    val text = state.activeSubtitleText
    if (text.isBlank()) return
    val px = SUB_SIZES.firstOrNull { it.first == state.subSize }?.second ?: 46
    val fontSize = (px * 0.75f).sp
    val base = TextStyle(
        fontSize = fontSize,
        lineHeight = fontSize * 1.18f,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        textDirection = androidx.compose.ui.text.style.TextDirection.Content
    )
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = 96.dp, end = 96.dp, bottom = bottomPad),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = base.copy(color = Color.Black.copy(alpha = 0.82f), drawStyle = Stroke(width = 5f, join = StrokeJoin.Round))
        )
        Text(
            text = text,
            style = base.copy(color = color, shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(0f, 2f), blurRadius = 8f))
        )
    }
}

/**
 * Sheet list that keeps the D-pad focused row on screen. Focus is anchored as the third visible row,
 * so long chapter/subtitle lists scroll smoothly with context above and below.
 */
@Composable
private fun GlassSheetList(focusIndex: Int, content: LazyListScope.() -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(focusIndex) {
        listState.animateScrollToItem((focusIndex - 2).coerceAtLeast(0))
    }
    LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun GlassBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x40FFFFFF))
            .border(1.dp, Color(0x55FFFFFF), RoundedCornerShape(6.dp))
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp
        )
    }
}

@Composable
private fun GlassControlPill(
    icon: ImageVector,
    label: String,
    focused: Boolean,
    onClick: () -> Unit,
    accent: Color = DefaultMoodAccent
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (focused) GlassFillFocused else GlassFill)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) GlassBorderFocused else accent.copy(alpha = 0.28f),
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun GlassSheetRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    focused: Boolean,
    badges: List<String> = emptyList(),
    onClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) Color(0x33FFFFFF) else Color(0x14FFFFFF))
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else Color(0x22FFFFFF),
                shape = RoundedCornerShape(12.dp)
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.62f),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        badges.forEach { label ->
            Text(
                text = label,
                color = Color.White.copy(alpha = 0.86f),
                fontSize = 10.sp,
                modifier = Modifier.padding(end = 5.dp)
                    .background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 5.dp, vertical = 2.dp)
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Selected",
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun formatSubDelay(delaySec: Double): String {
    val rounded = Math.round(delaySec * 100.0) / 100.0
    return when {
        abs(rounded) < 0.005 -> "0.0s"
        abs(rounded * 10.0 - Math.round(rounded * 10.0)) < 0.01 -> String.format(Locale.US, "%+.1fs", rounded)
        else -> String.format(Locale.US, "%+.2fs", rounded)
    }
}

private fun formatTime(seconds: Double): String {
    val total = abs(seconds).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

private val EndsAt12h = DateTimeFormatter.ofPattern("h:mm a")
private val EndsAt24h = DateTimeFormatter.ofPattern("HH:mm")

private fun formatEndsAt(remainingSec: Double, use24h: Boolean): String =
    LocalTime.now().plusSeconds(remainingSec.toLong()).format(if (use24h) EndsAt24h else EndsAt12h)

internal fun formatFriendlyAudioTrack(track: MediaTrack): Pair<String, String> {
    val langCode = track.lang.trim().lowercase(Locale.US)
    val langName = when (langCode) {
        "en", "eng" -> "English"
        "ar", "ara" -> "Arabic"
        "es", "spa" -> "Spanish"
        "fr", "fra", "fre" -> "French"
        "de", "deu", "ger" -> "German"
        "it", "ita" -> "Italian"
        "pt", "por" -> "Portuguese"
        "ja", "jpn" -> "Japanese"
        "ko", "kor" -> "Korean"
        "hi", "hin" -> "Hindi"
        "tr", "tur" -> "Turkish"
        else -> track.lang.uppercase(Locale.US).ifBlank { "Audio ${track.id}" }
    }
    val chLabel = when (track.channels) {
        8 -> "7.1"
        6 -> "5.1"
        2 -> "2.0"
        1 -> "Mono"
        else -> ""
    }
    val rawCodec = track.codec.trim().lowercase(Locale.US)
    val rawTitle = track.title.trim().lowercase(Locale.US)
    val isAtmos = rawTitle.contains("atmos") || rawCodec.contains("atmos") || rawCodec.contains("joc")
    val qualityLabel = when {
        isAtmos && (track.channels == 0 || track.channels >= 6) -> "Cinema Surround (Dolby Atmos)"
        track.channels == 2 -> "Clear Stereo (2.0)"
        track.channels == 1 -> "Clear Mono"
        rawCodec.contains("truehd") || rawCodec.contains("mlp") -> "Studio Lossless (TrueHD)"
        rawCodec.contains("dts-hd") || rawCodec.contains("dtshd") || rawCodec.contains("dts:x") -> "Studio Lossless (DTS-HD)"
        rawCodec.contains("flac") || rawCodec.contains("pcm") -> "Studio Lossless"
        track.channels >= 6 || rawCodec.contains("eac3") || rawCodec.contains("ec-3") || rawCodec.contains("ac3") || rawCodec.contains("ac-3") || rawCodec.contains("dts") ->
            if (chLabel.isNotBlank()) "Home Theater Surround ($chLabel)" else "Home Theater Surround"
        else -> "Standard Audio"
    }
    val isBest = isAtmos || rawCodec.contains("truehd") || rawCodec.contains("dts-hd") || rawCodec.contains("dtshd")
    val displayTitle = "$langName · $qualityLabel"
    val techParts = listOfNotNull(
        if (isBest) "Best Quality" else null,
        track.title.takeIf { it.isNotBlank() && !it.equals(langName, ignoreCase = true) && !it.equals(langCode, ignoreCase = true) },
        track.codec.uppercase(Locale.US).takeIf { it.isNotBlank() },
        chLabel.takeIf { it.isNotBlank() }
    )
    return displayTitle to techParts.joinToString(" · ")
}

internal fun formatPlainAudioSync(delaySec: Double): String {
    val ms = Math.round(delaySec * 1000.0)
    return when {
        ms == 0L -> "In Sync (0 ms)"
        ms > 0L -> "Shifted ${ms}ms later (fixes early sound)"
        else -> "Shifted ${abs(ms)}ms earlier (fixes late sound)"
    }
}

/**
 * Progressive hold-to-scrub step curve for TV D-pad Left/Right holds (0 buffering storms).
 * repeats 1..4 -> 10s, 5..10 -> 30s, 11..18 -> 120s, 19+ -> 300s.
 */
internal fun holdScrubStepSeconds(repeatCount: Int): Double = when {
    repeatCount <= 4 -> 10.0
    repeatCount <= 10 -> 30.0
    repeatCount <= 18 -> 120.0
    else -> 300.0
}

/** Formats scrub preview delta as compact signed timestamp (e.g. "+2:30", "-0:45", "+1:02:30"). */
internal fun formatScrubDelta(deltaSec: Double): String {
    val sign = if (deltaSec >= 0.0) "+" else "-"
    val total = abs(deltaSec).toLong()
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0L) {
        String.format(Locale.US, "%s%d:%02d:%02d", sign, h, m, s)
    } else {
        String.format(Locale.US, "%s%d:%02d", sign, m, s)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun TouchVerticalLevelPill(
    kind: TouchVerticalIndicator,
    level: Float,
    accent: Color
) {
    val clamped = level.coerceIn(0f, 1f)
    val icon = when (kind) {
        TouchVerticalIndicator.BRIGHTNESS -> Icons.Rounded.Brightness6
        TouchVerticalIndicator.VOLUME -> if (clamped <= 0.01f) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp
    }
    Column(
        modifier = Modifier
            .width(52.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(GlassFillFocused)
            .border(1.dp, accent.copy(alpha = 0.5f), RoundedCornerShape(999.dp))
            .padding(vertical = 14.dp, horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(120.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.22f)),
            contentAlignment = Alignment.BottomCenter
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(clamped)
                    .clip(RoundedCornerShape(999.dp))
                    .background(accent)
            )
        }
        Text(
            text = "${(clamped * 100f).roundToInt()}%",
            color = Color.White,
            style = TextStyle(
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum"
            ),
            maxLines = 1
        )
    }
}
