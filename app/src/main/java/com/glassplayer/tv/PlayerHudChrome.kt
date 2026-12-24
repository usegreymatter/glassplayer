package com.glassplayer.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.hub.data.TvProfile
import com.glassplayer.tv.hub.ui.HubSafeArea
import com.glassplayer.tv.hub.ui.HubShape
import com.glassplayer.tv.hub.ui.HubStroke
import com.glassplayer.tv.hub.ui.HubType
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.versions.rememberLabelLang
import kotlin.math.abs

/** Player HUD chrome (title + year, quality facts, bottom scrim, control pill). Kept out of the 3k-line overlay file. */

private const val HUD_SCRIM_HEIGHT_DP = 200
private const val HUD_SCRIM_MAX_ALPHA = 0.8f
private val HudTextShadow = Shadow(Color(0x99000000), Offset(0f, 1f), 4f)

/**
 * The HUD (title, facts, timeline, control pills incl. the Settings pill) is drawn only when no full-height settings
 * panel is open: while [ActiveSheet.SETTINGS] is up its pills must be neither visible nor focusable. Other sheets keep the HUD.
 */
internal fun hudChromeVisible(hudVisible: Boolean, isTouchLocked: Boolean, activeSheet: ActiveSheet): Boolean =
    hudVisible && !isTouchLocked && activeSheet != ActiveSheet.SETTINGS

/** Single bottom scrim: transparent -> 80 % black over the lower 200 dp, so time labels and pills stay readable on bright video. */
@Composable
internal fun HudBottomScrim(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxSize()
            .drawBehind {
                val band = HUD_SCRIM_HEIGHT_DP.dp.toPx().coerceAtMost(size.height)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = HUD_SCRIM_MAX_ALPHA)),
                        startY = size.height - band,
                        endY = size.height
                    ),
                    topLeft = Offset(0f, size.height - band),
                    size = Size(size.width, band)
                )
            }
    )
}

/**
 * Top of the HUD: film title (+ year line) at the start, short quality facts ("4K · HDR10 · Atmos") at the end,
 * both inside the 48dp/27dp safe area. Never shows "Now Playing" when any title is known, never a host or query.
 */
@Composable
internal fun BoxScope.PlayerHudTop(
    state: PlayerUiState,
    isCompactWidth: Boolean,
    sleepTimerMode: SleepTimerMode,
    sleepTimerRemainingMs: Long?
) {
    val hudTitle = remember(state.title) { resolveHudTitle(listOf(state.title)) }
    // A Kids title is already the catalogue's: release-name cleanup would drop "1917" or a one-letter title.
    val kids = com.glassplayer.tv.hub.ui.LocalKidsViewer.current
    val shownTitle = (if (kids) state.title else hudTitle.title).ifBlank { stringResource(R.string.hud_title_unknown) }
    val surround = stringResource(R.string.hud_fact_surround)
    val sleepEndOfEpisode = stringResource(R.string.hud_sleep_end_of_episode)
    val sleepMinutesTemplate = stringResource(R.string.hud_sleep_minutes)
    val speedLabel = stringResource(R.string.sheet_value_speed, state.playbackSpeed.toString())
    val context = LocalContext.current
    val extras = buildList {
        if (abs(state.playbackSpeed - 1.0) > 0.01) add(speedLabel)
        when (sleepTimerMode) {
            SleepTimerMode.OFF -> Unit
            SleepTimerMode.END_OF_EPISODE -> add(sleepEndOfEpisode)
            else -> add(
                String.format(sleepMinutesTemplate, PlayerSettingsSheetModel.sleepMinutesLeft(sleepTimerMode, sleepTimerRemainingMs))
            )
        }
        // Frame-rate diagnostics stay available, but only when the owner turns Stream Stats on.
        if (state.showStats) {
            frameRateHudLine(state.videoFrameRate, TvProfile.current(context).currentRefreshHz, state.frameRateDecision, context.frameRateWords())
                .takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }
    val metaLang = rememberLabelLang()
    val facts = joinMeta(
        (listOf(hudQualityFacts(state.resolutionBadge, state.hdrBadge, state.audioBadge, surround, stringResource(R.string.hud_fact_atmos), metaLang)) + extras)
            .filter { it.isNotBlank() },
        metaLang
    )
    val start = if (isCompactWidth) 16.dp else HubSafeArea.Horizontal
    val top = if (isCompactWidth) 16.dp else HubSafeArea.Vertical + 8.dp

    Column(
        modifier = Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth(if (isCompactWidth) 0.9f else 0.62f)
            .padding(start = start, top = top)
    ) {
        Text(
            text = shownTitle,
            color = Color.White,
            fontSize = if (isCompactWidth) HubType.SheetTitle else HubType.Headline,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(shadow = HudTextShadow)
        )
        if (!kids && hudTitle.year != null) {
            Text(
                text = hudTitle.year,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = HubType.Body,
                maxLines = 1,
                style = TextStyle(shadow = HudTextShadow)
            )
        }
        if (isCompactWidth && facts.isNotEmpty()) {
            Text(
                text = facts,
                color = Color.White.copy(alpha = 0.72f),
                fontSize = HubType.Body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(shadow = HudTextShadow)
            )
        }
    }
    if (!isCompactWidth && facts.isNotEmpty()) {
        Text(
            text = facts,
            color = Color.White.copy(alpha = 0.72f),
            fontSize = HubType.Label,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(shadow = HudTextShadow),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .widthIn(max = 320.dp)
                .padding(end = HubSafeArea.Horizontal, top = top + 8.dp)
        )
    }
}

/** Rounded control pill with the shared fill focus (palette focus fill, flipped content; no outline or scale). */
@Composable
internal fun GlassControlPill(
    icon: ImageVector,
    label: String,
    focused: Boolean,
    onClick: () -> Unit,
    accent: Color = DefaultMoodAccent,
    contentDescription: String = label
) {
    val shape = HubShape.Pill
    val focus = rememberPlayerFocus()
    val content = if (focused) focus.content else Color.White
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (focused) focus.fill else GlassFill)
            .then(if (focused) Modifier else Modifier.border(HubStroke.Hairline, accent.copy(alpha = 0.28f), shape))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = content,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            color = content,
            fontSize = HubType.Label,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 180.dp)
        )
    }
}
