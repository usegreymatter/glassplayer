package com.glassplayer.tv

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import java.util.Locale
import kotlin.math.abs

internal enum class AudioTapSyncStage { IDLE, WAITING_FOR_LIPS, WAITING_FOR_SOUND }

internal val AUDIO_SYNC_PRESETS = listOf(
    "Bluetooth (-150ms)" to -150,
    "Soundbar (-80ms)" to -80
)

internal sealed interface AudioSheetRow {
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

internal sealed interface SettingsSheetRow {
    /** Non-mutating title row; the sheet opens focused here so a stray OK cannot change anything. */
    data object Header : SettingsSheetRow
    data object QuickFixEngine : SettingsSheetRow
    data object QuickFixVersion : SettingsSheetRow
    data object QuickFixAudioDelay : SettingsSheetRow
    data object Chapters : SettingsSheetRow
    data object Cast : SettingsSheetRow
    data class Setting(val setting: PlayerSetting) : SettingsSheetRow
}

internal val AI_TRANSLATE_LANGS = listOf(
    "ar" to "Arabic",
    "en" to "English",
    "es" to "Spanish",
    "fr" to "French"
)

internal val ONLINE_SUB_LANG_OPTIONS = listOf(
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

@Composable
internal fun BoxScope.TapToSyncSubtitlesModal(
    tapSyncCue: Pair<Double, String>?,
    activeSheet: ActiveSheet,
    isCompactWidth: Boolean,
    accent: Color,
    tapSyncFocusConfirm: Boolean,
    onConfirmSync: (Double) -> Unit,
    onCancel: () -> Unit
) {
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
            val modalShape = RoundedCornerShape(24.dp)
            val modalBorder = Brush.verticalGradient(
                listOf(
                    accent.copy(alpha = 0.70f),
                    Color.White.copy(alpha = 0.14f)
                )
            )
            Column(
                modifier = Modifier
                    .widthIn(max = 400.dp)
                    .fillMaxWidth(0.92f)
                    .shadow(
                        elevation = 24.dp,
                        shape = modalShape,
                        ambientColor = Color.Black.copy(alpha = 0.55f),
                        spotColor = Color.Black.copy(alpha = 0.65f)
                    )
                    .clip(modalShape)
                    .background(Color(0xE60D1119))
                    .border(1.5.dp, modalBorder, modalShape)
                    .padding(24.dp),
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
                            .clickable { onConfirmSync(cue.first) }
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
                            .clickable { onCancel() }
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
}

@Composable
internal fun BoxScope.PlayerActiveSheetHost(
    activeSheet: ActiveSheet,
    isCompactWidth: Boolean,
    accent: Color,
    state: PlayerUiState,
    sheetFocusIndex: Int,
    onSetSheetFocusIndex: (Int) -> Unit,
    onSetActiveSheet: (ActiveSheet) -> Unit,
    onBumpHud: () -> Unit,
    onShowToast: (String) -> Unit,
    // Subtitles sheet
    hasOnlineSubSearch: Boolean,
    subSearchRowIdx: Int,
    subTimingRowIdx: Int,
    subTapSyncRowIdx: Int,
    subAiTranslateRowIdx: Int,
    onlineSubLangIndex: Int,
    aiTranslateLangIndex: Int,
    onSetAiTranslateLangIndex: (Int) -> Unit,
    isTranslatingSubtitles: Boolean,
    onClearLocalTempSub: () -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onTriggerOnlineSubSearch: (String) -> Unit,
    onResetSubDelay: () -> Unit,
    onRequestNextSrtCue: ((Double) -> Pair<Double, String>?)?,
    onStartTapToSync: () -> Unit,
    onTranslateSubtitles: ((String, (String, String, String) -> Unit) -> Unit)?,
    onTriggerAiTranslate: (String, String) -> Unit,
    // Online subtitles sheet
    onlineSubtitles: List<OnlineSubtitleOption>,
    isSearchingOnlineSubtitles: Boolean,
    onCycleOnlineSubLang: (Int) -> Unit,
    onSelectOnlineSubtitle: ((OnlineSubtitleOption, (String, String, String?) -> Unit) -> Unit)?,
    onAddAndSelectExternalSubtitle: ((String, String, String?) -> Unit)?,
    // Audio & Sync sheet
    audioOutputBadge: String,
    audioSheetRows: List<AudioSheetRow>,
    audioTapSyncStage: AudioTapSyncStage,
    audioTapConfirmMsg: String?,
    audioPresetIndex: Int,
    externalAudioCandidates: List<Pair<String, String>>,
    activeExternalAudioLabel: String?,
    externalAudioExpanded: Boolean,
    onToggleExternalAudioExpanded: () -> Unit,
    isMergingExternalAudio: Boolean,
    onSelectAudio: (Int) -> Unit,
    onClearExternalAudio: (() -> Unit)?,
    onHandleAudioTapSyncClick: () -> Unit,
    onApplyAudioPreset: (Int) -> Unit,
    onAdjustAudioDelay: (Double) -> Unit,
    onApplyAudioDelayMs: (Int) -> Unit,
    onSelectExternalAudioId: ((String) -> Unit)?,
    // Sources sheet
    availableSources: List<SwitchableSource>,
    activeSourceId: String?,
    positionMs: () -> Long,
    onSwitchSource: ((SwitchableSource, Long) -> Unit)?,
    // Chapters sheet
    resolvedChapters: List<MediaChapter>,
    aiChapters: List<MediaChapter>,
    currentChapterIdx: Int,
    isGeneratingAiChapters: Boolean,
    onGenerateAiChapters: (() -> Unit)?,
    onSeekAbsolute: (Double) -> Unit,
    // Cast sheet
    castMembers: List<XRayCastMember>,
    // Settings & Languages sheets
    sleepTimerMode: SleepTimerMode,
    sleepTimerRemainingMs: Long?,
    onSetSleepTimer: ((SleepTimerMode) -> Unit)?,
    onCycleSetting: (PlayerSetting) -> Unit,
    onSubDelayChanged: ((Double) -> Unit)?,
    onToggleLanguage: (String?) -> Unit,
    isTouchscreen: Boolean = false,
    onDismissSheet: () -> Unit = {
        onSetActiveSheet(ActiveSheet.NONE)
        onBumpHud()
    },
    onAdjustSubDelay: ((Double) -> Unit)? = null
) {
    AnimatedVisibility(
        visible = activeSheet != ActiveSheet.NONE,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(if (isCompactWidth) Alignment.Center else Alignment.CenterEnd)
            .padding(
                start = if (isCompactWidth) 12.dp else 0.dp,
                end = if (isCompactWidth) 12.dp else 52.dp,
                // TV: keep the sheet above the bottom HUD buttons (Audio/Settings stay visible and reachable).
                top = if (isCompactWidth) 0.dp else 24.dp,
                bottom = if (isCompactWidth) 0.dp else 96.dp
            )
    ) {
        val sheetShape = RoundedCornerShape(24.dp)
        val sheetSpecularBorder = Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.24f),
                Color.White.copy(alpha = 0.06f)
            )
        )
        Box(
            modifier = Modifier
                .widthIn(max = 400.dp)
                .fillMaxWidth(0.92f)
                .heightIn(max = 480.dp)
                .shadow(
                    elevation = 24.dp,
                    shape = sheetShape,
                    ambientColor = Color.Black.copy(alpha = 0.55f),
                    spotColor = Color.Black.copy(alpha = 0.65f)
                )
                .clip(sheetShape)
                .background(Color(0xE60D1119))
                .border(1.dp, sheetSpecularBorder, sheetShape)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(24.dp)
        ) {
            val closeSheetAction: (() -> Unit)? = if (isTouchscreen) onDismissSheet else null
            when (activeSheet) {
                ActiveSheet.SUBTITLES -> SubtitlesSheetContent(
                    state = state,
                    sheetFocusIndex = sheetFocusIndex,
                    hasOnlineSubSearch = hasOnlineSubSearch,
                    subSearchRowIdx = subSearchRowIdx,
                    subTimingRowIdx = subTimingRowIdx,
                    subTapSyncRowIdx = subTapSyncRowIdx,
                    subAiTranslateRowIdx = subAiTranslateRowIdx,
                    onlineSubLangIndex = onlineSubLangIndex,
                    aiTranslateLangIndex = aiTranslateLangIndex,
                    isTranslatingSubtitles = isTranslatingSubtitles,
                    isTouchscreen = isTouchscreen,
                    onRequestNextSrtCueAvailable = onRequestNextSrtCue != null,
                    onTranslateSubtitlesAvailable = onTranslateSubtitles != null,
                    onSetSheetFocusIndex = onSetSheetFocusIndex,
                    onSetActiveSheet = onSetActiveSheet,
                    onSetAiTranslateLangIndex = onSetAiTranslateLangIndex,
                    onClearLocalTempSub = onClearLocalTempSub,
                    onSelectSubtitle = onSelectSubtitle,
                    onTriggerOnlineSubSearch = onTriggerOnlineSubSearch,
                    onAdjustSubDelay = onAdjustSubDelay,
                    onResetSubDelay = onResetSubDelay,
                    onStartTapToSync = onStartTapToSync,
                    onTriggerAiTranslate = onTriggerAiTranslate,
                    onShowToast = onShowToast,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.ONLINE_SUBTITLES -> OnlineSubtitlesSheetContent(
                    sheetFocusIndex = sheetFocusIndex,
                    onlineSubLangIndex = onlineSubLangIndex,
                    onlineSubtitles = onlineSubtitles,
                    isSearchingOnlineSubtitles = isSearchingOnlineSubtitles,
                    onCycleOnlineSubLang = onCycleOnlineSubLang,
                    onSelectOnlineSubtitle = onSelectOnlineSubtitle,
                    onAddAndSelectExternalSubtitle = onAddAndSelectExternalSubtitle,
                    onSetActiveSheet = onSetActiveSheet,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.AUDIO -> AudioSyncSheetContent(
                    state = state,
                    accent = accent,
                    sheetFocusIndex = sheetFocusIndex,
                    audioOutputBadge = audioOutputBadge,
                    audioSheetRows = audioSheetRows,
                    audioTapSyncStage = audioTapSyncStage,
                    audioTapConfirmMsg = audioTapConfirmMsg,
                    audioPresetIndex = audioPresetIndex,
                    externalAudioCandidates = externalAudioCandidates,
                    activeExternalAudioLabel = activeExternalAudioLabel,
                    externalAudioExpanded = externalAudioExpanded,
                    isMergingExternalAudio = isMergingExternalAudio,
                    onSetSheetFocusIndex = onSetSheetFocusIndex,
                    onSetActiveSheet = onSetActiveSheet,
                    onSelectAudio = onSelectAudio,
                    onClearExternalAudio = onClearExternalAudio,
                    onHandleAudioTapSyncClick = onHandleAudioTapSyncClick,
                    onApplyAudioPreset = onApplyAudioPreset,
                    onAdjustAudioDelay = onAdjustAudioDelay,
                    onApplyAudioDelayMs = onApplyAudioDelayMs,
                    onToggleExternalAudioExpanded = onToggleExternalAudioExpanded,
                    onSelectExternalAudioId = onSelectExternalAudioId,
                    onShowToast = onShowToast,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.SOURCES -> SourcesSheetContent(
                    sheetFocusIndex = sheetFocusIndex,
                    availableSources = availableSources,
                    activeSourceId = activeSourceId,
                    positionMs = positionMs,
                    onSwitchSource = onSwitchSource,
                    onSetActiveSheet = onSetActiveSheet,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.CHAPTERS -> ChaptersSheetContent(
                    state = state,
                    sheetFocusIndex = sheetFocusIndex,
                    resolvedChapters = resolvedChapters,
                    aiChapters = aiChapters,
                    currentChapterIdx = currentChapterIdx,
                    isGeneratingAiChapters = isGeneratingAiChapters,
                    onGenerateAiChapters = onGenerateAiChapters,
                    onSeekAbsolute = onSeekAbsolute,
                    onSetActiveSheet = onSetActiveSheet,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.CAST -> CastSheetContent(
                    sheetFocusIndex = sheetFocusIndex,
                    castMembers = castMembers,
                    onSetSheetFocusIndex = onSetSheetFocusIndex,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.SETTINGS -> PlayerSettingsSheetContent(
                    state = state,
                    accent = accent,
                    sheetFocusIndex = sheetFocusIndex,
                    availableSourcesCount = availableSources.size,
                    hasChapters = resolvedChapters.isNotEmpty() || onGenerateAiChapters != null,
                    chapterCount = resolvedChapters.size,
                    currentChapterIdx = currentChapterIdx,
                    castCount = castMembers.size,
                    sleepTimerMode = sleepTimerMode,
                    sleepTimerRemainingMs = sleepTimerRemainingMs,
                    onSetSheetFocusIndex = onSetSheetFocusIndex,
                    onSetActiveSheet = onSetActiveSheet,
                    onSetSleepTimer = onSetSleepTimer,
                    onCycleSetting = onCycleSetting,
                    onSubDelayChanged = onSubDelayChanged,
                    onShowToast = onShowToast,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.LANGUAGES -> LanguageFilterSheetContent(
                    state = state,
                    sheetFocusIndex = sheetFocusIndex,
                    onSetSheetFocusIndex = onSetSheetFocusIndex,
                    onToggleLanguage = onToggleLanguage,
                    onBumpHud = onBumpHud,
                    onCloseSheet = closeSheetAction
                )
                ActiveSheet.NONE -> {}
            }
        }
    }
}

@Composable
private fun SubtitlesSheetContent(
    state: PlayerUiState,
    sheetFocusIndex: Int,
    hasOnlineSubSearch: Boolean,
    subSearchRowIdx: Int,
    subTimingRowIdx: Int,
    subTapSyncRowIdx: Int,
    subAiTranslateRowIdx: Int,
    onlineSubLangIndex: Int,
    aiTranslateLangIndex: Int,
    isTranslatingSubtitles: Boolean,
    isTouchscreen: Boolean,
    onRequestNextSrtCueAvailable: Boolean,
    onTranslateSubtitlesAvailable: Boolean,
    onSetSheetFocusIndex: (Int) -> Unit,
    onSetActiveSheet: (ActiveSheet) -> Unit,
    onSetAiTranslateLangIndex: (Int) -> Unit,
    onClearLocalTempSub: () -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
    onTriggerOnlineSubSearch: (String) -> Unit,
    onAdjustSubDelay: ((Double) -> Unit)?,
    onResetSubDelay: () -> Unit,
    onStartTapToSync: () -> Unit,
    onTriggerAiTranslate: (String, String) -> Unit,
    onShowToast: (String) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    Column {
        GlassSheetHeader(
            title = "Subtitles",
            subtitle = "Pick a language, adjust timing, or search online",
            onClose = onCloseSheet
        )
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
                        onClearLocalTempSub()
                        onSelectSubtitle(null)
                        onSetActiveSheet(ActiveSheet.NONE)
                        onBumpHud()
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
                        onClearLocalTempSub()
                        onSelectSubtitle(track.id)
                        onSetActiveSheet(ActiveSheet.NONE)
                        onBumpHud()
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
                            onSetSheetFocusIndex(0)
                            onSetActiveSheet(ActiveSheet.ONLINE_SUBTITLES)
                            val (code, _) = ONLINE_SUB_LANG_OPTIONS[onlineSubLangIndex.coerceIn(0, ONLINE_SUB_LANG_OPTIONS.lastIndex)]
                            onTriggerOnlineSubSearch(code)
                            onBumpHud()
                        }
                    )
                }
            }
            item(key = "sub-timing") {
                val rowFocused = sheetFocusIndex == subTimingRowIdx
                val hasOffset = abs(state.subDelaySec) > 0.005
                val timingRowShape = RoundedCornerShape(14.dp)
                val timingRowBorder = if (rowFocused) {
                    Modifier.border(1.5.dp, Color.White, timingRowShape)
                } else {
                    Modifier.border(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
                        ),
                        shape = timingRowShape
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(timingRowShape)
                        .background(if (rowFocused) Color(0x38FFFFFF) else Color(0x12FFFFFF))
                        .then(timingRowBorder)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Subtitle Timing · ${formatSubDelay(state.subDelaySec)}",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = if (rowFocused) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                isTouchscreen -> "Tap to nudge subtitle sync"
                                hasOffset -> "◀ -0.25s   |   +0.25s ▶  ·  OK to reset"
                                else -> "◀ -0.25s   |   +0.25s ▶"
                            },
                            color = Color.White.copy(alpha = 0.62f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0x26FFFFFF))
                                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(999.dp))
                                .clickable {
                                    onSetSheetFocusIndex(subTimingRowIdx)
                                    onAdjustSubDelay?.invoke(-0.25)
                                    onBumpHud()
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "-0.25s",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (hasOffset) Color(0x33FFFFFF) else Color(0x18FFFFFF))
                                .border(
                                    width = 1.dp,
                                    color = if (hasOffset) Color(0x55FFFFFF) else Color(0x26FFFFFF),
                                    shape = RoundedCornerShape(999.dp)
                                )
                                .clickable(enabled = hasOffset) {
                                    onSetSheetFocusIndex(subTimingRowIdx)
                                    onResetSubDelay()
                                    onShowToast("Subtitle timing reset (0.0s)")
                                    onBumpHud()
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Reset",
                                color = if (hasOffset) Color.White else Color.White.copy(alpha = 0.45f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0x26FFFFFF))
                                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(999.dp))
                                .clickable {
                                    onSetSheetFocusIndex(subTimingRowIdx)
                                    onAdjustSubDelay?.invoke(+0.25)
                                    onBumpHud()
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "+0.25s",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            if (onRequestNextSrtCueAvailable) {
                item(key = "sub-tap-sync") {
                    GlassSheetRow(
                        title = "Tap-to-Sync Subtitles",
                        subtitle = "Press OK when you hear the next line",
                        badges = listOf("SYNC"),
                        selected = false,
                        focused = sheetFocusIndex == subTapSyncRowIdx,
                        onClick = { onStartTapToSync() }
                    )
                }
            }
            if (onTranslateSubtitlesAvailable) {
                item(key = "sub-ai-translate") {
                    val rowFocused = sheetFocusIndex == subAiTranslateRowIdx
                    val aiRowShape = RoundedCornerShape(14.dp)
                    val aiRowBorder = if (rowFocused) {
                        Modifier.border(1.5.dp, Color.White, aiRowShape)
                    } else {
                        Modifier.border(
                            width = 1.dp,
                            brush = Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
                            ),
                            shape = aiRowShape
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(aiRowShape)
                            .background(if (rowFocused) Color(0x38FFFFFF) else Color(0x12FFFFFF))
                            .then(aiRowBorder)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                            onSetAiTranslateLangIndex(pillIdx)
                                            onTriggerAiTranslate(code, label)
                                            onBumpHud()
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

@Composable
private fun OnlineSubtitlesSheetContent(
    sheetFocusIndex: Int,
    onlineSubLangIndex: Int,
    onlineSubtitles: List<OnlineSubtitleOption>,
    isSearchingOnlineSubtitles: Boolean,
    onCycleOnlineSubLang: (Int) -> Unit,
    onSelectOnlineSubtitle: ((OnlineSubtitleOption, (String, String, String?) -> Unit) -> Unit)?,
    onAddAndSelectExternalSubtitle: ((String, String, String?) -> Unit)?,
    onSetActiveSheet: (ActiveSheet) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    val (activeLangCode, activeLangLabel) = ONLINE_SUB_LANG_OPTIONS[
        onlineSubLangIndex.coerceIn(0, ONLINE_SUB_LANG_OPTIONS.lastIndex)
    ]
    Column {
        GlassSheetHeader(
            title = "Online Subtitles",
            subtitle = "Download and apply subtitles without leaving playback",
            onClose = onCloseSheet
        )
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
                        onCycleOnlineSubLang(+1)
                        onBumpHud()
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
                                onSetActiveSheet(ActiveSheet.NONE)
                                onBumpHud()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioSyncSheetContent(
    state: PlayerUiState,
    accent: Color,
    sheetFocusIndex: Int,
    audioOutputBadge: String,
    audioSheetRows: List<AudioSheetRow>,
    audioTapSyncStage: AudioTapSyncStage,
    audioTapConfirmMsg: String?,
    audioPresetIndex: Int,
    externalAudioCandidates: List<Pair<String, String>>,
    activeExternalAudioLabel: String?,
    externalAudioExpanded: Boolean,
    isMergingExternalAudio: Boolean,
    onSetSheetFocusIndex: (Int) -> Unit,
    onSetActiveSheet: (ActiveSheet) -> Unit,
    onSelectAudio: (Int) -> Unit,
    onClearExternalAudio: (() -> Unit)?,
    onHandleAudioTapSyncClick: () -> Unit,
    onApplyAudioPreset: (Int) -> Unit,
    onAdjustAudioDelay: (Double) -> Unit,
    onApplyAudioDelayMs: (Int) -> Unit,
    onToggleExternalAudioExpanded: () -> Unit,
    onSelectExternalAudioId: ((String) -> Unit)?,
    onShowToast: (String) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    Column {
        GlassSheetHeader(
            title = "Audio & Sync",
            subtitle = "Sync: ${formatPlainAudioSync(state.audioDelaySec)}",
            subtitleColor = if (abs(state.audioDelaySec) > 0.005) Color(0xFF93C5FD) else Color.White.copy(alpha = 0.62f),
            onClose = onCloseSheet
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
        val routeContext = LocalContext.current
        val routeTrack = state.audioTracks.firstOrNull { it.selected }
        val routeLine = remember(routeTrack, audioOutputBadge) {
            routeTrack?.let {
                AudioRouteLine.format(
                    codec = it.codec,
                    channels = it.channels,
                    title = it.title,
                    outputClass = AudioRouteLine.currentClass(routeContext),
                    passthrough = resolvePassthroughFormats(routeContext, PlayerPrefs(routeContext)),
                    sinkMaxChannels = AudioRouteLine.currentSinkMaxChannels(routeContext)
                )
            }
        }
        if (routeLine != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = routeLine,
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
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
                        val extBannerShape = RoundedCornerShape(14.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(extBannerShape)
                                .background(if (rowFocused) Color(0x3D4ADE80) else Color(0x2422C55E))
                                .border(
                                    width = if (rowFocused) 1.5.dp else 1.dp,
                                    color = if (rowFocused) Color(0xFF86EFAC) else Color(0x664ADE80),
                                    shape = extBannerShape
                                )
                                .clickable {
                                    onSetSheetFocusIndex(rowIdx)
                                    onClearExternalAudio?.invoke()
                                    onShowToast("Restored original audio")
                                    onBumpHud()
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                onSetActiveSheet(ActiveSheet.NONE)
                                onBumpHud()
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
                                onSetSheetFocusIndex(rowIdx)
                                onHandleAudioTapSyncClick()
                                onBumpHud()
                            }
                        )
                    }
                    AudioSheetRow.QuickPresets -> {
                        val presetRowShape = RoundedCornerShape(14.dp)
                        val presetRowBorder = if (rowFocused) {
                            Modifier.border(1.5.dp, Color.White, presetRowShape)
                        } else {
                            Modifier.border(
                                width = 1.dp,
                                brush = Brush.verticalGradient(
                                    listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
                                ),
                                shape = presetRowShape
                            )
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(presetRowShape)
                                .background(if (rowFocused) Color(0x38FFFFFF) else Color(0x12FFFFFF))
                                .then(presetRowBorder)
                                .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                                onSetSheetFocusIndex(rowIdx)
                                                onApplyAudioPreset(chipIdx)
                                                onBumpHud()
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
                                onSetSheetFocusIndex(rowIdx)
                                onAdjustAudioDelay(+0.05)
                                onBumpHud()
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
                                onSetSheetFocusIndex(rowIdx)
                                onAdjustAudioDelay(-0.05)
                                onBumpHud()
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
                                onSetSheetFocusIndex(rowIdx)
                                onApplyAudioDelayMs(0)
                                onBumpHud()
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
                                onSetSheetFocusIndex(rowIdx)
                                onToggleExternalAudioExpanded()
                                onBumpHud()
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
                                onSetSheetFocusIndex(rowIdx)
                                if (!isMergingExternalAudio) {
                                    onSelectExternalAudioId?.invoke(row.id)
                                }
                                onBumpHud()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourcesSheetContent(
    sheetFocusIndex: Int,
    availableSources: List<SwitchableSource>,
    activeSourceId: String?,
    positionMs: () -> Long,
    onSwitchSource: ((SwitchableSource, Long) -> Unit)?,
    onSetActiveSheet: (ActiveSheet) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    Column {
        GlassSheetHeader(
            title = "Switch Version",
            subtitle = "Pick a faster, sharper, or more reliable stream",
            onClose = onCloseSheet
        )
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
                            onSwitchSource?.invoke(source, positionMs())
                        }
                        onSetActiveSheet(ActiveSheet.NONE)
                        onBumpHud()
                    }
                )
            }
        }
    }
}

@Composable
private fun ChaptersSheetContent(
    state: PlayerUiState,
    sheetFocusIndex: Int,
    resolvedChapters: List<MediaChapter>,
    aiChapters: List<MediaChapter>,
    currentChapterIdx: Int,
    isGeneratingAiChapters: Boolean,
    onGenerateAiChapters: (() -> Unit)?,
    onSeekAbsolute: (Double) -> Unit,
    onSetActiveSheet: (ActiveSheet) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    Column {
        GlassSheetHeader(
            title = "Chapters",
            subtitle = "Jump straight to any scene",
            trailing = if (state.chapters.isEmpty() && aiChapters.isNotEmpty()) {
                { GlassBadge(text = "AI") }
            } else null,
            onClose = onCloseSheet
        )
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
                                onSeekAbsolute(chap.timeSec)
                                onSetActiveSheet(ActiveSheet.NONE)
                                onBumpHud()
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
                        onBumpHud()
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

@Composable
private fun CastSheetContent(
    sheetFocusIndex: Int,
    castMembers: List<XRayCastMember>,
    onSetSheetFocusIndex: (Int) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val avatarPx = with(density) { 44.dp.roundToPx().coerceAtLeast(1) }
    Column {
        GlassSheetHeader(
            title = "Cast",
            subtitle = "Actors featured in this title",
            trailing = { GlassBadge(text = "X-RAY") },
            onClose = onCloseSheet
        )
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
                            .allowRgb565(false)
                            .crossfade(false)
                            .memoryCachePolicy(CachePolicy.ENABLED)
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .build()
                    }
                }
                val castRowShape = RoundedCornerShape(14.dp)
                val castRowBorder = if (focused) {
                    Modifier.border(1.5.dp, Color.White, castRowShape)
                } else {
                    Modifier.border(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.04f))
                        ),
                        shape = castRowShape
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(castRowShape)
                        .background(if (focused) Color(0x38FFFFFF) else Color(0x12FFFFFF))
                        .then(castRowBorder)
                        .clickable {
                            onSetSheetFocusIndex(idx)
                            onBumpHud()
                        }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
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

@Composable
private fun PlayerSettingsSheetContent(
    state: PlayerUiState,
    accent: Color,
    sheetFocusIndex: Int,
    availableSourcesCount: Int,
    hasChapters: Boolean,
    chapterCount: Int,
    currentChapterIdx: Int,
    castCount: Int,
    sleepTimerMode: SleepTimerMode,
    sleepTimerRemainingMs: Long?,
    onSetSheetFocusIndex: (Int) -> Unit,
    onSetActiveSheet: (ActiveSheet) -> Unit,
    onSetSleepTimer: ((SleepTimerMode) -> Unit)?,
    onCycleSetting: (PlayerSetting) -> Unit,
    onSubDelayChanged: ((Double) -> Unit)?,
    onShowToast: (String) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    // Focus index 0 is the non-mutating Quick Fix header (sheet opens here); rows follow (see SettingsFocusPolicy).
    val headerIdx = SettingsFocusPolicy.PLAYER_SHEET_HEADER_INDEX
    val quickFixEngineIdx = headerIdx + 1
    val quickFixVersionIdx = headerIdx + 2
    val quickFixAudioIdx = headerIdx + 3
    val quickFixCount = 3
    val firstShortcutIdx = headerIdx + 1 + quickFixCount
    val chaptersRowIdx = if (hasChapters) firstShortcutIdx else -1
    val castRowIdx = if (castCount > 0) firstShortcutIdx + (if (hasChapters) 1 else 0) else -1
    val shortcutsCount = (if (hasChapters) 1 else 0) + (if (castCount > 0) 1 else 0)
    // Lazy item layout: 0 = Quick Fix header (focusable, no action), 1..3 = one item per Quick Fix row, then
    // chapters/cast, the "ALL SETTINGS" header, and the settings rows. Every focus index maps to its own item
    // so the focus-driven scroll always reveals the focused row (even on short 640x360dp viewports).
    val listFocusIndex = SettingsFocusPolicy.listItemIndex(sheetFocusIndex, quickFixCount, shortcutsCount)
    Column {
        GlassSheetHeader(
            title = "Player Settings",
            subtitle = "Quick playback fixes, chapters, cast & comfort controls",
            onClose = onCloseSheet
        )
        Spacer(modifier = Modifier.height(14.dp))
        GlassSheetList(
            focusIndex = listFocusIndex
        ) {
            item(key = "settings-quick-fix-header") {
                // No outer card: rows sit directly on the sheet surface (no box inside a box).
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (sheetFocusIndex == headerIdx) Color.White.copy(alpha = 0.10f) else Color.Transparent,
                            RoundedCornerShape(10.dp)
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoFixHigh,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Column {
                        Text(
                            text = "Quick Fix",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "If video or audio has issues, fix it in 1 click",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 11.sp
                        )
                    }
                }
            }
            item(key = "settings-quick-fix-engine") {
                QuickFixActionRow(
                    icon = Icons.Rounded.SwapHoriz,
                    title = "Switch Video Mode",
                    subtitle = "Fix black screen or stuttering · ${engineLabel(state.engineName)}",
                    accent = accent,
                    focused = sheetFocusIndex == quickFixEngineIdx,
                    onClick = {
                        onSetSheetFocusIndex(quickFixEngineIdx)
                        onCycleSetting(PlayerSetting.ENGINE)
                        onBumpHud()
                    }
                )
            }
            item(key = "settings-quick-fix-version") {
                QuickFixActionRow(
                    icon = Icons.Rounded.HighQuality,
                    title = "Try Another Version",
                    subtitle = "Switch to a faster or sharper stream",
                    accent = accent,
                    focused = sheetFocusIndex == quickFixVersionIdx,
                    onClick = {
                        onSetSheetFocusIndex(quickFixVersionIdx)
                        if (availableSourcesCount > 1) {
                            onSetSheetFocusIndex(0)
                            onSetActiveSheet(ActiveSheet.SOURCES)
                        } else {
                            onShowToast("No alternate versions available for this stream")
                        }
                        onBumpHud()
                    }
                )
            }
            item(key = "settings-quick-fix-audio") {
                QuickFixActionRow(
                    icon = Icons.Rounded.GraphicEq,
                    title = "Fix Audio Delay",
                    subtitle = "Line up voices with lips",
                    accent = accent,
                    focused = sheetFocusIndex == quickFixAudioIdx,
                    onClick = {
                        onSetSheetFocusIndex(0)
                        onSetActiveSheet(ActiveSheet.AUDIO)
                        onBumpHud()
                    }
                )
            }
            if (hasChapters) {
                item(key = "settings-chapters") {
                    val chapterSubtitle = if (chapterCount > 0) {
                        "$chapterCount chapter${if (chapterCount == 1) "" else "s"} · Jump to any scene"
                    } else {
                        "Auto-detect key scenes with AI"
                    }
                    GlassSheetRow(
                        title = "Chapters",
                        subtitle = chapterSubtitle,
                        badges = if (chapterCount > 0) listOf("$chapterCount") else listOf("AI"),
                        selected = false,
                        focused = sheetFocusIndex == chaptersRowIdx,
                        onClick = {
                            onSetSheetFocusIndex(currentChapterIdx.coerceAtLeast(0))
                            onSetActiveSheet(ActiveSheet.CHAPTERS)
                            onBumpHud()
                        }
                    )
                }
            }
            if (castCount > 0) {
                item(key = "settings-cast") {
                    GlassSheetRow(
                        title = "Cast & Info",
                        subtitle = "$castCount actor${if (castCount == 1) "" else "s"} in this title",
                        badges = listOf("X-RAY"),
                        selected = false,
                        focused = sheetFocusIndex == castRowIdx,
                        onClick = {
                            onSetSheetFocusIndex(0)
                            onSetActiveSheet(ActiveSheet.CAST)
                            onBumpHud()
                        }
                    )
                }
            }
            item(key = "settings-all-header") {
                Text(
                    text = "ALL SETTINGS",
                    color = Color.White.copy(alpha = 0.50f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.1.sp,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp)
                )
            }
            itemsIndexed(
                items = state.supportedSettings,
                key = { _, setting -> "setting-${setting.name}" }
            ) { idx, setting ->
                val rowIdx = firstShortcutIdx + shortcutsCount + idx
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
                    PlayerSetting.FRAME_RATE_OVERRIDE -> state.frameRateOverride.label to false
                    PlayerSetting.HWDEC -> state.hwdecMode to false
                    PlayerSetting.AUDIO_PASSTHROUGH ->
                        (if (state.passthroughMode == com.glassplayer.tv.hub.data.PassthroughMode.AUTO) {
                            if (state.audioPassthrough) "Auto (Bitstream)" else "Auto (PCM)"
                        } else state.passthroughMode.label) to state.audioPassthrough
                    PlayerSetting.AUTO_SKIP_INTRO ->
                        (if (state.autoSkipIntro) "On (Automatic)" else "Off (Show Button)") to state.autoSkipIntro
                    PlayerSetting.DIALOGUE_BOOST -> when {
                        // Only explicit ON blocks the DSP; AUTO drops to PCM when Dialogue Boost is enabled.
                        state.passthroughMode == com.glassplayer.tv.hub.data.PassthroughMode.ON &&
                            state.audioPassthrough -> "Off (Passthrough On)" to false
                        state.dialogueBoost -> "On" to true
                        else -> "Off" to false
                    }
                    PlayerSetting.STATS -> (if (state.showStats) "On" else "Off") to state.showStats
                }
                GlassSheetRow(
                    title = setting.label,
                    subtitle = value,
                    selected = on,
                    focused = sheetFocusIndex == rowIdx,
                    onClick = {
                        onSetSheetFocusIndex(rowIdx)
                        when (setting) {
                            PlayerSetting.LANGUAGE_FILTER -> {
                                onSetSheetFocusIndex(0)
                                onSetActiveSheet(ActiveSheet.LANGUAGES)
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
                        onBumpHud()
                    }
                )
            }
        }
    }
}

@Composable
private fun LanguageFilterSheetContent(
    state: PlayerUiState,
    sheetFocusIndex: Int,
    onSetSheetFocusIndex: (Int) -> Unit,
    onToggleLanguage: (String?) -> Unit,
    onBumpHud: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    Column {
        GlassSheetHeader(
            title = "Language Filter",
            subtitle = "Choose which audio and subtitle languages appear",
            onClose = onCloseSheet
        )
        Spacer(modifier = Modifier.height(14.dp))
        GlassSheetList(focusIndex = sheetFocusIndex) {
            item(key = "lang-all") {
                GlassSheetRow(
                    title = "All Languages",
                    subtitle = "Show every audio & subtitle track",
                    selected = state.preferredLanguages.isEmpty(),
                    focused = sheetFocusIndex == 0,
                    onClick = {
                        onSetSheetFocusIndex(0)
                        onToggleLanguage(null)
                        onBumpHud()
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
                        onSetSheetFocusIndex(idx + 1)
                        onToggleLanguage(option.code)
                        onBumpHud()
                    }
                )
            }
        }
    }
}

/**
 * Sheet list that keeps the D-pad focused row on screen. Focus is anchored as the third visible row,
 * so long chapter/subtitle lists scroll smoothly with context above and below.
 */
@Composable
internal fun GlassSheetList(focusIndex: Int, content: LazyListScope.() -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(focusIndex) {
        listState.animateScrollToItem((focusIndex - 2).coerceAtLeast(0))
    }
    val canScrollForward by remember { derivedStateOf { listState.canScrollForward } }
    Box {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
        // Bottom fade = "more rows below" cue; the last row is never hard-clipped at the sheet edge.
        if (canScrollForward) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(32.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE60D1119))))
            )
        }
    }
}

@Composable
private fun GlassSheetHeader(
    title: String,
    subtitle: String? = null,
    subtitleColor: Color = Color.White.copy(alpha = 0.62f),
    trailing: (@Composable () -> Unit)? = null,
    onClose: (() -> Unit)? = null
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (trailing != null || onClose != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    trailing?.invoke()
                    if (onClose != null) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color(0x24FFFFFF))
                                .border(1.dp, Color(0x38FFFFFF), CircleShape)
                                .clickable(onClick = onClose),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close",
                                tint = Color.White.copy(alpha = 0.9f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                color = subtitleColor,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QuickFixActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    focused: Boolean = false,
    onClick: () -> Unit
) {
    val rowShape = RoundedCornerShape(14.dp)
    val rowBorderModifier = if (focused) {
        Modifier.border(1.5.dp, Color.White, rowShape)
    } else {
        Modifier.border(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.18f), Color.White.copy(alpha = 0.05f))
            ),
            shape = rowShape
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(if (focused) Color(0x38FFFFFF) else Color(0x1CFFFFFF))
            .then(rowBorderModifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(accent.copy(alpha = if (focused) 0.30f else 0.18f))
                .border(
                    width = 1.dp,
                    color = if (focused) Color.White.copy(alpha = 0.55f) else accent.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(9.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = Color.White.copy(alpha = if (focused) 0.85f else 0.68f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = Color.White.copy(alpha = if (focused) 0.95f else 0.55f),
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
internal fun GlassSheetRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    focused: Boolean,
    badges: List<String> = emptyList(),
    onClick: (() -> Unit)? = null
) {
    val rowShape = RoundedCornerShape(14.dp)
    val rowBorderModifier = if (focused) {
        Modifier.border(1.5.dp, Color.White, rowShape)
    } else {
        Modifier.border(
            width = 1.dp,
            brush = Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (selected) 0.24f else 0.14f),
                    Color.White.copy(alpha = 0.04f)
                )
            ),
            shape = rowShape
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(
                when {
                    focused -> Color(0x38FFFFFF)
                    selected -> Color(0x20FFFFFF)
                    else -> Color(0x12FFFFFF)
                }
            )
            .then(rowBorderModifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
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

internal fun formatSubDelay(delaySec: Double): String {
    val rounded = Math.round(delaySec * 100.0) / 100.0
    return when {
        abs(rounded) < 0.005 -> "0.0s"
        abs(rounded * 10.0 - Math.round(rounded * 10.0)) < 0.01 -> String.format(Locale.US, "%+.1fs", rounded)
        else -> String.format(Locale.US, "%+.2fs", rounded)
    }
}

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
        else -> track.lang.uppercase(Locale.US).ifBlank { "Original Audio" }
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
