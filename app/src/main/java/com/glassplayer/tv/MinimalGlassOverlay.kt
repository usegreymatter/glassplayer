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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.TvProfile
import com.glassplayer.tv.hub.data.formatFrameRateBadge
import com.glassplayer.tv.hub.ui.isDedicatedVoiceHardwareKeyCode
import com.glassplayer.tv.hub.ui.isVoiceShortcutKeyCode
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

private enum class HudPill { PLAY, FAMILY_SKIP, NEXT_EPISODE, SUBTITLES, AUDIO, SOURCES, TOUCH_LOCK, SETTINGS }

private enum class TouchGestureMode { UNDECIDED, BRIGHTNESS, VOLUME, SCRUB, SPEED_2X, PINCH }

private enum class TouchVerticalIndicator { BRIGHTNESS, VOLUME }

internal val GlassFill = Color(0xB8111318)
internal val GlassFillFocused = Color(0xE61F232C)
internal val GlassBorder = Color(0x38FFFFFF)
internal val GlassBorderFocused = Color(0xF5FFFFFF)

/** Neutral luminous accent used until the first video sample arrives. */
val DefaultMoodAccent = Color(0xFFDDE3EE)

private const val EXIT_GUARD_MS = 2_200L
private const val SCRUB_END_GUARD_SEC = 3.0
private const val UP_NEXT_TRIGGER_REMAINING_SEC = 15.0
private const val UP_NEXT_COUNTDOWN_SECONDS = 10
private const val STILL_WATCHING_TIMEOUT_MS = 60_000L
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
    // Separate from [state] (whose positionSec is zeroed) so ticks don't recompose this overlay.
    position: State<PlaybackPosition>,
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
    /** Any remote key press (resets the "Still watching?" counter). */
    onUserInteraction: (() -> Unit)? = null,
    /** Up Next countdown ran out; true = start next episode, false = ask "Still watching?" first. */
    onAutoAdvance: ((suppressed: Boolean) -> Boolean)? = null,
    stillWatchingTitle: String = "",
    panicSkipSeconds: Int = 45,
    isInPictureInPicture: Boolean = false,
    tvSafeAreaDp: Int = 0,
    pauseCaption: PauseCaption? = null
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
    val settingsSheetRows = remember(chaptersPillVisible, castMembers.isNotEmpty(), state.supportedSettings) {
        buildList {
            add(SettingsSheetRow.QuickFixEngine)
            add(SettingsSheetRow.QuickFixVersion)
            add(SettingsSheetRow.QuickFixAudioDelay)
            if (chaptersPillVisible) add(SettingsSheetRow.Chapters)
            if (castMembers.isNotEmpty()) add(SettingsSheetRow.Cast)
            state.supportedSettings.forEach { add(SettingsSheetRow.Setting(it)) }
        }
    }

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
    var stillWatchingShown by remember(effectiveNextLabel) { mutableStateOf(false) }
    var stillWatchingKeep by remember(effectiveNextLabel) { mutableStateOf(true) }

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

    // Only call from event handlers, effects or derivedStateOf: a direct read in this function's
    // composition would subscribe the whole overlay to every position tick.
    fun positionSec(): Double = position.value.positionSec
    fun positionMs(): Long = (positionSec() * 1000.0).toLong().coerceAtLeast(0L)

    fun applyTapSync(cueStartSec: Double) {
        val delay = computeTapSyncDelaySec(cueStartSec, positionSec())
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
        val cue = onRequestNextSrtCue?.invoke(positionSec())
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
        if (!chaptersPillVisible && activeSheet == ActiveSheet.CHAPTERS) {
            activeSheet = ActiveSheet.NONE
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
        if (castMembers.isEmpty() && activeSheet == ActiveSheet.CAST) {
            activeSheet = ActiveSheet.NONE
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
    val durationMs = (state.durationSec * 1000.0).toLong().coerceAtLeast(0L)
    // derivedStateOf: recompose only when the chapter or skip segment changes, not on each tick.
    val currentChapterIdx = remember(resolvedChapters, position) {
        derivedStateOf { resolvedChapters.indexOfLast { positionSec() >= it.timeSec } }
    }.value
    val activeSkipSegment = remember(resolvedChapters, durationMs, externalSkipSegments, position) {
        derivedStateOf { findActiveSkipSegment(resolvedChapters, positionMs(), durationMs, externalSkipSegments) }
    }.value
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
    val creditsChapterStartSec = remember(resolvedChapters, state.durationSec) {
        findCreditsChapterStartSec(resolvedChapters, state.durationSec)
    }
    val inUpNextWindow = remember(state.durationSec, creditsChapterStartSec, position) {
        val durationSec = state.durationSec
        derivedStateOf {
            isInUpNextWindow(positionSec(), durationSec, creditsChapterStartSec, UP_NEXT_TRIGGER_REMAINING_SEC)
        }
    }.value
    val upNextEligible = !effectiveNextLabel.isNullOrBlank() && effectivePlayNext != null &&
        sleepTimerMode != SleepTimerMode.END_OF_EPISODE &&
        scrubPreviewSec == null &&
        !upNextCancelled && !upNextTriggered && !stillWatchingShown && (state.hasEnded || inUpNextWindow)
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
                val suppressed = watchPartyRoomCode != null || sleepTimerMode == SleepTimerMode.END_OF_EPISODE
                if (onAutoAdvance?.invoke(suppressed) == false) {
                    stillWatchingShown = true // calm prompt instead of an unattended auto-play
                } else {
                    upNextTriggered = true
                    effectivePlayNext?.invoke()
                }
                break
            }
            delay(1_000L)
            upNextCountdownSec = (upNextCountdownSec - 1).coerceAtLeast(0)
        }
    }

    // Progressive hold-to-scrub & quick-action states
    var holdScrubActive by remember { mutableStateOf(false) }
    var holdScrubPendingDelta by remember { mutableDoubleStateOf(0.0) }
    var holdScrubHeartbeatNonce by remember { mutableIntStateOf(0) }
    var scrubPendingWaitTarget by remember { mutableStateOf<Double?>(null) }
    var ffLongPressTriggered by remember { mutableStateOf(false) }

    // Close Tap-to-Sync / sheet -> cancel active hold-scrub -> hide HUD -> dismiss Up Next / Skip pill -> "Press Back again" guard -> exit player
    fun handleBack() {
        when {
            stillWatchingShown -> onExit()
            isTouchLocked -> {
                unlockPillVisible = true
                unlockPillNonce++
            }
            holdScrubActive -> {
                holdScrubActive = false
                holdScrubPendingDelta = 0.0
                scrubPreviewSec = null
                scrubPendingWaitTarget = null
                scrubStreak = 0
                scrubDir = 0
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
                sheetFocusIndex = settingsSheetRows.indexOfFirst {
                    it is SettingsSheetRow.Setting && it.setting == PlayerSetting.LANGUAGE_FILTER
                }.coerceAtLeast(0)
                interactionNonce++
            }
            activeSheet == ActiveSheet.CHAPTERS -> {
                activeSheet = ActiveSheet.SETTINGS
                sheetFocusIndex = settingsSheetRows.indexOfFirst { it is SettingsSheetRow.Chapters }.coerceAtLeast(0)
                interactionNonce++
            }
            activeSheet == ActiveSheet.CAST -> {
                activeSheet = ActiveSheet.SETTINGS
                sheetFocusIndex = settingsSheetRows.indexOfFirst { it is SettingsSheetRow.Cast }.coerceAtLeast(0)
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
    val familySkipPillVisible = remember(context, hudVisible) {
        val prefs = PlayerPrefs(context)
        prefs.familyAutoSkipExplicit || prefs.familyMuteProfanity
    }
    LaunchedEffect(familySkipPillVisible) {
        if (!familySkipPillVisible && focusedPill == HudPill.FAMILY_SKIP) {
            focusedPill = HudPill.PLAY
        }
    }
    val isCompactWidth = LocalConfiguration.current.screenWidthDp < 600
    val use24h = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }

    // Paused Frame: idle time walks HUD -> pure frame -> drift -> gallery; any key/touch restores the HUD.
    var lastInputAt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var pauseStage by remember { mutableStateOf(PauseStage.Hud) }
    var pauseRemaining by remember { mutableStateOf<String?>(null) }
    val latestDurationSec by rememberUpdatedState(state.durationSec)
    val latestPlaybackSpeed by rememberUpdatedState(state.playbackSpeed)
    LaunchedEffect(state.isPaused, activeSheet, lastInputAt, state.errorMessage) {
        pauseStage = PauseStage.Hud
        if (!state.isPaused || activeSheet != ActiveSheet.NONE || state.errorMessage != null) return@LaunchedEffect
        // Idle counts from when this pause/dismiss began, not from a stale earlier key press.
        val idleAnchor = maxOf(lastInputAt, SystemClock.elapsedRealtime())
        while (true) {
            val next = pauseStageFor(pauseIdleMs(SystemClock.elapsedRealtime(), idleAnchor))
            if (next != pauseStage) { pauseStage = next; if (next != PauseStage.Hud) hudVisible = false }
            val dur = latestDurationSec
            val remMs = ((dur - positionSec()) / latestPlaybackSpeed.coerceAtLeast(0.1) * 1000.0).toLong().coerceAtLeast(0L)
            pauseRemaining = if (dur > 0.0) formatRemainingLine(remMs, System.currentTimeMillis(), use24h) else null
            delay(500)
        }
    }
    val isTv = remember(context) {
        val pm = context.packageManager
        pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            (context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
                Configuration.UI_MODE_TYPE_TELEVISION
    }
    val isTouchscreenDevice = remember(context, isTv) {
        !isTv && context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }
    val haptic = LocalHapticFeedback.current
    fun triggerTouchHaptic(type: HapticFeedbackType) {
        if (isTouchscreenDevice) {
            haptic.performHapticFeedback(type)
        }
    }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val coroutineScope = rememberCoroutineScope()

    val latestOnSetPlaybackSpeed by rememberUpdatedState(onSetPlaybackSpeed)
    val latestAspectMode by rememberUpdatedState(state.aspectMode)
    val latestHudVisible by rememberUpdatedState(hudVisible)
    val latestActiveSheet by rememberUpdatedState(activeSheet)
    val latestTapSyncCue by rememberUpdatedState(tapSyncCue)

    // Self-contained fallback timer for "What Did They Say?" (-10s + temp 15s subtitles)
    var localTempSubActive by remember { mutableStateOf(false) }
    var localTempSubNonce by remember { mutableIntStateOf(0) }

    // Family Panic Skip temporary mute restoration
    var panicMuteNonce by remember { mutableIntStateOf(0) }
    var panicShouldRestoreMute by remember { mutableStateOf(false) }

    // Phone/Tablet touch gesture states (zero interference on TV)
    var touchScrubActive by remember { mutableStateOf(false) }
    var isHoldSpeed2x by remember { mutableStateOf(false) }
    var holdSpeedPriorSpeed by remember { mutableStateOf<Double?>(null) }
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
                    val am = audioManager
                    if (am != null && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (panicShouldRestoreMute) {
                panicShouldRestoreMute = false
                runCatching {
                    val am = audioManager
                    if (am != null && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                    }
                }
            }
            val prior = holdSpeedPriorSpeed
            if (prior != null || isHoldSpeed2x) {
                holdSpeedPriorSpeed = null
                isHoldSpeed2x = false
                latestOnSetPlaybackSpeed?.invoke(prior ?: 1.0)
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
        lastInputAt = SystemClock.elapsedRealtime(); pauseStage = PauseStage.Hud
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
                if (abs(positionSec() - target) < 4.0) break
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
            val target = (positionSec() + delta)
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
            scrubBaseSec = positionSec()
            scrubPreviewSec = positionSec()
        }
        holdScrubActive = true
        scrubStreak = repeatCount
        scrubDir = dir
        val current = scrubPreviewSec ?: positionSec()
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
        triggerTouchHaptic(HapticFeedbackType.TextHandleMove)
        if (onWhatDidTheySay != null) {
            onWhatDidTheySay()
            seekToast = if (state.subtitleTracks.isNotEmpty() && state.subtitleTracks.none { it.selected }) {
                "Replay −10s · Temp Subtitles"
            } else {
                "Replay −10s"
            }
            seekToastNonce++
            bumpHud()
            return
        }
        if (state.durationSec > 0.0) {
            val targetSec = (positionSec() - 10.0).coerceIn(0.0, state.durationSec)
            seekAbsoluteWithTracking(targetSec)
        } else {
            seekRelativeWithTracking(-10.0)
        }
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
        triggerTouchHaptic(HapticFeedbackType.LongPress)
        val skipSec = panicSkipSeconds.coerceAtLeast(1)
        runCatching {
            val am = audioManager
            if (am != null) {
                val wasAlreadyMuted = am.isStreamMute(AudioManager.STREAM_MUSIC) ||
                    am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
                if (!wasAlreadyMuted) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                    panicShouldRestoreMute = true
                    panicMuteNonce++
                } else if (panicShouldRestoreMute) {
                    // Extend the temporary mute window on consecutive Panic Skip presses
                    panicMuteNonce++
                }
            }
        }
        if (state.durationSec > 0.0) {
            val guardCeiling = (state.durationSec - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0)
            val upperBound = if (positionSec() > guardCeiling) {
                positionSec().coerceAtMost(state.durationSec)
            } else {
                guardCeiling
            }
            val target = (positionSec() + skipSec).coerceIn(0.0, upperBound)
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
        triggerTouchHaptic(HapticFeedbackType.LongPress)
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
        if (familySkipPillVisible) add(HudPill.FAMILY_SKIP)
        if (nextEpPillVisible) add(HudPill.NEXT_EPISODE)
        add(HudPill.SUBTITLES)
        add(HudPill.AUDIO)
        if (availableSources.size > 1) add(HudPill.SOURCES)
        if (isTouchscreenDevice) add(HudPill.TOUCH_LOCK)
        add(HudPill.SETTINGS)
    }

    // Settings rows differ per engine; keep focus valid when a live engine switch shortens the list.
    // Resolved at key-event time from the live focus index: a value captured during composition goes
    // stale when D-pad presses arrive faster than recomposition (Down x6 + OK would act on the old row).
    fun focusedSetting(): PlayerSetting? =
        (settingsSheetRows.getOrNull(sheetFocusIndex) as? SettingsSheetRow.Setting)?.setting
    LaunchedEffect(settingsSheetRows.size) {
        if (activeSheet == ActiveSheet.SETTINGS) {
            sheetFocusIndex = sheetFocusIndex.coerceIn(0, settingsSheetRows.lastIndex.coerceAtLeast(0))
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
                lastInputAt = SystemClock.elapsedRealtime()
                val wakeStage = pauseStage
                if (wakeStage != PauseStage.Hud) {
                    pauseStage = PauseStage.Hud; hudVisible = true
                    val isTransport = keyEvent.key == Key.MediaPlay || keyEvent.key == Key.MediaPause || keyEvent.key == Key.MediaPlayPause
                    onUserInteraction?.invoke()
                    if (wakeConsumesKey(wakeStage, isTransport)) return@onPreviewKeyEvent true
                } else onUserInteraction?.invoke()
                if (stillWatchingShown) {
                    when (keyEvent.key) {
                        Key.DirectionLeft, Key.DirectionRight ->
                            stillWatchingKeep = StillWatchingSelection.keepFocusedAfterHorizontal(keyEvent.key == Key.DirectionLeft)
                        Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                            if (stillWatchingKeep) { upNextTriggered = true; stillWatchingShown = false; effectivePlayNext?.invoke() } else onExit()
                        }
                        Key.Back -> return@onPreviewKeyEvent false // BackHandler exits
                        Key.Escape -> if (keyEvent.nativeKeyEvent.repeatCount == 0) handleBack()
                        else -> Unit
                    }
                    return@onPreviewKeyEvent true
                }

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

                if (isVoiceShortcutKeyCode(nativeKeyCode)) {
                    val allowWithHud = isDedicatedVoiceHardwareKeyCode(nativeKeyCode) ||
                        nativeKeyCode == AndroidKeyEvent.KEYCODE_STAR
                    if (keyEvent.nativeKeyEvent.repeatCount == 0 &&
                        activeSheet == ActiveSheet.NONE &&
                        (allowWithHud || !hudVisible) &&
                        onVoiceClick != null
                    ) {
                        hudVisible = false
                        onVoiceClick()
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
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
                                    ActiveSheet.SETTINGS -> settingsSheetRows.lastIndex.coerceAtLeast(0)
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
                                        onSwitchSource?.invoke(source, positionMs())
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
                                when (val row = settingsSheetRows.getOrNull(sheetFocusIndex)) {
                                    SettingsSheetRow.QuickFixEngine -> {
                                        onCycleSetting(PlayerSetting.ENGINE)
                                        bumpHud()
                                    }
                                    SettingsSheetRow.QuickFixVersion -> {
                                        if (availableSources.size > 1) {
                                            openSourcesSheet()
                                        } else {
                                            seekToast = "No alternate versions available for this stream"
                                            seekToastNonce++
                                            bumpHud()
                                        }
                                    }
                                    SettingsSheetRow.QuickFixAudioDelay -> {
                                        openTrackSheet(ActiveSheet.AUDIO)
                                    }
                                    SettingsSheetRow.Chapters -> {
                                        sheetFocusIndex = currentChapterIdx.coerceAtLeast(0)
                                        activeSheet = ActiveSheet.CHAPTERS
                                        bumpHud()
                                    }
                                    SettingsSheetRow.Cast -> {
                                        sheetFocusIndex = 0
                                        activeSheet = ActiveSheet.CAST
                                        bumpHud()
                                    }
                                    is SettingsSheetRow.Setting -> {
                                        when (row.setting) {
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
                                            else -> onCycleSetting(row.setting)
                                        }
                                    }
                                    null -> Unit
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
                                    HudPill.TOUCH_LOCK -> {
                                        isTouchLocked = true
                                        hudVisible = false
                                        activeSheet = ActiveSheet.NONE
                                        unlockPillVisible = true
                                        unlockPillNonce++
                                        triggerTouchHaptic(HapticFeedbackType.LongPress)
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
                                val dur = latestDurationSec
                                if (dur > 0.0) {
                                    val target = (positionSec() + delta)
                                        .coerceIn(0.0, (dur - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0))
                                    seekAbsoluteWithTracking(target)
                                } else {
                                    seekRelativeWithTracking(delta)
                                }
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
                        val down = awaitFirstDown(requireUnconsumed = true)
                        if (down.isConsumed || latestActiveSheet != ActiveSheet.NONE || latestTapSyncCue != null) {
                            pendingSingleTapJob?.cancel()
                            pendingSingleTapJob = null
                            return@awaitEachGesture
                        }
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
                        var touchScrubStartSec = positionSec()
                        var touchScrubTargetSec = positionSec()
                        var initialPinchDist = 0f
                        var pinchHandled = false
                        var movedBeyondSlop = false
                        var childConsumed = false

                        val activity = context.findActivity()

                        try {
                            while (true) {
                                val canHold2x = !sheetOpenAtStart &&
                                    mode == TouchGestureMode.UNDECIDED &&
                                    !movedBeyondSlop &&
                                    initialPinchDist <= 0f &&
                                    latestOnSetPlaybackSpeed != null &&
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
                                    holdSpeedPriorSpeed = priorSpeed
                                    speedBoostActive = true
                                    isHoldSpeed2x = true
                                    latestOnSetPlaybackSpeed?.invoke(2.0)
                                    triggerTouchHaptic(HapticFeedbackType.LongPress)
                                    continue
                                }

                                if (mode == TouchGestureMode.UNDECIDED && event.changes.any { it.isConsumed }) {
                                    childConsumed = true
                                    pendingSingleTapJob?.cancel()
                                    pendingSingleTapJob = null
                                    break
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
                                        triggerTouchHaptic(HapticFeedbackType.TextHandleMove)
                                        touchScrubStartSec = positionSec()
                                        touchScrubTargetSec = positionSec()
                                        scrubBaseSec = touchScrubStartSec
                                        scrubPreviewSec = touchScrubTargetSec
                                        touchScrubActive = true
                                    } else if (abs(totalDy) >= abs(totalDx)) {
                                        if (startPos.x < viewW / 3f) {
                                            mode = TouchGestureMode.BRIGHTNESS
                                            triggerTouchHaptic(HapticFeedbackType.TextHandleMove)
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
                                            triggerTouchHaptic(HapticFeedbackType.TextHandleMove)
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
                                holdSpeedPriorSpeed = null
                                isHoldSpeed2x = false
                                latestOnSetPlaybackSpeed?.invoke(priorSpeed)
                            }
                        }

                        if (childConsumed) return@awaitEachGesture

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
                                if (!movedBeyondSlop && latestActiveSheet == ActiveSheet.NONE && latestTapSyncCue == null) {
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
                                        val dur = latestDurationSec
                                        if (dur > 0.0) {
                                            val target = (positionSec() + delta)
                                                .coerceIn(0.0, (dur - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0))
                                            seekAbsoluteWithTracking(target)
                                        } else {
                                            seekRelativeWithTracking(delta)
                                        }
                                        triggerTouchHaptic(HapticFeedbackType.TextHandleMove)
                                        seekToast = if (delta < 0) "−10s" else "+10s"
                                        seekToastNonce++
                                        bumpHud()
                                    } else {
                                        lastTapTimeMs = nowMs
                                        lastTapPos = startPos
                                        pendingSingleTapJob?.cancel()
                                        pendingSingleTapJob = coroutineScope.launch {
                                            delay(doubleTapTimeoutMs)
                                            if (latestActiveSheet != ActiveSheet.NONE || latestTapSyncCue != null) {
                                                return@launch
                                            }
                                            if (latestHudVisible) {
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
            ComposeSubtitles(state = state, liftForHud = hudVisible, isCompactWidth = isCompactWidth)
        }

        PausedFrameOverlay(pauseStage, pauseCaption, state.title, pauseRemaining, if (isTv) tvSafeAreaDp else 0)

        // Outer HUD container with optional TV overscan safe-area inset
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isTv && tvSafeAreaDp > 0) Modifier.padding(tvSafeAreaDp.dp) else Modifier)
        ) {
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
            val bufText = if (position.value.bufferedAheadSec > 0.1) String.format(Locale.US, "buf: %.1fs", position.value.bufferedAheadSec) else ""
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
            exit = fadeOut(tween(if (pauseStage != PauseStage.Hud) 900 else 200)), // calm 900 ms fade into the pure frame
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top shaped vignette (<=40% over 140 dp, nothing at frame centre)
                Box(Modifier.fillMaxSize().pausedTopVignette())

                // Top-left Title + Monochrome Badges
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(
                            start = if (isCompactWidth) 16.dp else 52.dp,
                            top = if (isCompactWidth) 16.dp else 40.dp,
                            end = if (isCompactWidth) 96.dp else 240.dp
                        )
                ) {
                    Text(
                        text = state.title,
                        color = Color.White,
                        fontSize = if (isCompactWidth) 20.sp else 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(if (isCompactWidth) 6.dp else 10.dp))
                    val hudContext = LocalContext.current
                    val fpsBadge = formatFrameRateBadge(state.videoFrameRate, TvProfile.current(hudContext).currentRefreshHz)
                    val surroundBadge = when {
                        state.audioBadge.contains("ATMOS", ignoreCase = true) -> "Dolby Atmos"
                        state.audioBadge.contains("5.1") || state.audioBadge.contains("7.1") ||
                            state.audioBadge.equals("TRUEHD", ignoreCase = true) ||
                            state.audioBadge.equals("DD+", ignoreCase = true) ||
                            state.audioBadge.equals("DTS", ignoreCase = true) -> "Surround"
                        else -> ""
                    }
                    val speedBadge = if (abs(state.playbackSpeed - 1.0) > 0.01) "${state.playbackSpeed}x" else ""
                    val sleepBadge = when (sleepTimerMode) {
                        SleepTimerMode.OFF -> ""
                        SleepTimerMode.END_OF_EPISODE -> "🌙 End of Ep"
                        else -> {
                            val remMs = sleepTimerRemainingMs ?: sleepTimerMode.durationMs ?: 0L
                            val mins = ((remMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                            "🌙 ${mins}m"
                        }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 6.dp else 8.dp)
                    ) {
                        listOf(
                            state.resolutionBadge,
                            state.hdrBadge,
                            surroundBadge,
                            fpsBadge,
                            speedBadge,
                            sleepBadge
                        )
                            .filter { it.isNotBlank() }
                            .forEach { badge ->
                                HudQualityLabel(text = badge)
                            }
                    }
                }

                // Bottom-left radial + 120 dp bottom band (replaces the flat 250 dp band)
                Box(Modifier.fillMaxSize().pausedBottomVignette())

                // Bottom Timeline + Glass Pills
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isCompactWidth) 16.dp else 52.dp,
                            vertical = if (isCompactWidth) 20.dp else 38.dp
                        )
                ) {
                    // Progress Timeline (shows live scrubPreviewSec while accelerating!)
                    val displayPos = scrubPreviewSec ?: positionSec()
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
                                fontSize = if (isCompactWidth) 12.sp else 14.sp,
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
                                fontSize = if (isCompactWidth) 12.sp else 14.sp,
                                fontFamily = FontFamily.Monospace,
                                fontFeatureSettings = "tnum"
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val bufferedAheadSec = position.value.bufferedAheadSec
                    val bufferedProgress = if (state.durationSec > 0.0 && bufferedAheadSec > 0.0) {
                        ((positionSec() + bufferedAheadSec) / state.durationSec).toFloat().coerceIn(0f, 1f)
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
                    val pillRowScrollState = rememberScrollState()
                    val currentPills = visiblePills()
                    LaunchedEffect(focusedPill, hudVisible, currentPills, pillRowScrollState.maxValue) {
                        if (!hudVisible) return@LaunchedEffect
                        val maxScroll = pillRowScrollState.maxValue
                        if (maxScroll <= 0 || currentPills.size <= 1) return@LaunchedEffect
                        val idx = currentPills.indexOf(focusedPill)
                        if (idx < 0) return@LaunchedEffect
                        val targetScroll = ((maxScroll.toFloat() * idx) / currentPills.lastIndex)
                            .roundToInt()
                            .coerceIn(0, maxScroll)
                        pillRowScrollState.animateScrollTo(targetScroll)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(pillRowScrollState),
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
                        if (familySkipPillVisible) {
                            GlassControlPill(
                                icon = Icons.Rounded.FastForward,
                                label = "Family Skip",
                                accent = accent,
                                focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.FAMILY_SKIP,
                                onClick = { triggerFamilyPanicSkip() }
                            )
                        }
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
                            label = "Subtitles",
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
                                label = "Versions",
                                accent = accent,
                                focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPill == HudPill.SOURCES,
                                onClick = { openSourcesSheet() }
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
                                    triggerTouchHaptic(HapticFeedbackType.LongPress)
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
            visible = state.isPaused && !hudVisible && activeSheet == ActiveSheet.NONE && castMembers.isNotEmpty() &&
                pauseStage == PauseStage.Hud, // pure frame shows the plain-text cast line instead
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

        if (stillWatchingShown) {
            // No input for a minute: stop streaming for nobody (playback already ended)
            LaunchedEffect(stillWatchingKeep) { delay(STILL_WATCHING_TIMEOUT_MS); onExit() }
            StillWatchingCard(
                showTitle = stillWatchingTitle,
                keepFocused = stillWatchingKeep,
                accent = accent,
                onKeepWatching = { onUserInteraction?.invoke(); upNextTriggered = true; stillWatchingShown = false; effectivePlayNext?.invoke() },
                onStop = onExit,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Floating "Tap-to-Sync Subtitles" Card
        TapToSyncSubtitlesModal(
            tapSyncCue = tapSyncCue,
            activeSheet = activeSheet,
            isCompactWidth = isCompactWidth,
            accent = accent,
            tapSyncFocusConfirm = tapSyncFocusConfirm,
            onConfirmSync = { applyTapSync(it) },
            onCancel = { tapSyncCue = null }
        )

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

        // Touchscreen tap-outside scrim to dismiss any open sheet cleanly
        if (isTouchscreenDevice && activeSheet != ActiveSheet.NONE) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        audioTapSyncStage = AudioTapSyncStage.IDLE
                        activeSheet = ActiveSheet.NONE
                        bumpHud()
                    }
            )
        }

        // Minimal Glass Floating Sheet (Subtitles / Audio / Sources / Chapters / Cast / Settings / Languages)
        PlayerActiveSheetHost(
            activeSheet = activeSheet,
            isCompactWidth = isCompactWidth,
            accent = accent,
            state = state,
            sheetFocusIndex = sheetFocusIndex,
            onSetSheetFocusIndex = { sheetFocusIndex = it },
            onSetActiveSheet = { activeSheet = it },
            onBumpHud = { bumpHud() },
            onShowToast = { msg ->
                seekToast = msg
                seekToastNonce++
            },
            hasOnlineSubSearch = hasOnlineSubSearch,
            subSearchRowIdx = subSearchRowIdx,
            subTimingRowIdx = subTimingRowIdx,
            subTapSyncRowIdx = subTapSyncRowIdx,
            subAiTranslateRowIdx = subAiTranslateRowIdx,
            onlineSubLangIndex = onlineSubLangIndex,
            aiTranslateLangIndex = aiTranslateLangIndex,
            onSetAiTranslateLangIndex = { aiTranslateLangIndex = it },
            isTranslatingSubtitles = isTranslatingSubtitles,
            onClearLocalTempSub = { localTempSubActive = false },
            onSelectSubtitle = onSelectSubtitle,
            onTriggerOnlineSubSearch = { triggerOnlineSubSearch(it) },
            onResetSubDelay = { setSubDelayExact(0.0) },
            onRequestNextSrtCue = onRequestNextSrtCue,
            onStartTapToSync = { startTapToSync() },
            onTranslateSubtitles = onTranslateSubtitles,
            onTriggerAiTranslate = { code, label -> triggerAiTranslate(code, label) },
            onlineSubtitles = onlineSubtitles,
            isSearchingOnlineSubtitles = isSearchingOnlineSubtitles,
            onCycleOnlineSubLang = { cycleOnlineSubLang(it) },
            onSelectOnlineSubtitle = onSelectOnlineSubtitle,
            onAddAndSelectExternalSubtitle = onAddAndSelectExternalSubtitle,
            audioOutputBadge = audioOutputBadge,
            audioSheetRows = audioSheetRows,
            audioTapSyncStage = audioTapSyncStage,
            audioTapConfirmMsg = audioTapConfirmMsg,
            audioPresetIndex = audioPresetIndex,
            externalAudioCandidates = externalAudioCandidates,
            activeExternalAudioLabel = activeExternalAudioLabel,
            externalAudioExpanded = externalAudioExpanded,
            onToggleExternalAudioExpanded = { externalAudioExpanded = !externalAudioExpanded },
            isMergingExternalAudio = isMergingExternalAudio,
            onSelectAudio = onSelectAudio,
            onClearExternalAudio = onClearExternalAudio,
            onHandleAudioTapSyncClick = { handleAudioTapSyncClick() },
            onApplyAudioPreset = { applyAudioPreset(it) },
            onAdjustAudioDelay = onAdjustAudioDelay,
            onApplyAudioDelayMs = { applyAudioDelayMs(it) },
            onSelectExternalAudioId = onSelectExternalAudioId,
            availableSources = availableSources,
            activeSourceId = activeSourceId,
            positionMs = { positionMs() },
            onSwitchSource = onSwitchSource,
            resolvedChapters = resolvedChapters,
            aiChapters = aiChapters,
            currentChapterIdx = currentChapterIdx,
            isGeneratingAiChapters = isGeneratingAiChapters,
            onGenerateAiChapters = onGenerateAiChapters,
            onSeekAbsolute = { seekAbsoluteWithTracking(it) },
            castMembers = castMembers,
            sleepTimerMode = sleepTimerMode,
            sleepTimerRemainingMs = sleepTimerRemainingMs,
            onSetSleepTimer = onSetSleepTimer,
            onCycleSetting = onCycleSetting,
            onSubDelayChanged = onSubDelayChanged,
            onToggleLanguage = onToggleLanguage,
            isTouchscreen = isTouchscreenDevice,
            onDismissSheet = {
                audioTapSyncStage = AudioTapSyncStage.IDLE
                activeSheet = ActiveSheet.NONE
                bumpHud()
            },
            onAdjustSubDelay = { delta -> setSubDelayExact(state.subDelaySec + delta) }
        )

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
                        triggerTouchHaptic(HapticFeedbackType.LongPress)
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
}

/**
 * Soft-HDR subtitle renderer for Media3 cues. Sizes mirror mpv's sub-font-size (scaled px at 720 lines,
 * so px * 0.75 = sp on a 540 dp tall TV canvas). A dark stroke plus a soft shadow keeps text legible on
 * bright HDR highlights without the white-box look of Media3's default SubtitleView.
 */
@Composable
private fun BoxScope.ComposeSubtitles(
    state: PlayerUiState,
    liftForHud: Boolean,
    isCompactWidth: Boolean = false
) {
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
    val horizontalPad = if (isCompactWidth) 20.dp else 96.dp
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = horizontalPad, end = horizontalPad, bottom = bottomPad),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = base.copy(color = Color(0xDD000000), drawStyle = Stroke(width = 5f, join = StrokeJoin.Round))
        )
        Text(
            text = text,
            style = base.copy(color = color, shadow = Shadow(Color.Black.copy(alpha = 0.85f), Offset(0f, 2f), blurRadius = 8f))
        )
    }
}

@Composable
internal fun GlassBadge(text: String) {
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

/** Quiet text-only HUD quality label (no fill, no border); soft shadow keeps it legible over video. */
@Composable
private fun HudQualityLabel(text: String) {
    Text(
        text = text,
        color = Color.White.copy(alpha = 0.72f),
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.6.sp,
        style = TextStyle(shadow = Shadow(Color(0x99000000), Offset(0f, 1f), 4f))
    )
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

internal fun formatTime(seconds: Double): String {
    val total = abs(seconds).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

private val EndsAt12h = DateTimeFormatter.ofPattern("h:mm a")
private val EndsAt24h = DateTimeFormatter.ofPattern("HH:mm")

internal fun formatEndsAt(remainingSec: Double, use24h: Boolean, now: LocalTime = LocalTime.now()): String =
    now.plusSeconds(remainingSec.toLong()).format(if (use24h) EndsAt24h else EndsAt12h)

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
