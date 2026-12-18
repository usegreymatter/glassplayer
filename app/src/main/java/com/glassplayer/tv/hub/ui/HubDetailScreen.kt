package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.CollectionInfo
import com.glassplayer.tv.hub.data.MediaDetailsResult
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RadarTargetQuality
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import kotlinx.coroutines.yield
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HubDetailScreen(
    state: HubDetailUiState,
    lanServerUrl: String?,
    lanServerError: String?,
    tvSupportsDolbyVision: Boolean = false,
    hasOpenAiKey: Boolean = false,
    hasConfiguredAddons: Boolean = true,
    focusSourcesOnOpen: Boolean = false,
    collectionInfo: CollectionInfo? = null,
    hasHomeCacheServer: Boolean = false,
    measuredWifiMbps: Int = 0,
    onPreloadToHomeServer: (() -> Unit)? = null,
    onBack: () -> Unit,
    onSmartPlay: (MediaItemMeta, Int?, Int?, String?) -> Unit,
    onCancelSmartPlay: () -> Unit,
    onPlayStream: (MediaItemMeta, RankedStream, Int?, Int?, String?) -> Unit,
    onOrderUncachedStream: (RankedStream) -> Unit,
    onToggleWatchlist: (WatchlistItem) -> Unit,
    onToggleRadar: (MediaDetailsResult, RadarTargetQuality) -> Unit = { _, _ -> },
    onRequestRecap: (title: String, mediaType: String, season: Int?, episode: Int?, overview: String?) -> Unit,
    onDismissRecap: () -> Unit,
    onRequestExplainEnding: (title: String, mediaType: String, season: Int?, episode: Int?, overview: String?) -> Unit = { _, _, _, _, _ -> },
    onDismissExplainEnding: () -> Unit = {},
    onEnsureLanServer: () -> Unit,
    onSelectSeason: (Int) -> Unit,
    onSelectEpisode: (TvEpisodeMeta, Long) -> Unit,
    onOpenPersonCredits: (CastMember) -> Unit = {},
    onHideFromDiscovery: (tmdbId: Int, mediaType: String) -> Unit = { _, _ -> },
    onOpenSimilar: (MediaItemMeta) -> Unit,
    onRetryStreams: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onPlayFocused: ((Boolean) -> Unit)? = null,
    resumeEntry: WatchProgressEntry? = null,
    onStartOver: (() -> Unit)? = null
) {
    val meta = state.meta ?: return
    var showMoreModal by remember { mutableStateOf(false) }
    var showOrderQrModal by remember { mutableStateOf(false) }
    var showEndingModal by remember { mutableStateOf(false) }
    var endingSpoilerConfirmed by remember { mutableStateOf(false) }
    val playFocus = remember { FocusRequester() }
    val morePillFocus = remember { FocusRequester() }
    val firstStreamFocus = remember { FocusRequester() }
    val detailListState = rememberLazyListState()
    var pendingSourceFocus by remember(meta.tmdbId, focusSourcesOnOpen) {
        mutableStateOf(focusSourcesOnOpen)
    }
    var showSources by remember(meta.tmdbId, focusSourcesOnOpen) {
        mutableStateOf(focusSourcesOnOpen)
    }
    var showAllRawVersions by remember(meta.tmdbId, focusSourcesOnOpen) {
        mutableStateOf(false)
    }

    LaunchedEffect(meta.tmdbId) {
        showMoreModal = false
        showOrderQrModal = false
        showEndingModal = false
        endingSpoilerConfirmed = false
        runCatching { playFocus.requestFocus() }
    }

    var wasResolvingStream by remember(meta.tmdbId) { mutableStateOf(false) }
    LaunchedEffect(state.isResolvingStream) {
        if (state.isResolvingStream) {
            wasResolvingStream = true
            runCatching { playFocus.requestFocus() }
        } else if (wasResolvingStream) {
            wasResolvingStream = false
            runCatching { playFocus.requestFocus() }
        }
    }

    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val context = LocalContext.current

    LaunchedEffect(
        meta.tmdbId,
        showSources,
        state.rankedStreams.isNotEmpty(),
        state.isLoadingDetails,
        state.seasonEpisodes.isNotEmpty(),
        state.isLoadingStreams,
        pendingSourceFocus,
        isCompact
    ) {
        if (pendingSourceFocus && showSources) {
            val sourcesHeaderIndex = if (isCompact || meta.providers.isNotEmpty()) 2 else 1
            runCatching { detailListState.scrollToItem(index = sourcesHeaderIndex) }
            if (state.rankedStreams.isNotEmpty()) {
                yield()
                runCatching { firstStreamFocus.requestFocus() }
                pendingSourceFocus = false
            } else if (!state.isLoadingDetails && !state.isLoadingStreams && state.details != null && (!meta.isTv || state.seasonEpisodes.isNotEmpty())) {
                pendingSourceFocus = false
            }
        }
    }

    val activeEpisode = if (meta.isTv) state.selectedEpisode else null
    val playLabel = when {
        resumeEntry != null -> stringResource(R.string.detail_resume_from, formatResumeTime(resumeEntry.positionMs))
        meta.isTv && activeEpisode != null ->
            stringResource(R.string.detail_play_episode, activeEpisode.seasonNumber, activeEpisode.episodeNumber)
        else -> stringResource(R.string.detail_play)
    }
    val showRecapModal = state.isLoadingRecap || state.recapBullets != null || !state.recapError.isNullOrBlank()
    val anyModalOpen = showMoreModal || showOrderQrModal || showRecapModal || showEndingModal
    val firstOrderableStream = state.rankedStreams.firstOrNull { it.stream.infoHash.isNotBlank() }
    val showRadarPill = state.isOnRadar || (
        !state.isLoadingStreams && (
            state.rankedStreams.isEmpty() ||
                state.rankedStreams.all { it.isCam } ||
                StreamRanker.meetsTargetQuality(state.rankedStreams, RadarTargetQuality.FOUR_K) == null
            )
        )

    // Restore focus to More pill after MoreActionsModal or any secondary modal unmounts
    var hadModalOpen by remember { mutableStateOf(false) }
    LaunchedEffect(anyModalOpen) {
        if (anyModalOpen) {
            hadModalOpen = true
        } else if (hadModalOpen) {
            hadModalOpen = false
            runCatching { morePillFocus.requestFocus() }
        }
    }

    // Pressing Back while resolving SmartPlay cancels resolution cleanly
    BackHandler(enabled = state.isResolvingStream && !anyModalOpen) {
        onCancelSmartPlay()
    }

    val palette = hubThemePalette(LocalHubThemeMode.current)
    val canvasColor = palette.canvas
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val backdropRequest = rememberOptimizedImageRequest(
        context = context,
        url = meta.backdropUrl("w1280"),
        widthDp = 780.dp,
        heightDp = 440.dp,
        highQuality = true
    )
    val detailPosterRequest = rememberOptimizedImageRequest(
        context = context,
        url = meta.posterUrl("w500"),
        widthDp = 172.dp,
        heightDp = 256.dp
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown &&
                    keyEvent.nativeKeyEvent.repeatCount == 0 &&
                    (keyEvent.key == Key.MediaPlayPause || keyEvent.key == Key.MediaPlay) &&
                    !anyModalOpen &&
                    !state.isResolvingStream
                ) {
                    onSmartPlay(
                        meta,
                        activeEpisode?.seasonNumber,
                        activeEpisode?.episodeNumber,
                        activeEpisode?.title
                    )
                    true
                } else {
                    false
                }
            }
    ) {
        // Backdrop + Theme-matched Scrim
        if (backdropRequest != null) {
            AsyncImage(
                model = backdropRequest,
                contentDescription = meta.title,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.68f)
                    .align(Alignment.TopCenter)
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to canvasColor.copy(alpha = 0.52f),
                            0.48f to canvasColor.copy(alpha = 0.84f),
                            0.72f to canvasColor
                        )
                    )
            )
        }

        LazyColumn(
            state = detailListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = if (isCompact) 16.dp else 48.dp,
                vertical = if (isCompact) 18.dp else 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            // Compact phone circular frosted glass Back button (hidden on TV) + minimal provider label
            if (isCompact || meta.providers.isNotEmpty()) {
                item(key = "detail_top") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (isCompact) {
                            DetailCompactGlassBackButton(onClick = onBack)
                        }
                        if (meta.providers.isNotEmpty()) {
                            Text(
                                text = "Available on ${meta.providers.take(3).joinToString(" · ") { it.displayName }}",
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Hero Header: Poster + Metadata + Actions (stacks vertically on portrait phones <600dp)
            item(key = "detail_hero") {
                val heroPoster: @Composable () -> Unit = {
                    Box(
                        modifier = Modifier
                            .width(if (isCompact) 136.dp else 172.dp)
                            .height(if (isCompact) 202.dp else 256.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(palette.surface)
                            .border(1.dp, palette.borderSubtle, RoundedCornerShape(16.dp))
                    ) {
                        if (detailPosterRequest != null) {
                            AsyncImage(
                                model = detailPosterRequest,
                                contentDescription = meta.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }

                val heroMetaAndActions: @Composable (Modifier) -> Unit = { colModifier ->
                    Column(modifier = colModifier) {
                        HubTitleLogoOrText(
                            title = meta.title,
                            logoUrl = if (meta.logoPath != null) meta.logoUrl("w500") else null,
                            maxWidth = if (isCompact) 280.dp else 380.dp,
                            maxHeight = if (isCompact) 66.dp else 82.dp,
                            fallbackFontSize = if (isCompact) 26.sp else 34.sp,
                            fallbackLineHeight = if (isCompact) 30.sp else 38.sp
                        )
                        val metaLine = remember(meta.year, meta.rating, meta.runtimeMin, meta.genres) {
                            buildList {
                                meta.year?.let { add(it.toString()) }
                                if (meta.rating > 0.1) add(String.format(Locale.US, "★ %.1f", meta.rating))
                                val rt = formatRuntimeMinutes(meta.runtimeMin)
                                if (rt.isNotBlank()) add(rt)
                                meta.genres.take(3).takeIf { it.isNotEmpty() }?.let { add(it.joinToString(", ")) }
                            }.joinToString("  ·  ")
                        }
                        val isInTheaters = remember(meta.releaseDate, meta.isTv) {
                            TmdbClient.isLikelyInTheatersOnly(meta.releaseDate, meta.isTv)
                        }
                        if (metaLine.isNotBlank() || isInTheaters) {
                            Spacer(modifier = Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (metaLine.isNotBlank()) {
                                    Text(
                                        text = metaLine,
                                        color = palette.textMuted,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = if (isCompact) 2 else 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.align(Alignment.CenterVertically)
                                    )
                                }
                                if (isInTheaters) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.CenterVertically)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(warnColor.copy(alpha = if (palette.isLight) 0.14f else 0.16f))
                                            .border(
                                                width = 1.dp,
                                                color = warnColor.copy(alpha = if (palette.isLight) 0.42f else 0.45f),
                                                shape = RoundedCornerShape(999.dp)
                                            )
                                            .padding(horizontal = 10.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = "In Theaters",
                                            color = warnColor,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        if (meta.overview.isNotBlank()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = meta.overview,
                                color = palette.textSecondary,
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        // Clean minimalist Hero Action Bar (wrapping safely on 1080p TV / 960dp / phones)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (state.isResolvingStream) {
                                HubGlassPill(
                                    label = "Cancel",
                                    icon = Icons.Rounded.Close,
                                    selected = true,
                                    accentBorder = dangerColor.copy(alpha = 0.85f),
                                    onClick = onCancelSmartPlay,
                                    modifier = Modifier.focusRequester(playFocus)
                                )
                            } else {
                                HubGlassPill(
                                    label = playLabel,
                                    icon = Icons.Rounded.PlayArrow,
                                    primary = true,
                                    onClick = {
                                        onSmartPlay(
                                            meta,
                                            activeEpisode?.seasonNumber,
                                            activeEpisode?.episodeNumber,
                                            activeEpisode?.title
                                        )
                                    },
                                    modifier = Modifier
                                        .focusRequester(playFocus)
                                        .onFocusChanged { onPlayFocused?.invoke(it.isFocused) }
                                )
                            }

                            if (resumeEntry != null && onStartOver != null && !state.isResolvingStream) {
                                HubGlassPill(
                                    label = stringResource(R.string.detail_start_over),
                                    icon = Icons.Rounded.Replay,
                                    onClick = onStartOver
                                )
                            }

                            val versionsLabel = if (state.rankedStreams.isNotEmpty()) {
                                "Versions (${state.rankedStreams.size})"
                            } else {
                                "Versions"
                            }
                            HubGlassPill(
                                label = versionsLabel,
                                icon = Icons.Rounded.Tune,
                                selected = showSources,
                                onClick = {
                                    val nextShow = !showSources
                                    showSources = nextShow
                                    showAllRawVersions = nextShow
                                    pendingSourceFocus = nextShow
                                }
                            )

                            HubGlassPill(
                                label = stringResource(if (state.isInWatchlist) R.string.detail_in_my_list else R.string.detail_my_list),
                                icon = if (state.isInWatchlist) Icons.Rounded.Bookmark else Icons.Rounded.Add,
                                selected = state.isInWatchlist,
                                onClick = {
                                    onToggleWatchlist(
                                        WatchlistItem(
                                            tmdbId = meta.tmdbId,
                                            mediaType = meta.mediaType,
                                            title = meta.title,
                                            posterPath = meta.posterPath,
                                            year = meta.year?.toString()
                                        )
                                    )
                                }
                            )

                            val trailerKey = state.details?.trailerYoutubeKey?.takeIf { it.isNotBlank() }
                            if (trailerKey != null) {
                                HubGlassPill(
                                    label = "Trailer",
                                    icon = Icons.Rounded.Movie,
                                    onClick = {
                                        val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$trailerKey")).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$trailerKey")).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        runCatching { context.startActivity(appIntent) }
                                            .onFailure { runCatching { context.startActivity(webIntent) } }
                                    }
                                )
                            }

                            HubGlassPill(
                                label = stringResource(R.string.detail_more),
                                icon = Icons.Rounded.MoreHoriz,
                                selected = showMoreModal,
                                onClick = { showMoreModal = true },
                                modifier = Modifier.focusRequester(morePillFocus)
                            )
                        }

                        if (state.isResolvingStream && !state.resolvingStatus.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = palette.textPrimary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "${state.resolvingStatus} (Press Back to cancel)",
                                    color = palette.textSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }

                        if (!state.errorMessage.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            val canDownloadToCloud = firstOrderableStream != null && hasConfiguredAddons
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = if (canDownloadToCloud) {
                                        "Not ready for instant playback yet. Tap Download to Cloud — come back in a few minutes and Play will start it automatically."
                                    } else {
                                        state.errorMessage
                                    },
                                    color = if (canDownloadToCloud) palette.textSecondary else dangerColor,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (canDownloadToCloud) {
                                        HubGlassPill(
                                            label = if (state.isOrderingStream) "Downloading to Cloud…" else "Download to Cloud",
                                            icon = Icons.Rounded.CloudDownload,
                                            selected = !state.isOrderingStream,
                                            onClick = {
                                                if (!state.isOrderingStream && firstOrderableStream != null) {
                                                    onOrderUncachedStream(firstOrderableStream)
                                                }
                                            }
                                        )
                                    }
                                    DetailStreamRecoveryPills(
                                        hasConfiguredAddons = hasConfiguredAddons,
                                        onRetryStreams = onRetryStreams,
                                        onOpenSettings = onOpenSettings,
                                        onPasteMagnetQr = {
                                            onEnsureLanServer()
                                            showOrderQrModal = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                if (isCompact) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        heroPoster()
                        heroMetaAndActions(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        heroPoster()
                        heroMetaAndActions(Modifier.weight(1f))
                    }
                }
            }

            // Available Versions: Plain-English Horizontal Quality Cards by default + toggle to full power-user list
            if (showSources || !hasConfiguredAddons) {
            item(key = "stream_picker_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Available Versions",
                            color = palette.textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (state.rankedStreams.isNotEmpty()) {
                            Text(
                                text = "${state.rankedStreams.size} ranked for your TV",
                                color = palette.textMuted,
                                fontSize = 13.sp
                            )
                        }
                        if (state.isLoadingStreams) {
                            CircularProgressIndicator(
                                color = palette.textPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    if (state.rankedStreams.isNotEmpty() && showAllRawVersions) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            HubGlassPill(
                                label = "← Simple Picks",
                                horizontalPadding = 12.dp,
                                verticalPadding = 6.dp,
                                onClick = { showAllRawVersions = false }
                            )
                            Text(
                                text = "SIZE",
                                color = palette.textMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(end = 18.dp)
                            )
                        }
                    }
                }
            }
            if (state.rankedStreams.isEmpty() && !state.isLoadingStreams) {
                item(key = "no_streams") {
                    if (!hasConfiguredAddons) {
                        // Opens Settings, where Quick Setup (phone QR) lives: same action as the old "Open Settings" button.
                        DetailFinishSetupPrompt(onFinishSetup = onOpenSettings)
                    } else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = stringResource(R.string.detail_no_streams),
                            color = palette.textMuted,
                            fontSize = 14.sp
                        )
                        DetailStreamRecoveryPills(
                            hasConfiguredAddons = hasConfiguredAddons,
                            onRetryStreams = onRetryStreams,
                            onOpenSettings = onOpenSettings,
                            onPasteMagnetQr = {
                                onEnsureLanServer()
                                showOrderQrModal = true
                            }
                        )
                    }
                }
            } else if (!showAllRawVersions) {
                item(key = "plain_quality_cards") {
                    val qualityPicks = remember(state.rankedStreams, measuredWifiMbps) {
                        buildPlainQualityPicks(state.rankedStreams, measuredWifiMbps)
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        itemsIndexed(
                            qualityPicks,
                            key = { idx, pick -> "pick_${idx}_${pick.tierLabel}" }
                        ) { idx, pick ->
                            PlainQualityPickCard(
                                pick = pick,
                                isBestPick = idx == 0,
                                modifier = if (idx == 0) Modifier.focusRequester(firstStreamFocus) else Modifier,
                                onClick = {
                                    onPlayStream(
                                        meta,
                                        pick.ranked,
                                        activeEpisode?.seasonNumber,
                                        activeEpisode?.episodeNumber,
                                        activeEpisode?.title
                                    )
                                }
                            )
                        }
                        item(key = "all_versions_card") {
                            AllVersionsToggleCard(
                                totalCount = state.rankedStreams.size,
                                onClick = { showAllRawVersions = true }
                            )
                        }
                    }
                }
            } else {
                val sortedVersions = sortVersionsInstantFirst(state.rankedStreams)
                itemsIndexed(
                    sortedVersions.take(25),
                    key = { idx, it -> "${idx}_${it.stream.infoHash}_${it.stream.directUrl?.hashCode() ?: 0}_${it.stream.fileIdx}" }
                ) { idx, ranked ->
                    StreamRowCard(
                        rankIndex = idx + 1,
                        ranked = ranked,
                        isBestMatch = idx == 0,
                        tvSupportsDolbyVision = tvSupportsDolbyVision,
                        playFocusRequester = if (idx == 0) firstStreamFocus else null,
                        onPlay = {
                            onPlayStream(
                                meta,
                                ranked,
                                activeEpisode?.seasonNumber,
                                activeEpisode?.episodeNumber,
                                activeEpisode?.title
                            )
                        },
                        onOrder = if (ranked.stream.infoHash.isNotBlank() && !isLikelyCachedOrDirect(ranked)) {
                            { onOrderUncachedStream(ranked) }
                        } else null
                    )
                }
            }
            }

            // TV Show Season & Episode Picker
            val seasons = state.details?.seasons?.filter { it.seasonNumber > 0 }.orEmpty()
            if (meta.isTv && seasons.isNotEmpty()) {
                item(key = "tv_seasons") {
                    DetailSeasonsSection(
                        seasons = seasons,
                        selectedSeason = state.selectedSeason,
                        seasonEpisodes = state.seasonEpisodes,
                        selectedEpisode = state.selectedEpisode,
                        episodeProgressMap = state.episodeProgressMap,
                        onSelectSeason = onSelectSeason,
                        onSelectEpisode = onSelectEpisode,
                        onPlayEpisode = { ep ->
                            onSmartPlay(meta, ep.seasonNumber, ep.episodeNumber, ep.title)
                        }
                    )
                }
            }

            // Franchise / Collection Row (chronological, above Cast & Similar)
            if (collectionInfo != null && collectionInfo.parts.size > 1) {
                item(key = "collection_row") {
                    DetailCollectionSection(
                        collectionInfo = collectionInfo,
                        currentTmdbId = meta.tmdbId,
                        onOpenPart = onOpenSimilar
                    )
                }
            }

            // Cast & Director Row (above Similar Titles)
            val castList = state.details?.cast.orEmpty()
            val directorName = state.details?.director?.takeIf { it.isNotBlank() }
            // While the full TMDB payload is still loading, hold each section's slot with a calm
            // skeleton (same item key) so the page does not pop in all at once.
            val detailsPending = state.isLoadingDetails && state.details == null
            if (detailsPending) {
                item(key = "cast_row") { DetailSectionSkeleton(title = "Cast", itemWidth = 96.dp, itemHeight = 96.dp, round = true) }
            }
            if (castList.isNotEmpty() || directorName != null) {
                item(key = "cast_row") {
                    DetailCastSection(
                        castList = castList,
                        directorName = directorName,
                        onOpenPersonCredits = onOpenPersonCredits
                    )
                }
            }

            // Similar / Recommended Row
            val similarList = (state.details?.recommendations.orEmpty() + state.details?.similar.orEmpty())
                .distinctBy { it.tmdbId }
                .take(16)
            if (detailsPending) {
                item(key = "similar_row") { DetailSectionSkeleton(title = "More Like This", itemWidth = 142.dp, itemHeight = 212.dp, round = false) }
            }
            if (similarList.isNotEmpty()) {
                item(key = "similar_row") {
                    DetailSimilarSection(
                        similarList = similarList,
                        onOpenSimilar = onOpenSimilar
                    )
                }
            }
        }

        // Compact Dark-Glass More Actions Modal
        if (showMoreModal) {
            MoreActionsModal(
                title = meta.title,
                hasOpenAiKey = hasOpenAiKey,
                hasHomeCacheServer = hasHomeCacheServer,
                showRadarPill = showRadarPill,
                isOnRadar = state.isOnRadar,
                showQueueBestToRd = firstOrderableStream != null && (state.uncachedOrderAvailable || !state.errorMessage.isNullOrBlank()),
                isOrderingStream = state.isOrderingStream,
                onCatchMeUp = {
                    showMoreModal = false
                    onRequestRecap(
                        meta.title,
                        meta.mediaType,
                        activeEpisode?.seasonNumber,
                        activeEpisode?.episodeNumber,
                        meta.overview
                    )
                },
                onExplainEnding = {
                    showMoreModal = false
                    endingSpoilerConfirmed = false
                    showEndingModal = true
                },
                onPreloadToHomeServer = if (onPreloadToHomeServer != null) {
                    {
                        showMoreModal = false
                        onPreloadToHomeServer()
                    }
                } else null,
                onPasteMagnetQr = {
                    showMoreModal = false
                    onEnsureLanServer()
                    showOrderQrModal = true
                },
                onToggleRadar = {
                    val detail = state.details ?: MediaDetailsResult(meta = meta)
                    onToggleRadar(detail, RadarTargetQuality.FOUR_K)
                    showMoreModal = false
                },
                onQueueBestToRd = {
                    if (!state.isOrderingStream && firstOrderableStream != null) {
                        onOrderUncachedStream(firstOrderableStream)
                    }
                    showMoreModal = false
                },
                onHideFromDiscovery = {
                    showMoreModal = false
                    onHideFromDiscovery(meta.tmdbId, meta.mediaType)
                },
                onDismiss = { showMoreModal = false }
            )
        }

        // Spoiler-Free AI Recap Modal
        if (showRecapModal) {
            AiRecapModal(
                title = meta.title,
                season = activeEpisode?.seasonNumber,
                episode = activeEpisode?.episodeNumber,
                isLoading = state.isLoadingRecap,
                bullets = state.recapBullets,
                errorMessage = state.recapError,
                onDismiss = onDismissRecap
            )
        }

        // Spoiler-Gated Explain Ending Modal
        if (showEndingModal) {
            ExplainEndingModal(
                title = meta.title,
                season = activeEpisode?.seasonNumber,
                episode = activeEpisode?.episodeNumber,
                spoilerConfirmed = endingSpoilerConfirmed,
                isLoading = state.isLoadingEnding,
                bullets = state.endingBullets,
                errorMessage = state.endingError,
                onConfirmSpoilers = {
                    endingSpoilerConfirmed = true
                    onRequestExplainEnding(
                        meta.title,
                        meta.mediaType,
                        activeEpisode?.seasonNumber,
                        activeEpisode?.episodeNumber,
                        meta.overview
                    )
                },
                onDismiss = {
                    showEndingModal = false
                    endingSpoilerConfirmed = false
                    onDismissExplainEnding()
                }
            )
        }

        // Order Now (Magnet QR) Modal
        if (showOrderQrModal) {
            OrderMagnetQrModal(
                lanServerUrl = lanServerUrl,
                lanServerError = lanServerError,
                titleHint = if (meta.isTv && activeEpisode != null) {
                    "${meta.title} · S${activeEpisode.seasonNumber}E${activeEpisode.episodeNumber}"
                } else meta.title,
                queryTitle = meta.title,
                queryYear = meta.year,
                onDismiss = { showOrderQrModal = false }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailStreamRecoveryPills(
    hasConfiguredAddons: Boolean,
    onRetryStreams: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onPasteMagnetQr: () -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (hasConfiguredAddons && onRetryStreams != null) {
            HubGlassPill(
                label = "Retry Streams",
                icon = Icons.Rounded.Refresh,
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp,
                onClick = onRetryStreams
            )
        }
        if (!hasConfiguredAddons && onOpenSettings != null) {
            HubGlassPill(
                label = "Open Settings",
                icon = Icons.Rounded.Settings,
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp,
                onClick = onOpenSettings
            )
        }
        HubGlassPill(
            label = "Paste Magnet (QR)",
            icon = Icons.Rounded.QrCode2,
            horizontalPadding = 14.dp,
            verticalPadding = 8.dp,
            onClick = onPasteMagnetQr
        )
    }
}

@Composable
private fun DetailCompactGlassBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val fill = when {
        focused -> palette.focusFill
        palette.isLight -> Color(0xD9FFFFFF)
        else -> Color(0xB312151E)
    }
    val contentColor = if (focused) palette.focusText else palette.textPrimary
    val specularBorder = if (palette.isLight) {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.06f)))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f)))
    }

    Box(
        modifier = modifier
            .size(44.dp)
            .shadow(
                elevation = if (focused) 12.dp else 8.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.38f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.46f)
            )
            .clip(CircleShape)
            .background(fill)
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, CircleShape)
                } else {
                    Modifier.border(1.dp, specularBorder, CircleShape)
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
    }
}

/** Non-focusable placeholder row for a Detail section whose data is still loading. */
@Composable
private fun DetailSectionSkeleton(title: String, itemWidth: Dp, itemHeight: Dp, round: Boolean) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            color = palette.textMuted,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(6) {
                Box(
                    modifier = Modifier
                        .size(width = itemWidth, height = itemHeight)
                        .clip(if (round) CircleShape else RoundedCornerShape(14.dp))
                        .background(palette.surface.copy(alpha = 0.55f))
                )
            }
        }
    }
}
