package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** Formats a playback position as h:mm:ss (e.g. 5636000 ms -> "1:33:56"; under an hour -> "0:07:05"). */
internal fun formatResumeTime(positionMs: Long): String {
    val total = (positionMs.coerceAtLeast(0L)) / 1000L
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return String.format(Locale.US, "%d:%02d:%02d", h, m, s)
}

/** Returns [entry] only when the store's own rule ([WatchProgressStore.isResumable]) says it is resumable. */
internal fun resumableProgressOrNull(entry: WatchProgressEntry?): WatchProgressEntry? =
    entry?.takeIf { WatchProgressStore.isResumable(it) }

/** Cast photos are only useful if at least one exists; otherwise a names line is calmer than grey circles. */
internal fun castHasAnyPhoto(cast: List<CastMember>): Boolean = cast.any { it.profileUrl() != null }

/** Names-only line, capped so it stays a single glanceable paragraph. */
internal fun castNamesLine(cast: List<CastMember>, max: Int = 10): String =
    cast.map { it.name.trim() }.filter { it.isNotEmpty() }.take(max).joinToString(" · ")

/**
 * Reads the saved position for the active movie / episode off the main thread (existing store, no network).
 * [refreshKey] should change when progress may have changed (e.g. the episode progress map).
 */
@Composable
internal fun rememberResumeEntry(
    store: WatchProgressStore,
    meta: MediaItemMeta?,
    episode: TvEpisodeMeta?,
    refreshKey: Any?
): State<WatchProgressEntry?> = produceState<WatchProgressEntry?>(
    initialValue = null,
    meta?.tmdbId,
    meta?.mediaType,
    episode?.seasonNumber,
    episode?.episodeNumber,
    refreshKey
) {
    value = if (meta == null) {
        null
    } else {
        withContext(Dispatchers.IO) {
            runCatching {
                resumableProgressOrNull(
                    store.getEntry(
                        meta.tmdbId,
                        meta.mediaType,
                        if (meta.isTv) episode?.seasonNumber else null,
                        if (meta.isTv) episode?.episodeNumber else null
                    )
                )
            }.getOrNull()
        }
    }
}

@Composable
internal fun DetailCastSection(
    castList: List<CastMember>,
    directorName: String?,
    onOpenPersonCredits: (CastMember) -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.detail_cast_and_crew),
                color = palette.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (directorName != null) {
                HubBadge(
                    text = stringResource(R.string.detail_directed_by, directorName),
                    tint = palette.pillSelectedFill,
                    borderTint = palette.borderSubtle,
                    textColor = palette.textSecondary
                )
            }
        }
        if (castList.isNotEmpty() && !castHasAnyPhoto(castList)) {
            DetailCastNamesLine(castList)
        } else if (castList.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                items(castList, key = { it.personId }) { person ->
                    CastMemberCard(person = person, onClick = { onOpenPersonCredits(person) })
                }
            }
        }
    }
}

/** Cast with no photos: heading + one names line instead of empty grey circles. */
@Composable
internal fun DetailCastNamesLine(castList: List<CastMember>) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = castNamesLine(castList),
            color = palette.textSecondary,
            fontSize = HubType.Body,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Normal
        )
    }
}

/** Primary button text: "Resume from h:mm:ss", else "Play S1E2" for episodes, else "Play". */
@Composable
internal fun detailPlayLabel(resumeEntry: WatchProgressEntry?, episode: TvEpisodeMeta?): String = when {
    resumeEntry != null -> stringResource(R.string.detail_resume_from, formatResumeTime(resumeEntry.positionMs))
    episode != null -> stringResource(R.string.detail_play_episode, episode.seasonNumber, episode.episodeNumber)
    else -> stringResource(R.string.detail_play)
}

@Composable
internal fun DetailStartOverPill(onStartOver: () -> Unit) {
    HubGlassPill(
        label = stringResource(R.string.detail_start_over),
        icon = Icons.Rounded.Replay,
        onClick = onStartOver
    )
}

/** No streams yet: finish-setup prompt when no Addon Link exists, otherwise the retry sentence and recovery pills. */
@Composable
internal fun DetailNoStreams(
    hasConfiguredAddons: Boolean,
    onRetryStreams: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onPasteMagnetQr: () -> Unit
) {
    if (!hasConfiguredAddons) {
        // Opens Settings, where Quick Setup (phone QR) lives.
        DetailFinishSetupPrompt(onFinishSetup = onOpenSettings)
        return
    }
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text = stringResource(R.string.detail_no_streams), color = palette.textMuted, fontSize = HubType.Body)
        DetailStreamRecoveryPills(
            hasConfiguredAddons = true,
            onRetryStreams = onRetryStreams,
            onOpenSettings = onOpenSettings,
            onPasteMagnetQr = onPasteMagnetQr
        )
    }
}

/** Shown when no Addon Link is configured: one plain sentence and one button. */
@Composable
internal fun DetailFinishSetupPrompt(onFinishSetup: (() -> Unit)?, modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.detail_setup_sentence),
            color = palette.textMuted,
            fontSize = HubType.Body
        )
        if (onFinishSetup != null) {
            HubGlassPill(
                label = stringResource(R.string.detail_setup_button),
                icon = Icons.Rounded.PhoneAndroid,
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp,
                onClick = onFinishSetup
            )
        }
    }
}
