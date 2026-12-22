package com.glassplayer.tv.hub.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.versions.listSeparator
import com.glassplayer.tv.hub.versions.rememberLabelLang
import com.glassplayer.tv.hub.voice.SceneCandidate
import com.glassplayer.tv.hub.voice.SceneSource
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionState
import kotlin.math.roundToInt

/**
 * Minimal Glass Voice Overlay rendered globally over the Hub or inside PlayerScreen:
 * - Listening wave + live transcript bar
 * - 2–4 card Disambiguation Strip (e.g. Moana 2016 Animated vs 2026 Live-Action)
 * - 3-pill Scene Matches bar for PlayerScreen scene jumps
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun VoiceOverlay(
    voiceState: VoiceSessionState,
    amplitude: Float,
    onStopListening: () -> Unit,
    onRetryVoice: () -> Unit,
    onDismiss: () -> Unit,
    onSelectCandidate: (Int) -> Unit,
    onSelectScene: (SceneCandidate) -> Unit,
    modifier: Modifier = Modifier
) {
    val visible = voiceState != VoiceSessionState.Idle
    AnimatedVisibility(
        visible = visible,
        enter = HubMotion.fadeIn(),
        exit = HubMotion.fadeOut(),
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f))
                .focusProperties { exit = { FocusRequester.Cancel } }
                .focusGroup()
                .padding(horizontal = 48.dp, vertical = 36.dp)
        ) {
            when (voiceState) {
                is VoiceSessionState.Listening -> {
                    ListeningBar(
                        amplitude = amplitude, micLive = voiceState.micLive,
                        onStop = onStopListening,
                        onCancel = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                is VoiceSessionState.Processing -> {
                    ProcessingBar(
                        transcript = voiceState.transcript,
                        onCancel = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                is VoiceSessionState.Disambiguating -> {
                    DisambiguationStrip(
                        prompt = voiceState.prompt,
                        candidates = voiceState.candidates,
                        onSelect = onSelectCandidate,
                        onVoiceRefine = onRetryVoice,
                        onDismiss = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                is VoiceSessionState.ResolvedSceneJump -> {
                    SceneMatchesBar(
                        sceneQuery = voiceState.sceneQuery,
                        candidates = voiceState.candidates,
                        onSelectScene = onSelectScene,
                        onDismiss = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                is VoiceSessionState.ResolvedRecap -> {
                    VoiceRecapCard(
                        recap = voiceState,
                        onDismiss = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                is VoiceSessionState.ResolvedMovieAnswer -> {
                    ZeroSpoilerAnswerCard(
                        answer = voiceState,
                        onDismiss = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                is VoiceSessionState.Clarifying -> {
                    MessageActionBar(
                        icon = Icons.Rounded.Mic,
                        title = voiceState.message,
                        primaryLabel = stringResource(R.string.home_voice_try_again),
                        onPrimary = onRetryVoice,
                        onDismiss = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                is VoiceSessionState.Error -> {
                    MessageActionBar(
                        icon = Icons.Rounded.ErrorOutline,
                        title = voiceState.message,
                        primaryLabel = stringResource(R.string.home_voice_retry),
                        onPrimary = onRetryVoice,
                        onDismiss = onDismiss,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }

                else -> Unit
            }
        }
    }
}

@Composable
private fun ListeningBar(
    amplitude: Float, micLive: Boolean,
    onStop: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stopFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(stopFocus) }

    Row(
        modifier = modifier
            .clip(HubShape.Pill)
            .background(Color(0xE810131A))
            .border(HubStroke.Hairline, if (micLive) Color(0xCCFFFFFF) else HubTokens.GlassBorder, HubShape.Pill)
            .padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = stringResource(R.string.home_voice_listening_cd),
            tint = if (micLive) Color.White else Color.White.copy(alpha = 0.4f),
            modifier = Modifier.size(24.dp)
        )
        // PowerVR-safe amplitude bars
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.height(28.dp)
        ) {
            val weights = listOf(0.45f, 0.85f, 1.0f, 0.72f, 0.92f, 0.52f)
            weights.forEachIndexed { idx, w ->
                val targetHeight = (6f + (amplitude.coerceIn(0.08f, 1f) * 22f * w)).dp
                val animH by animateDpAsState(targetHeight, tween(90), label = "wave_$idx")
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .height(animH)
                        .clip(HubShape.Pill)
                        .background(Color.White)
                )
            }
        }
        Column {
            Text(
                text = stringResource(if (micLive) R.string.home_voice_speak_now else R.string.home_voice_connecting),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (micLive) {
                Text(
                    text = stringResource(R.string.home_voice_listening_hint),
                    color = HubTokens.TextSecondary,
                    fontSize = 12.sp
                )
            }
        }

        HubGlassPill(
            label = stringResource(R.string.phone_done),
            icon = Icons.Rounded.Stop,
            selected = true,
            onClick = onStop,
            modifier = Modifier.focusRequester(stopFocus)
        )
        HubGlassPill(
            label = stringResource(R.string.profile_cancel),
            onClick = onCancel
        )
    }
}

@Composable
private fun ProcessingBar(
    transcript: String?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(cancelFocus) }

    Row(
        modifier = modifier
            .clip(HubShape.Pill)
            .background(Color(0xE810131A))
            .border(HubStroke.Hairline, HubTokens.GlassBorder, HubShape.Pill)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CircularProgressIndicator(
            color = Color.White,
            strokeWidth = 2.5.dp,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = if (!transcript.isNullOrBlank()) "\"$transcript\"" else stringResource(R.string.home_voice_thinking),
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        HubGlassPill(
            label = stringResource(R.string.profile_cancel),
            onClick = onCancel,
            modifier = Modifier.focusRequester(cancelFocus)
        )
    }
}

@Composable
private fun DisambiguationStrip(
    prompt: String,
    candidates: List<VoiceMediaCandidate>,
    onSelect: (Int) -> Unit,
    onVoiceRefine: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(candidates) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(firstFocus) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(HubShape.Sheet)
            .background(Color(0xF00E1118))
            .border(HubStroke.Hairline, Color(0x66FFFFFF), HubShape.Sheet)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = prompt,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.home_voice_select_hint),
                    color = HubTokens.TextSecondary,
                    fontSize = 12.sp
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HubGlassPill(
                    label = stringResource(R.string.home_voice_refine),
                    icon = Icons.Rounded.Mic,
                    onClick = onVoiceRefine
                )
                HubGlassPill(
                label = stringResource(R.string.sheet_close),
                onClick = onDismiss,
                modifier = if (candidates.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier
            )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            candidates.take(4).forEachIndexed { idx, candidate ->
                DisambiguationCard(
                    index = idx,
                    candidate = candidate,
                    onClick = { onSelect(idx) },
                    modifier = Modifier
                        .weight(1f)
                        .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier)
                )
            }
        }
    }
}

@Composable
private fun DisambiguationCard(
    index: Int,
    candidate: VoiceMediaCandidate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .clip(HubShape.Card)
            .background(if (focused) HubTokens.GlassFillFocused else HubTokens.GlassFill)
            .border(
                width = if (focused) HubFocus.OutlineWidth else HubStroke.Hairline,
                color = if (focused) HubTokens.GlassBorderFocused else HubTokens.GlassBorder,
                shape = HubShape.Card
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(64.dp)
                .height(94.dp)
                .clip(HubShape.Card)
                .background(HubTokens.BgSurface)
        ) {
            val posterRequest = rememberOptimizedImageRequest(
                context = LocalContext.current,
                url = candidate.posterUrl,
                widthDp = 64.dp,
                heightDp = 94.dp
            )
            if (posterRequest != null) {
                AsyncImage(
                    model = posterRequest,
                    contentDescription = candidate.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = "${index + 1}. ${candidate.title}",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                candidate.year?.let { HubBadge(text = it.toString()) }
                if (candidate.isAnimated) {
                    HubBadge(
                        text = stringResource(R.string.home_voice_animated),
                        tint = Color(0x337CE8A8),
                        textColor = HubTokens.AccentSuccess
                    )
                }
            }
            if (candidate.subtitle.isNotBlank()) {
                Text(
                    text = candidate.subtitle,
                    color = HubTokens.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SceneMatchesBar(
    sceneQuery: String,
    candidates: List<SceneCandidate>,
    onSelectScene: (SceneCandidate) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(candidates) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(firstFocus) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(HubShape.Sheet)
            .background(Color(0xF00E1118))
            .border(HubStroke.Hairline, Color(0x66FFFFFF), HubShape.Sheet)
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = stringResource(R.string.home_voice_scene_matches, sceneQuery),
                    color = Color.White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.home_voice_scene_hint),
                    color = HubTokens.TextSecondary,
                    fontSize = 12.sp
                )
            }
            HubGlassPill(
                label = stringResource(R.string.sheet_close),
                onClick = onDismiss,
                modifier = if (candidates.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier
            )
        }

        if (candidates.isEmpty()) {
            Text(
                text = stringResource(R.string.home_voice_no_scenes, sceneQuery),
                color = HubTokens.TextMuted,
                fontSize = 14.sp
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                candidates.take(3).forEachIndexed { idx, scene ->
                    SceneMatchPillCard(
                        candidate = scene,
                        onClick = { onSelectScene(scene) },
                        modifier = Modifier
                            .weight(1f)
                            .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier)
                    )
                }
            }
        }
    }
}

@Composable
private fun SceneMatchPillCard(
    candidate: SceneCandidate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val sourceLabel = when (candidate.source) {
        SceneSource.CHAPTER -> stringResource(R.string.home_voice_source_chapter)
        SceneSource.SUBTITLE -> stringResource(R.string.home_voice_source_subtitle)
        SceneSource.ESTIMATE -> stringResource(R.string.home_voice_source_estimate)
    }
    val pct = (candidate.confidence * 100.0).roundToInt().coerceIn(0, 100)

    Column(
        modifier = modifier
            .clip(HubShape.Card)
            .background(if (focused) HubTokens.GlassFillFocused else HubTokens.GlassFill)
            .border(
                width = if (focused) HubFocus.OutlineWidth else HubStroke.Hairline,
                color = if (focused) HubTokens.GlassBorderFocused else HubTokens.GlassBorder,
                shape = HubShape.Card
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatSecondsClock(candidate.timestampSec),
                color = Color.White,
                fontSize = 18.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            )
            HubBadge(
                text = "$sourceLabel${listSeparator(rememberLabelLang())}$pct%",
                tint = if (candidate.source == SceneSource.ESTIMATE) Color(0x33FFCF7D) else Color(0x337CE8A8),
                textColor = if (candidate.source == SceneSource.ESTIMATE) HubTokens.AccentWarn else HubTokens.AccentSuccess
            )
        }
        Text(
            text = candidate.label,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MessageActionBar(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(focus) }

    Row(
        modifier = modifier
            .clip(HubShape.Pill)
            .background(Color(0xEE11141C))
            .border(HubStroke.Hairline, HubTokens.GlassBorder, HubShape.Pill)
            .padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        Text(
            text = title,
            color = Color.White,
            fontSize = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 520.dp)
        )
        HubGlassPill(
            label = primaryLabel,
            selected = true,
            onClick = onPrimary,
            modifier = Modifier.focusRequester(focus)
        )
        HubGlassPill(label = stringResource(R.string.sheet_close), onClick = onDismiss)
    }
}

@Composable
private fun VoiceRecapCard(
    recap: VoiceSessionState.ResolvedRecap,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(recap) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(closeFocus) }

    val epLabel = if (recap.season != null && recap.episode != null) {
        stringResource(R.string.home_voice_before_episode, recap.season, recap.episode)
    } else {
        stringResource(R.string.home_voice_catch_up)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(HubShape.Sheet)
            .background(Color(0xF20E121B))
            .border(HubStroke.Hairline, Color(0x88FFFFFF), HubShape.Sheet)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = HubTokens.AccentWarn,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = recap.title,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = epLabel,
                        color = HubTokens.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
            HubGlassPill(
                label = stringResource(R.string.sheet_close),
                selected = true,
                onClick = onDismiss,
                modifier = Modifier.focusRequester(closeFocus)
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            recap.bullets.take(5).forEachIndexed { idx, bullet ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    HubBadge(
                        text = "${idx + 1}",
                        tint = Color(0x337CE8A8),
                        textColor = HubTokens.AccentSuccess
                    )
                    Text(
                        text = bullet,
                        color = Color.White,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ZeroSpoilerAnswerCard(
    answer: VoiceSessionState.ResolvedMovieAnswer,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val doneFocus = remember { FocusRequester() }
    LaunchedEffect(answer) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(doneFocus) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(HubShape.Sheet)
            .background(Color(0xF20E121B))
            .border(HubStroke.Hairline, Color(0x88FFFFFF), HubShape.Sheet)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = HubTokens.AccentSuccess,
                    modifier = Modifier.size(22.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = answer.title,
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        HubBadge(
                            text = stringResource(R.string.home_voice_zero_spoiler, answer.cutoffLabel),
                            tint = Color(0x337CE8A8),
                            textColor = HubTokens.AccentSuccess
                        )
                    }
                    Text(
                        text = "\"${answer.question}\"",
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            HubGlassPill(
                label = stringResource(R.string.phone_done),
                selected = true,
                onClick = onDismiss,
                modifier = Modifier.focusRequester(doneFocus)
            )
        }

        Text(
            text = answer.answer,
            color = Color.White,
            fontSize = 15.sp,
            lineHeight = 22.sp
        )
    }
}
