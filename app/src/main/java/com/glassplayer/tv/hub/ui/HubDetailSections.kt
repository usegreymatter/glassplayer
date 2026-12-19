package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.CollectionInfo
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.TvSeasonSummary
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.versions.Availability
import com.glassplayer.tv.hub.versions.AvailabilityResolver

/** Delegates to the single availability source of truth; true only for a positively READY copy. */
internal fun isLikelyCachedOrDirect(ranked: RankedStream): Boolean =
    AvailabilityResolver.resolve(ranked.stream) == Availability.READY

internal fun sortVersionsInstantFirst(rankedStreams: List<RankedStream>): List<RankedStream> {
    if (rankedStreams.size <= 1) return rankedStreams
    val (instant, needsDownload) = rankedStreams.partition { isLikelyCachedOrDirect(it) }
    return instant + needsDownload
}

@Composable
internal fun DetailSeasonsSection(
    seasons: List<TvSeasonSummary>,
    selectedSeason: Int,
    seasonEpisodes: List<TvEpisodeMeta>,
    selectedEpisode: TvEpisodeMeta?,
    episodeProgressMap: Map<Int, WatchProgressEntry>,
    onSelectSeason: (Int) -> Unit,
    onSelectEpisode: (TvEpisodeMeta, Long) -> Unit,
    onPlayEpisode: (TvEpisodeMeta) -> Unit,
    onUp: (() -> Boolean)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val seasonRow = rememberRowEntry()
    val episodeRow = rememberRowEntry()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.detail_seasons_episodes),
            color = palette.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        LazyRow(
            modifier = Modifier.onUpKey(onUp).then(seasonRow.row(seasons.firstOrNull()?.seasonNumber?.toString())),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(seasons, key = { it.seasonNumber }) { s ->
                HubGlassPill(
                    label = stringResource(R.string.detail_season_number, s.seasonNumber),
                    selected = s.seasonNumber == selectedSeason,
                    onClick = { onSelectSeason(s.seasonNumber) },
                    modifier = seasonRow.card(s.seasonNumber.toString())
                )
            }
        }
        if (seasonEpisodes.isNotEmpty()) {
            // A new season starts at its first card instead of the previous season's scroll position.
            val episodeScroll = rememberSaveable(LocalRowOwner.current, seasonEpisodes.first().seasonNumber, saver = LazyListState.Saver) { LazyListState() }
            LazyRow(
                state = episodeScroll,
                modifier = episodeRow.row(seasonEpisodes.firstOrNull()?.let { "${it.seasonNumber}_${it.episodeNumber}" }),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(seasonEpisodes, key = { "${it.seasonNumber}_${it.episodeNumber}" }) { ep ->
                    val epProgress = episodeProgressMap[ep.episodeNumber]
                    EpisodeCard(
                        episode = ep,
                        selected = selectedEpisode?.episodeNumber == ep.episodeNumber,
                        progress = epProgress,
                        onClick = {
                            onSelectEpisode(ep, 0L)
                            onPlayEpisode(ep)
                        },
                        onFocused = { onSelectEpisode(ep, 350L) },
                        modifier = episodeRow.card("${ep.seasonNumber}_${ep.episodeNumber}")
                    )
                }
            }
        }
    }
}

@Composable
internal fun DetailCollectionSection(
    collectionInfo: CollectionInfo,
    currentTmdbId: Int,
    onOpenPart: (MediaItemMeta) -> Unit,
    onUp: (() -> Boolean)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val partsRow = rememberRowEntry()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.detail_part_of, collectionInfo.name),
                color = palette.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
            HubBadge(
                text = androidx.compose.ui.res.pluralStringResource(R.plurals.detail_films_count, collectionInfo.parts.size, collectionInfo.parts.size),
                tint = palette.pillSelectedFill,
                borderTint = palette.borderSubtle,
                textColor = palette.textSecondary
            )
        }
        LazyRow(
            modifier = Modifier.onUpKey(onUp)
                .then(partsRow.row(collectionInfo.parts.firstOrNull()?.let { "col_${it.mediaType}_${it.tmdbId}" })),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 10.dp)
        ) {
            items(
                collectionInfo.parts,
                key = { "col_${it.mediaType}_${it.tmdbId}" }
            ) { part ->
                val isCurrent = part.tmdbId == currentTmdbId
                HubPosterCard(
                    title = part.title,
                    subtitle = part.year?.toString().orEmpty(),
                    posterUrl = part.posterUrl("w500"),
                    badge = if (isCurrent) stringResource(R.string.detail_badge_current) else null,
                    badgeTint = if (isCurrent) Color(0xE00E2418) else Color(0xCC0D1017),
                    badgeBorderTint = if (isCurrent) HubTokens.AccentSuccess.copy(alpha = 0.85f) else Color(0x66FFFFFF),
                    badgeTextColor = if (isCurrent) HubTokens.AccentSuccess else Color.White,
                    modifier = partsRow.card("col_${part.mediaType}_${part.tmdbId}"),
                    onClick = {
                        if (!isCurrent) onOpenPart(part)
                    }
                )
            }
        }
    }
}

