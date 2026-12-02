package com.glassplayer.tv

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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

enum class ActiveSheet { NONE, SUBTITLES, AUDIO, CHAPTERS, SETTINGS, LANGUAGES }

private val GlassFill = Color(0xB8111318)
private val GlassFillFocused = Color(0xE61F232C)
private val GlassBorder = Color(0x38FFFFFF)
private val GlassBorderFocused = Color(0xF5FFFFFF)

/** Neutral luminous accent used until the first video sample arrives. */
val DefaultMoodAccent = Color(0xFFDDE3EE)

private val SkippableChapter = Regex("(?i)\\b(intro|opening|recap|credits|ending|outro)\\b")
private val CreditsChapter = Regex("(?i)\\b(credits|ending|outro)\\b")
private const val SKIP_PILL_MS = 10_000L
private const val EXIT_GUARD_MS = 2_200L
private const val SCRUB_END_GUARD_SEC = 3.0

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
    moodAccent: Color = DefaultMoodAccent,
    engineToast: String? = null,
    onChromeVisibilityChanged: (Boolean) -> Unit = {}
) {
    var hudVisible by remember { mutableStateOf(true) }
    var activeSheet by remember { mutableStateOf(ActiveSheet.NONE) }
    var focusedPillIndex by remember { mutableIntStateOf(0) } // 0=Play, 1=Subs, 2=Audio, 3=Settings
    var focusOnTimeline by remember { mutableStateOf(false) }
    var sheetFocusIndex by remember { mutableIntStateOf(0) }
    var exitArmed by remember { mutableStateOf(false) }
    var exitArmNonce by remember { mutableIntStateOf(0) }
    var skipPillChapter by remember { mutableStateOf<Int?>(null) }
    var seekToast by remember { mutableStateOf<String?>(null) }
    var seekToastNonce by remember { mutableIntStateOf(0) }
    var scrubPreviewSec by remember { mutableStateOf<Double?>(null) }
    var scrubBaseSec by remember { mutableDoubleStateOf(0.0) }
    var scrubStreak by remember { mutableIntStateOf(0) }
    var scrubDir by remember { mutableIntStateOf(0) }
    var scrubCommitNonce by remember { mutableIntStateOf(0) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    val accent by animateColorAsState(moodAccent, animationSpec = tween(900), label = "moodAccent")
    val chromeVisible = hudVisible || activeSheet != ActiveSheet.NONE
    LaunchedEffect(chromeVisible) { onChromeVisibilityChanged(chromeVisible) }

    // Close sheet -> hide HUD -> "Press Back again" guard -> exit player
    fun handleBack() {
        when {
            activeSheet == ActiveSheet.LANGUAGES -> {
                // Back from the language picker returns to Settings, focused on its Language Filter row
                activeSheet = ActiveSheet.SETTINGS
                sheetFocusIndex = state.supportedSettings.indexOf(PlayerSetting.LANGUAGE_FILTER).coerceAtLeast(0)
                interactionNonce++
            }
            activeSheet != ActiveSheet.NONE -> {
                activeSheet = ActiveSheet.NONE
                hudVisible = true
                interactionNonce++
            }
            hudVisible -> hudVisible = false
            exitArmed -> onExit()
            else -> {
                exitArmed = true
                exitArmNonce++
            }
        }
    }
    BackHandler(enabled = true) { handleBack() }

    LaunchedEffect(exitArmNonce) {
        if (exitArmNonce > 0) {
            delay(EXIT_GUARD_MS)
            exitArmed = false
        }
    }

    // Smart Skip Intro / Credits: current chapter matches and a next chapter exists
    val currentChapterIdx = state.chapters.indexOfLast { state.positionSec >= it.timeSec }
    val currentChapter = state.chapters.getOrNull(currentChapterIdx)
    val nextChapter = state.chapters.getOrNull(currentChapterIdx + 1)
    val skipEligible = currentChapter != null && nextChapter != null &&
        SkippableChapter.containsMatchIn(currentChapter.title)
    LaunchedEffect(currentChapterIdx, skipEligible) {
        if (skipEligible) {
            skipPillChapter = currentChapterIdx
            delay(SKIP_PILL_MS)
        }
        skipPillChapter = null
    }
    val skipPillActive = skipEligible && skipPillChapter == currentChapterIdx
    val skipLabel = if (currentChapter != null && CreditsChapter.containsMatchIn(currentChapter.title)) {
        "Skip Credits"
    } else "Skip Intro"

    // Auto-hide HUD after 4.5s while playing and no sheet open
    LaunchedEffect(hudVisible, state.isPaused, activeSheet, interactionNonce, scrubPreviewSec) {
        if (hudVisible && !state.isPaused && activeSheet == ActiveSheet.NONE && scrubPreviewSec == null) {
            delay(4500)
            hudVisible = false
        }
    }

    val latestPositionSec by rememberUpdatedState(state.positionSec)

    // Commit exponential scrub 380ms after the user stops pressing/holding Left/Right
    LaunchedEffect(scrubCommitNonce) {
        if (scrubCommitNonce > 0) {
            delay(380)
            val target = scrubPreviewSec
            if (target != null) {
                scrubStreak = 0
                scrubDir = 0
                onSeekAbsolute(target)
                // Keep preview locked until mpv's time-pos catches up (eliminates split-second snap-back on 100GB Remuxes)
                val waitStart = System.currentTimeMillis()
                while (scrubPreviewSec == target && System.currentTimeMillis() - waitStart < 5000L) {
                    if (abs(latestPositionSec - target) < 4.0) break
                    delay(50)
                }
                if (scrubPreviewSec == target) {
                    scrubPreviewSec = null
                }
            }
        }
    }

    // Always clear quick-seek toast 850ms after the most recent seek press
    LaunchedEffect(seekToastNonce) {
        if (seekToastNonce > 0) {
            delay(850)
            seekToast = null
        }
    }

    fun formatDelta(deltaSec: Double): String {
        val sign = if (deltaSec >= 0) "+" else "-"
        val total = abs(deltaSec).toLong()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return when {
            h > 0 -> String.format("%s%dh %02dm", sign, h, m)
            m > 0 -> String.format("%s%dm %02ds", sign, m, s)
            else -> String.format("%s%ds", sign, s)
        }
    }

    fun stepExponentialScrub(dir: Int) {
        if (state.durationSec <= 0.0) {
            val delta = dir * 10.0
            onSeekRelative(delta)
            seekToast = formatDelta(delta)
            seekToastNonce++
            return
        }
        val nextStreak = if (scrubPreviewSec != null && scrubDir == dir) scrubStreak + 1 else 1
        if (scrubPreviewSec == null) {
            scrubBaseSec = state.positionSec
        }
        scrubStreak = nextStreak
        scrubDir = dir

        val stepSec = when {
            nextStreak <= 2 -> 10.0
            nextStreak <= 4 -> 30.0
            nextStreak <= 7 -> 60.0
            nextStreak <= 10 -> 120.0
            else -> 300.0
        }
        val current = scrubPreviewSec ?: state.positionSec
        // Stop just short of the end: an over-eager hold must not finish the film and report it watched
        val target = (current + dir * stepSec).coerceIn(0.0, (state.durationSec - SCRUB_END_GUARD_SEC).coerceAtLeast(0.0))
        scrubPreviewSec = target
        seekToast = null
        scrubCommitNonce++
        hudVisible = true
        focusOnTimeline = true
        interactionNonce++
    }

    val context = LocalContext.current
    val use24h = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }

    fun bumpHud() {
        hudVisible = true
        interactionNonce++
    }

    fun openTrackSheet(sheet: ActiveSheet) {
        sheetFocusIndex = if (sheet == ActiveSheet.SUBTITLES) {
            state.subtitleTracks.indexOfFirst { it.selected } + 1
        } else state.audioTracks.indexOfFirst { it.selected }.coerceAtLeast(0)
        activeSheet = sheet
        bumpHud()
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
                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

                when (keyEvent.key) {
                    Key.MediaPlay, Key.MediaPause -> {
                        onSetPaused(keyEvent.key == Key.MediaPause)
                        bumpHud()
                        true
                    }
                    Key.MediaFastForward, Key.MediaRewind -> {
                        onSeekRelative(if (keyEvent.key == Key.MediaFastForward) 10.0 else -10.0)
                        bumpHud()
                        true
                    }
                    Key.MediaNext, Key.MediaPrevious -> {
                        val index = if (keyEvent.key == Key.MediaNext) currentChapterIdx + 1 else currentChapterIdx - 1
                        state.chapters.getOrNull(index)?.let { onSeekAbsolute(it.timeSec) }
                        bumpHud()
                        true
                    }
                    Key.Captions -> {
                        openTrackSheet(ActiveSheet.SUBTITLES)
                        true
                    }
                    Key.MediaPlayPause, Key.Spacebar -> {
                        onTogglePlayPause()
                        bumpHud()
                        true
                    }
                    Key.Back, Key.Escape -> {
                        // Ignore auto-repeat so holding Back can't blow through the exit guard
                        if (keyEvent.nativeKeyEvent.repeatCount == 0) handleBack()
                        true
                    }
                    Key.DirectionLeft -> {
                        when {
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SUB_DELAY -> {
                                onAdjustSubDelay(-0.1)
                                true
                            }
                            activeSheet != ActiveSheet.NONE -> true
                            !hudVisible || focusOnTimeline -> {
                                stepExponentialScrub(-1)
                                true
                            }
                            else -> {
                                focusedPillIndex = (focusedPillIndex - 1).coerceAtLeast(0)
                                bumpHud()
                                true
                            }
                        }
                    }
                    Key.DirectionRight -> {
                        when {
                            activeSheet == ActiveSheet.SETTINGS && focusedSetting() == PlayerSetting.SUB_DELAY -> {
                                onAdjustSubDelay(0.1)
                                true
                            }
                            activeSheet != ActiveSheet.NONE -> true
                            !hudVisible || focusOnTimeline -> {
                                stepExponentialScrub(1)
                                true
                            }
                            else -> {
                                val maxPill = if (state.chapters.isNotEmpty()) 4 else 3
                                focusedPillIndex = (focusedPillIndex + 1).coerceAtMost(maxPill)
                                bumpHud()
                                true
                            }
                        }
                    }
                    Key.DirectionUp -> {
                        when {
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
                            activeSheet != ActiveSheet.NONE -> {
                                val maxIdx = when (activeSheet) {
                                    ActiveSheet.SUBTITLES -> state.subtitleTracks.size // +1 for Off
                                    ActiveSheet.AUDIO -> (state.audioTracks.size - 1).coerceAtLeast(0)
                                    ActiveSheet.CHAPTERS -> (state.chapters.size - 1).coerceAtLeast(0)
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
                        when {
                            activeSheet == ActiveSheet.SUBTITLES -> {
                                if (sheetFocusIndex == 0) {
                                    onSelectSubtitle(null)
                                } else {
                                    state.subtitleTracks.getOrNull(sheetFocusIndex - 1)?.let {
                                        onSelectSubtitle(it.id)
                                    }
                                }
                                activeSheet = ActiveSheet.NONE
                                bumpHud()
                                true
                            }
                            activeSheet == ActiveSheet.AUDIO -> {
                                state.audioTracks.getOrNull(sheetFocusIndex)?.let {
                                    onSelectAudio(it.id)
                                }
                                activeSheet = ActiveSheet.NONE
                                bumpHud()
                                true
                            }
                            activeSheet == ActiveSheet.CHAPTERS -> {
                                state.chapters.getOrNull(sheetFocusIndex)?.let {
                                    onSeekAbsolute(it.timeSec)
                                }
                                activeSheet = ActiveSheet.NONE
                                bumpHud()
                                true
                            }
                            activeSheet == ActiveSheet.SETTINGS -> {
                                val setting = focusedSetting()
                                if (setting == PlayerSetting.LANGUAGE_FILTER) {
                                    sheetFocusIndex = 0
                                    activeSheet = ActiveSheet.LANGUAGES
                                } else {
                                    setting?.let(onCycleSetting)
                                }
                                true
                            }
                            activeSheet == ActiveSheet.LANGUAGES -> {
                                // Stay open so several languages can be toggled in a row
                                onToggleLanguage(LANGUAGE_OPTIONS.getOrNull(sheetFocusIndex - 1)?.code)
                                true
                            }
                            !hudVisible && skipPillActive -> {
                                onSeekAbsolute(nextChapter.timeSec)
                                skipPillChapter = null
                                true
                            }
                            !hudVisible -> {
                                onTogglePlayPause()
                                focusOnTimeline = false
                                focusedPillIndex = 0
                                bumpHud()
                                true
                            }
                            focusOnTimeline -> {
                                onTogglePlayPause()
                                bumpHud()
                                true
                            }
                            else -> {
                                val hasChapters = state.chapters.isNotEmpty()
                                when (focusedPillIndex) {
                                    0 -> onTogglePlayPause()
                                    1 -> {
                                        openTrackSheet(ActiveSheet.SUBTITLES)
                                    }
                                    2 -> {
                                        openTrackSheet(ActiveSheet.AUDIO)
                                    }
                                    3 -> {
                                        sheetFocusIndex = if (hasChapters) currentChapterIdx.coerceAtLeast(0) else 0
                                        activeSheet = if (hasChapters) ActiveSheet.CHAPTERS else ActiveSheet.SETTINGS
                                    }
                                    4 -> {
                                        sheetFocusIndex = 0
                                        activeSheet = ActiveSheet.SETTINGS
                                    }
                                }
                                bumpHud()
                                true
                            }
                        }
                    }
                    else -> false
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
            val fpsText = if (state.fps > 0.1) String.format("%.3f fps", state.fps) else ""
            val brText = if (state.bitrateMbps > 0.1) String.format("%.1f Mbps", state.bitrateMbps) else ""
            val dropsText = "drops: ${state.droppedFrames}"
            val res = if (state.videoWidth > 0) "${state.videoWidth}x${state.videoHeight}" else state.resolutionBadge
            val decoder = state.decoderName.ifBlank { state.hwdecMode }
            val summary = listOf(res, state.videoCodec, state.hdrBadge, brText, fpsText, dropsText, "${state.engineName}:$decoder")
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
            visible = hudVisible,
            enter = fadeIn(),
            exit = fadeOut(),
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(state.resolutionBadge, state.hdrBadge, state.audioBadge, state.engineName)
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
                            val chapter = state.chapters.lastOrNull { it.timeSec <= preview }?.title
                            val shape = RoundedCornerShape(12.dp)
                            Column(
                                Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset(x = left).width(width)
                                    .background(GlassFill, shape).border(1.dp, GlassBorder, shape)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(formatTime(preview), color = Color.White, fontSize = 16.sp,
                                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                                Text(formatDelta(preview - scrubBaseSec), color = Color.White.copy(alpha = 0.72f),
                                    fontSize = 12.sp)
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
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        val remainingSec = (state.durationSec - displayPos).coerceAtLeast(0.0)
                        Text(
                            text = if (state.durationSec > 0) {
                                "-${formatTime(remainingSec)} · Ends ${formatEndsAt(remainingSec / state.playbackSpeed.coerceAtLeast(0.1), use24h)}"
                            } else "--:--",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 14.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.fillMaxWidth().height(16.dp)) {
                            val cy = size.height / 2f
                            val trackH = if (focusOnTimeline) 6.dp.toPx() else 4.dp.toPx()

                            // Background frosted track
                            drawLine(
                                color = Color.White.copy(alpha = 0.24f),
                                start = Offset(0f, cy),
                                end = Offset(size.width, cy),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round
                            )

                            // Chapter ticks
                            if (state.durationSec > 0.0) {
                                state.chapterPositions.forEach { chap ->
                                    val x = ((chap / state.durationSec).toFloat().coerceIn(0f, 1f)) * size.width
                                    drawLine(
                                        color = Color.White.copy(alpha = 0.45f),
                                        start = Offset(x, cy - 5.dp.toPx()),
                                        end = Offset(x, cy + 5.dp.toPx()),
                                        strokeWidth = 1.5.dp.toPx()
                                    )
                                }
                            }

                            // Active white progress
                            val activeX = size.width * progress
                            drawLine(
                                color = Color.White,
                                start = Offset(0f, cy),
                                end = Offset(activeX, cy),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round
                            )

                            // Soft halo + crisp white scrub dot
                            val dotRadius = if (focusOnTimeline) 8.dp.toPx() else 5.5.dp.toPx()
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
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassControlPill(
                            icon = if (state.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            label = if (state.isPaused) "Play" else "Pause",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPillIndex == 0,
                            onClick = { onTogglePlayPause(); bumpHud() }
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        GlassControlPill(
                            icon = Icons.Rounded.Subtitles,
                            label = "Subtitles",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPillIndex == 1,
                            onClick = { openTrackSheet(ActiveSheet.SUBTITLES) }
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        GlassControlPill(
                            icon = Icons.Rounded.GraphicEq,
                            label = "Audio",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPillIndex == 2,
                            onClick = { openTrackSheet(ActiveSheet.AUDIO) }
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        if (state.chapters.isNotEmpty()) {
                            GlassControlPill(
                                icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                                label = "Chapters",
                                accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPillIndex == 3,
                                onClick = { sheetFocusIndex = currentChapterIdx.coerceAtLeast(0); activeSheet = ActiveSheet.CHAPTERS; bumpHud() }
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                        }
                        GlassControlPill(
                            icon = Icons.Rounded.Tune,
                            label = "Settings",
                            accent = accent,
                            focused = !focusOnTimeline && activeSheet == ActiveSheet.NONE && focusedPillIndex == (if (state.chapters.isNotEmpty()) 4 else 3),
                            onClick = { sheetFocusIndex = 0; activeSheet = ActiveSheet.SETTINGS; bumpHud() }
                        )
                    }
                }
            }
        }

        // Smart Skip Intro / Credits pill (bottom-right, floats above the timeline)
        AnimatedVisibility(
            visible = skipPillActive && activeSheet == ActiveSheet.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 52.dp, bottom = if (hudVisible) 176.dp else 140.dp) // clears the subtitle zone
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(GlassFillFocused)
                    .border(1.5.dp, accent.copy(alpha = 0.85f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.SkipNext, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                Text(skipLabel, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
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

        // Minimal Glass Floating Sheet (Subtitles / Audio / Chapters / Settings)
        AnimatedVisibility(
            visible = activeSheet != ActiveSheet.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 52.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(380.dp)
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
                                item {
                                    val noneSelected = state.subtitleTracks.none { it.selected }
                                    GlassSheetRow(
                                        title = "Off",
                                        subtitle = "Disable subtitles",
                                        selected = noneSelected,
                                        focused = sheetFocusIndex == 0
                                    )
                                }
                                itemsIndexed(state.subtitleTracks) { idx, track ->
                                    GlassSheetRow(
                                        title = track.title.ifBlank { track.lang.uppercase().ifBlank { "Track ${track.id}" } },
                                        subtitle = listOf(track.lang.uppercase(), track.codec.uppercase()).filter { it.isNotBlank() }.joinToString(" · "),
                                        badges = buildList {
                                            if (track.forced) add("FORCED")
                                            if (track.sdh) add("SDH")
                                            if (track.external) add("EXT")
                                        },
                                        selected = track.selected,
                                        focused = sheetFocusIndex == idx + 1
                                    )
                                }
                            }
                        }
                    }
                    ActiveSheet.AUDIO -> {
                        Column {
                            Text("Audio Tracks", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            if (state.audioTracks.isEmpty()) {
                                Text("No audio tracks detected", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
                            } else {
                                GlassSheetList(focusIndex = sheetFocusIndex) {
                                    itemsIndexed(state.audioTracks) { idx, track ->
                                        val chLabel = when (track.channels) {
                                            8 -> "7.1"
                                            6 -> "5.1"
                                            2 -> "2.0"
                                            else -> ""
                                        }
                                        val langLabel = track.lang.uppercase()
                                        GlassSheetRow(
                                            title = track.title.ifBlank { langLabel.ifBlank { "Audio ${track.id}" } },
                                            subtitle = listOf(langLabel, track.codec.uppercase(), chLabel).filter { it.isNotBlank() }.joinToString(" · "),
                                            selected = track.selected,
                                            focused = sheetFocusIndex == idx
                                        )
                                    }
                                }
                            }
                        }
                    }
                    ActiveSheet.CHAPTERS -> {
                        Column {
                            Text("Chapters", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                itemsIndexed(state.chapters) { idx, chap ->
                                    GlassSheetRow(
                                        title = chap.title,
                                        subtitle = formatTime(chap.timeSec),
                                        selected = idx == currentChapterIdx,
                                        focused = sheetFocusIndex == idx
                                    )
                                }
                            }
                        }
                    }
                    ActiveSheet.SETTINGS -> {
                        Column {
                            Text("Player Settings", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                itemsIndexed(state.supportedSettings) { idx, setting ->
                                    val (value, on) = when (setting) {
                                        PlayerSetting.ENGINE -> engineLabel(state.engineName) to false
                                        PlayerSetting.LANGUAGE_FILTER -> formatLanguageFilter(state.preferredLanguages) to false
                                        PlayerSetting.SUB_SIZE -> state.subSize to false
                                        PlayerSetting.SUB_BRIGHTNESS -> state.subBrightness to false
                                        PlayerSetting.SUB_DELAY -> String.format("%+.1fs", state.subDelaySec) to false
                                        PlayerSetting.SPEED -> "${state.playbackSpeed}x" to false
                                        PlayerSetting.ASPECT -> state.aspectMode to false
                                        PlayerSetting.HWDEC -> state.hwdecMode to false
                                        PlayerSetting.AUDIO_PASSTHROUGH ->
                                            (if (state.audioPassthrough) "On" else "Off") to state.audioPassthrough
                                        PlayerSetting.DIALOGUE_BOOST -> when {
                                            state.audioPassthrough -> "Off (Passthrough)" to false
                                            state.dialogueBoost -> "On" to true
                                            else -> "Off" to false
                                        }
                                        PlayerSetting.STATS -> (if (state.showStats) "On" else "Off") to state.showStats
                                    }
                                    GlassSheetRow(setting.label, value, on, sheetFocusIndex == idx)
                                }
                            }
                        }
                    }
                    ActiveSheet.LANGUAGES -> {
                        Column {
                            Text("Language Filter", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(modifier = Modifier.height(14.dp))
                            GlassSheetList(focusIndex = sheetFocusIndex) {
                                item {
                                    GlassSheetRow(
                                        title = "All Languages",
                                        subtitle = "Show every audio & subtitle track",
                                        selected = state.preferredLanguages.isEmpty(),
                                        focused = sheetFocusIndex == 0
                                    )
                                }
                                itemsIndexed(LANGUAGE_OPTIONS) { idx, option ->
                                    GlassSheetRow(
                                        title = option.label,
                                        subtitle = option.code.uppercase(),
                                        selected = option.code in state.preferredLanguages,
                                        focused = sheetFocusIndex == idx + 1
                                    )
                                }
                            }
                        }
                    }
                    ActiveSheet.NONE -> {}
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
private fun BoxScope.ComposeSubtitles(state: PlayerUiState, liftForHud: Boolean) {
    val bottomPad by androidx.compose.animation.core.animateDpAsState(
        if (liftForHud) 200.dp else 54.dp, animationSpec = tween(250), label = "subLift"
    )
    val color = Color(
        android.graphics.Color.parseColor(
            SUB_BRIGHTNESS.firstOrNull { it.first == state.subBrightness }?.second ?: SUB_BRIGHTNESS.first().second
        )
    )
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
                        .offset(x = originX + videoWidth * img.x, y = y.coerceAtLeast(0.dp))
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
        textAlign = TextAlign.Center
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
            .padding(horizontal = 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
private fun GlassSheetRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    focused: Boolean,
    badges: List<String> = emptyList()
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

private fun formatTime(seconds: Double): String {
    val total = abs(seconds).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}

private val EndsAt12h = DateTimeFormatter.ofPattern("h:mm a")
private val EndsAt24h = DateTimeFormatter.ofPattern("HH:mm")

private fun formatEndsAt(remainingSec: Double, use24h: Boolean): String =
    LocalTime.now().plusSeconds(remainingSec.toLong()).format(if (use24h) EndsAt24h else EndsAt12h)