@Composable
internal fun DetailSimilarSection(
    similarList: List<MediaItemMeta>,
    onOpenSimilar: (MediaItemMeta) -> Unit,
    onUp: (() -> Boolean)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val titlesRow = rememberRowEntry()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.detail_similar_titles),
            color = palette.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        LazyRow(
            modifier = Modifier.onUpKey(onUp)
                .then(titlesRow.row(similarList.firstOrNull()?.let { "${it.mediaType}_${it.tmdbId}" })),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 10.dp)
        ) {
            items(similarList, key = { "${it.mediaType}_${it.tmdbId}" }) { sim ->
                HubPosterCard(
                    title = sim.title,
                    subtitle = sim.year?.toString().orEmpty(),
                    posterUrl = sim.posterUrl("w500"),
                    modifier = titlesRow.card("${sim.mediaType}_${sim.tmdbId}"),
                    onClick = { onOpenSimilar(sim) }
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MoreActionsModal(
    title: String,
    hasOpenAiKey: Boolean,
    hasHomeCacheServer: Boolean = false,
    showRadarPill: Boolean,
    isOnRadar: Boolean,
    showQueueBestToRd: Boolean,
    isOrderingStream: Boolean,
    onCatchMeUp: () -> Unit,
    onExplainEnding: () -> Unit,
    onPreloadToHomeServer: (() -> Unit)? = null,
    onPasteMagnetQr: () -> Unit,
    onToggleRadar: () -> Unit,
    onQueueBestToRd: () -> Unit,
    onHideFromDiscovery: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val firstItemFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(firstItemFocus) }
    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(if (isCompact) 16.dp else 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = if (isCompact) 280.dp else 380.dp, max = 460.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface.copy(alpha = 0.96f))
                .border(1.5.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreHoriz,
                    contentDescription = null,
                    tint = palette.textPrimary,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.detail_more_actions),
                        color = palette.textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = title,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            if (hasOpenAiKey) {
                MoreActionRow(
                    label = stringResource(R.string.detail_catch_me_up),
                    subtitle = stringResource(R.string.detail_catch_me_up_sub),
                    icon = Icons.Rounded.AutoAwesome,
                    iconTint = warnColor,
                    onClick = onCatchMeUp,
                    modifier = Modifier.focusRequester(firstItemFocus)
                )
                MoreActionRow(
                    label = stringResource(R.string.detail_explain_ending),
                    subtitle = stringResource(R.string.detail_explain_ending_sub),
                    icon = Icons.Rounded.Psychology,
                    iconTint = warnColor,
                    onClick = onExplainEnding
                )
            }

            MoreActionRow(
                label = stringResource(R.string.detail_paste_magnet),
                subtitle = stringResource(R.string.detail_paste_magnet_sub),
                icon = Icons.Rounded.QrCode2,
                onClick = onPasteMagnetQr,
                modifier = if (!hasOpenAiKey) Modifier.focusRequester(firstItemFocus) else Modifier
            )

            if (hasHomeCacheServer && onPreloadToHomeServer != null) {
                MoreActionRow(
                    label = stringResource(R.string.detail_preload_home),
                    subtitle = stringResource(R.string.detail_preload_home_sub),
                    icon = Icons.Rounded.DownloadForOffline,
                    iconTint = successColor,
                    accentBorder = successColor.copy(alpha = 0.55f),
                    onClick = onPreloadToHomeServer
                )
            }

            if (showRadarPill) {
                MoreActionRow(
                    label = stringResource(if (isOnRadar) R.string.detail_watching_4k else R.string.detail_watch_4k),
                    subtitle = stringResource(if (isOnRadar) R.string.detail_watching_4k_sub else R.string.detail_watch_4k_sub),
                    icon = if (isOnRadar) Icons.Rounded.Check else Icons.Rounded.Radar,
                    iconTint = if (isOnRadar) successColor else warnColor,
                    accentBorder = if (isOnRadar) {
                        successColor.copy(alpha = 0.65f)
                    } else {
                        warnColor.copy(alpha = 0.55f)
                    },
                    onClick = onToggleRadar
                )
            }

            if (showQueueBestToRd) {
                MoreActionRow(
                    label = stringResource(if (isOrderingStream) R.string.detail_queueing else R.string.detail_queue_rd),
                    subtitle = stringResource(R.string.detail_queue_rd_sub),
                    icon = Icons.Rounded.CloudDownload,
                    iconTint = warnColor,
                    accentBorder = warnColor.copy(alpha = 0.55f),
                    onClick = onQueueBestToRd
                )
            }

            MoreActionRow(
                label = stringResource(R.string.detail_hide_discovery),
                subtitle = stringResource(R.string.detail_hide_discovery_sub),
                icon = Icons.Rounded.VisibilityOff,
                iconTint = palette.textSecondary,
                onClick = onHideFromDiscovery
            )

            Spacer(modifier = Modifier.height(4.dp))
            HubGlassPill(
                label = stringResource(R.string.qr_close),
                onClick = onDismiss
            )
        }
    }
}

@Composable
private fun MoreActionRow(
    label: String,
    subtitle: String,
    icon: ImageVector,
    iconTint: Color = Color.Unspecified,
    accentBorder: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val resolvedIconTint = if (iconTint != Color.Unspecified) iconTint else palette.textPrimary
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) palette.focusFill else palette.pillFill)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> palette.focusFill
                    accentBorder != null -> accentBorder
                    else -> palette.borderSubtle
                },
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (focused) palette.focusText else resolvedIconTint,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = if (focused) palette.focusText else palette.textPrimary,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = if (focused) palette.focusText.copy(alpha = 0.78f) else palette.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AiRecapModal(
    title: String,
    season: Int?,
    episode: Int?,
    isLoading: Boolean,
    bullets: List<String>?,
    errorMessage: String?,
    onDismiss: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(closeFocus) }
    BackHandler(onBack = onDismiss)

    val subtitle = if (season != null && episode != null) stringResource(R.string.detail_recap_before_episode, season, episode)
        else stringResource(R.string.detail_recap_overview)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(if (isCompact) 16.dp else 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface.copy(alpha = 0.96f))
                .border(1.5.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = warnColor,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.detail_recap_title, title),
                        color = palette.textPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        fontSize = 13.sp
                    )
                }
            }

            when {
                isLoading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(vertical = 12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = palette.textPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.detail_recap_loading),
                            color = palette.textSecondary,
                            fontSize = 14.sp
                        )
                    }
                }

                !errorMessage.isNullOrBlank() -> {
                    Text(
                        text = errorMessage,
                        color = dangerColor,
                        fontSize = 14.sp
                    )
                }

                !bullets.isNullOrEmpty() -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        bullets.take(5).forEachIndexed { idx, bullet ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                HubBadge(
                                    text = "${idx + 1}",
                                    tint = successColor.copy(alpha = 0.16f),
                                    borderTint = successColor.copy(alpha = 0.45f),
                                    textColor = successColor
                                )
                                Text(
                                    text = bullet,
                                    color = palette.textPrimary,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            HubGlassPill(
                label = stringResource(R.string.qr_close),
                selected = true,
                onClick = onDismiss,
                modifier = Modifier.focusRequester(closeFocus)
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ExplainEndingModal(
    title: String,
    season: Int?,
    episode: Int?,
    spoilerConfirmed: Boolean,
    isLoading: Boolean,
    bullets: List<String>?,
    errorMessage: String?,
    onConfirmSpoilers: () -> Unit,
    onDismiss: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val primaryFocus = remember { FocusRequester() }
    LaunchedEffect(spoilerConfirmed) {
        com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(primaryFocus)
    }
    BackHandler(onBack = onDismiss)

    val subtitle = if (season != null && episode != null) stringResource(R.string.detail_ending_for_episode, season, episode)
        else stringResource(R.string.detail_ending_generic)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.76f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(if (isCompact) 16.dp else 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.surface.copy(alpha = 0.96f))
                .border(
                    width = 1.5.dp,
                    color = if (spoilerConfirmed) palette.borderSubtle else warnColor.copy(alpha = 0.75f),
                    shape = RoundedCornerShape(22.dp)
                )
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (spoilerConfirmed) Icons.Rounded.Psychology else Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = warnColor,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = stringResource(R.string.detail_ending_title, title),
                        color = palette.textPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        color = palette.textSecondary,
                        fontSize = 13.sp
                    )
                }
            }

            if (!spoilerConfirmed) {
                Text(
                    text = stringResource(R.string.detail_ending_warning, title),
                    color = warnColor,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubGlassPill(
                        label = stringResource(R.string.detail_ending_reveal),
                        icon = Icons.Rounded.Visibility,
                        selected = true,
                        accentBorder = warnColor.copy(alpha = 0.85f),
                        onClick = onConfirmSpoilers,
                        modifier = Modifier.focusRequester(primaryFocus)
                    )
                    HubGlassPill(
                        label = stringResource(R.string.profile_cancel),
                        icon = Icons.Rounded.Close,
                        onClick = onDismiss
                    )
                }
            } else {
                when {
                    isLoading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(vertical = 12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = palette.textPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.detail_ending_loading),
                                color = palette.textSecondary,
                                fontSize = 14.sp
                            )
                        }
                    }

                    !errorMessage.isNullOrBlank() -> {
                        Text(
                            text = errorMessage,
                            color = dangerColor,
                            fontSize = 14.sp
                        )
                    }

                    !bullets.isNullOrEmpty() -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            bullets.take(5).forEachIndexed { idx, bullet ->
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    HubBadge(
                                        text = "${idx + 1}",
                                        tint = warnColor.copy(alpha = 0.16f),
                                        borderTint = warnColor.copy(alpha = 0.45f),
                                        textColor = warnColor
                                    )
                                    Text(
                                        text = bullet,
                                        color = palette.textPrimary,
                                        fontSize = 14.sp,
                                        lineHeight = 20.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                HubGlassPill(
                    label = stringResource(R.string.qr_close),
                    selected = true,
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(primaryFocus)
                )
            }
        }
    }
}

@Composable
internal fun CastMemberCard(
    person: CastMember,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val avatarRequest = rememberOptimizedImageRequest(
        context = context,
        url = person.profileUrl("w185"),
        widthDp = 86.dp,
        heightDp = 86.dp
    )

    Column(
        modifier = modifier
            .width(112.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) palette.pillSelectedFill else Color.Transparent)
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) palette.focusFill else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(86.dp)
                .clip(CircleShape)
                .background(palette.surface)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) palette.focusFill else palette.borderSubtle,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (avatarRequest != null) {
                AsyncImage(
                    model = avatarRequest,
                    contentDescription = person.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = person.name,
                    tint = palette.textMuted,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        Text(
            text = person.name,
            color = palette.textPrimary,
            fontSize = 13.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        val role = person.character?.takeIf { it.isNotBlank() }
        if (role != null) {
            Text(
                text = role,
                color = palette.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun EpisodeCard(
    episode: TvEpisodeMeta,
    selected: Boolean,
    progress: WatchProgressEntry?,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val isWatched = progress?.isCompleted == true
    val fraction = progress?.takeIf { !it.isCompleted && it.progressPercent > 2f }?.let { it.progressPercent / 100f }

    Column(
        modifier = modifier
            .width(236.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) palette.pillSelectedFill else palette.surface)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> palette.focusFill
                    selected -> palette.textPrimary.copy(alpha = 0.55f)
                    else -> palette.borderSubtle
                },
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(118.dp)
                .background(palette.canvas)
        ) {
            val stillRequest = rememberOptimizedImageRequest(
                context = LocalContext.current,
                url = episode.stillUrl("w780"),
                widthDp = 236.dp,
                heightDp = 118.dp
            )
            if (stillRequest != null) {
                AsyncImage(
                    model = stillRequest,
                    contentDescription = episode.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                HubBadge(
                    text = stringResource(R.string.detail_episode_badge, episode.episodeNumber),
                    tint = Color(0xCC0D1017),
                    borderTint = Color(0x66FFFFFF),
                    textColor = Color.White
                )
            }
            if (isWatched) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    HubBadge(
                        text = stringResource(R.string.detail_watched_badge),
                        tint = Color(0xCC0E2418),
                        borderTint = HubTokens.AccentSuccess.copy(alpha = 0.7f),
                        textColor = HubTokens.AccentSuccess
                    )
                }
            }
            if (fraction != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .height(3.5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.25f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction.coerceIn(0.05f, 1f))
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White)
                    )
                }
            }
        }
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = episode.title,
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (episode.overview.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = episode.overview,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
