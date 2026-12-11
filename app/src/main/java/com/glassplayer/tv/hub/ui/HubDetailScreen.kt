package com.glassplayer.tv.hub.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import kotlinx.coroutines.yield
import java.util.Locale

private val STREAM_CACHED_INSTANT_REGEX = Regex(
    "(?i)(?:\\[?(?:RD|AD|PM|TB|DL|EN)\\+\\]?|⚡|\\bcached\\b|\\binstant\\b)"
)

private fun isLikelyCachedOrDirect(ranked: RankedStream): Boolean {
    val s = ranked.stream
    if (!s.directUrl.isNullOrBlank()) return true
    return STREAM_CACHED_INSTANT_REGEX.containsMatchIn("${s.title} ${s.source}")
}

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
    onPlayFocused: ((Boolean) -> Unit)? = null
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

    LaunchedEffect(
        meta.tmdbId,
        showSources,
        state.rankedStreams.isNotEmpty(),
        state.isLoadingDetails,
        state.seasonEpisodes.isNotEmpty(),
        state.isLoadingStreams,
        pendingSourceFocus
    ) {
        if (pendingSourceFocus && showSources) {
            val sourcesHeaderIndex = if (meta.providers.isNotEmpty()) 2 else 1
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
    val playLabel = if (meta.isTv && activeEpisode != null) {
        "Play S${activeEpisode.seasonNumber}E${activeEpisode.episodeNumber}"
    } else {
        "Play"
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
    val context = LocalContext.current
    val backdropRequest = rememberOptimizedImageRequest(
        context = context,
        url = meta.backdropUrl("w780"),
        widthDp = 780.dp,
        heightDp = 440.dp,
        highQuality = true
    )
    val detailPosterRequest = rememberOptimizedImageRequest(
        context = context,
        url = meta.posterUrl("w342"),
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
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            // Minimal provider label (physical TV remote Back replaces the noisy Back pill)
            if (meta.providers.isNotEmpty()) {
                item(key = "detail_top") {
                    Text(
                        text = "Available on ${meta.providers.take(3).joinToString(" · ") { it.displayName }}",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Hero Header: Poster + Metadata + Actions
            item(key = "detail_hero") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Box(
                        modifier = Modifier
                            .width(172.dp)
                            .height(256.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(HubTokens.GlassCard)
                            .border(1.dp, HubTokens.GlassBorder, RoundedCornerShape(16.dp))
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

                    Column(modifier = Modifier.weight(1f)) {
                        HubTitleLogoOrText(
                            title = meta.title,
                            logoUrl = if (meta.logoPath != null) meta.logoUrl("w300") else null,
                            maxWidth = 380.dp,
                            maxHeight = 82.dp,
                            fallbackFontSize = 34.sp,
                            fallbackLineHeight = 38.sp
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
                        if (metaLine.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = metaLine,
                                color = palette.textMuted,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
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

                        // Clean minimalist Hero Action Bar (wrapping safely on 1080p TV / 960dp)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (state.isResolvingStream) {
                                HubGlassPill(
                                    label = "Cancel",
                                    icon = Icons.Rounded.Close,
                                    selected = true,
                                    accentBorder = HubTokens.AccentDanger.copy(alpha = 0.85f),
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
                                    pendingSourceFocus = nextShow
                                }
                            )

                            HubGlassPill(
                                label = if (state.isInWatchlist) "Saved" else "+ Library",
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
                                label = "More",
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
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "${state.resolvingStatus} (Press Back to cancel)",
                                    color = HubTokens.TextSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }

                        if (!state.errorMessage.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = state.errorMessage,
                                color = HubTokens.AccentDanger,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }

            // Available Versions (hidden by default for clean Netflix/Apple TV+ look; open via More -> Choose Version or Always Choose Version)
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
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    if (state.rankedStreams.isNotEmpty()) {
                        Text(
                            text = "SIZE",
                            color = HubTokens.TextMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(end = 18.dp)
                        )
                    }
                }
            }
            if (state.rankedStreams.isEmpty() && !state.isLoadingStreams) {
                item(key = "no_streams") {
                    Text(
                        text = if (!hasConfiguredAddons) {
                            "No Addon Link configured yet. Open Settings → Quick Setup and scan the QR code from your phone."
                        } else {
                            "No streams returned by your Addon Link. Open More → \"Paste Magnet (QR)\" to send one from your phone."
                        },
                        color = HubTokens.TextMuted,
                        fontSize = 14.sp
                    )
                }
            } else {
                itemsIndexed(
                    state.rankedStreams.take(15),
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
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Seasons & Episodes",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(seasons, key = { it.seasonNumber }) { s ->
                                HubGlassPill(
                                    label = "Season ${s.seasonNumber}",
                                    selected = s.seasonNumber == state.selectedSeason,
                                    onClick = { onSelectSeason(s.seasonNumber) }
                                )
                            }
                        }
                        if (state.seasonEpisodes.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                items(state.seasonEpisodes, key = { "${it.seasonNumber}_${it.episodeNumber}" }) { ep ->
                                    val epProgress = state.episodeProgressMap[ep.episodeNumber]
                                    EpisodeCard(
                                        episode = ep,
                                        selected = state.selectedEpisode?.episodeNumber == ep.episodeNumber,
                                        progress = epProgress,
                                        onClick = {
                                            onSelectEpisode(ep, 0L)
                                            onSmartPlay(meta, ep.seasonNumber, ep.episodeNumber, ep.title)
                                        },
                                        onFocused = { onSelectEpisode(ep, 350L) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Franchise / Collection Row (chronological, above Cast & Similar)
            if (collectionInfo != null && collectionInfo.parts.size > 1) {
                item(key = "collection_row") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Part of ${collectionInfo.name}",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            HubBadge(
                                text = "${collectionInfo.parts.size} Films",
                                tint = Color(0x28FFFFFF),
                                textColor = HubTokens.TextSecondary
                            )
                        }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            contentPadding = PaddingValues(vertical = 10.dp)
                        ) {
                            items(
                                collectionInfo.parts,
                                key = { "col_${it.mediaType}_${it.tmdbId}" }
                            ) { part ->
                                val isCurrent = part.tmdbId == meta.tmdbId
                                HubPosterCard(
                                    title = part.title,
                                    subtitle = part.year?.toString().orEmpty(),
                                    posterUrl = part.posterUrl("w342"),
                                    badge = if (isCurrent) "CURRENT" else null,
                                    badgeTint = if (isCurrent) Color(0xE00E2418) else Color(0xCC0D1017),
                                    badgeBorderTint = if (isCurrent) HubTokens.AccentSuccess.copy(alpha = 0.85f) else Color(0x66FFFFFF),
                                    badgeTextColor = if (isCurrent) HubTokens.AccentSuccess else Color.White,
                                    onClick = {
                                        if (!isCurrent) onOpenSimilar(part)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // Cast & Director Row (above Similar Titles)
            val castList = state.details?.cast.orEmpty()
            val directorName = state.details?.director?.takeIf { it.isNotBlank() }
            if (castList.isNotEmpty() || directorName != null) {
                item(key = "cast_row") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Cast & Crew",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (directorName != null) {
                                HubBadge(
                                    text = "Directed by $directorName",
                                    tint = Color(0x28FFFFFF),
                                    textColor = HubTokens.TextSecondary
                                )
                            }
                        }
                        if (castList.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                items(castList, key = { it.personId }) { person ->
                                    CastMemberCard(
                                        person = person,
                                        onClick = { onOpenPersonCredits(person) }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Similar / Recommended Row
            val similarList = (state.details?.recommendations.orEmpty() + state.details?.similar.orEmpty())
                .distinctBy { it.tmdbId }
                .take(16)
            if (similarList.isNotEmpty()) {
                item(key = "similar_row") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Similar Titles",
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            contentPadding = PaddingValues(vertical = 10.dp)
                        ) {
                            items(similarList, key = { "${it.mediaType}_${it.tmdbId}" }) { sim ->
                                HubPosterCard(
                                    title = sim.title,
                                    subtitle = sim.year?.toString().orEmpty(),
                                    posterUrl = sim.posterUrl("w342"),
                                    onClick = { onOpenSimilar(sim) }
                                )
                            }
                        }
                    }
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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun MoreActionsModal(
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
    val firstItemFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstItemFocus.requestFocus() } }
    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 460.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF210141E))
                .border(1.5.dp, Color(0x88FFFFFF), RoundedCornerShape(22.dp))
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
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = "More Actions",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = title,
                        color = HubTokens.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            if (hasOpenAiKey) {
                MoreActionRow(
                    label = "Catch Me Up",
                    subtitle = "Spoiler-free AI recap",
                    icon = Icons.Rounded.AutoAwesome,
                    iconTint = HubTokens.AccentWarn,
                    onClick = onCatchMeUp,
                    modifier = Modifier.focusRequester(firstItemFocus)
                )
                MoreActionRow(
                    label = "Explain Ending",
                    subtitle = "Spoiler-gated plot breakdown",
                    icon = Icons.Rounded.Psychology,
                    iconTint = HubTokens.AccentWarn,
                    onClick = onExplainEnding
                )
            }

            MoreActionRow(
                label = "Paste Magnet (QR)",
                subtitle = "Send a magnet link from your phone",
                icon = Icons.Rounded.QrCode2,
                onClick = onPasteMagnetQr,
                modifier = if (!hasOpenAiKey) Modifier.focusRequester(firstItemFocus) else Modifier
            )

            if (hasHomeCacheServer && onPreloadToHomeServer != null) {
                MoreActionRow(
                    label = "Preload to Home Server",
                    subtitle = "Cache best stream on your LAN server",
                    icon = Icons.Rounded.DownloadForOffline,
                    iconTint = HubTokens.AccentSuccess,
                    accentBorder = HubTokens.AccentSuccess.copy(alpha = 0.55f),
                    onClick = onPreloadToHomeServer
                )
            }

            if (showRadarPill) {
                MoreActionRow(
                    label = if (isOnRadar) "Watching 4K ✓" else "Watch for 4K",
                    subtitle = if (isOnRadar) "Monitoring for a 4K release" else "Alert when a 4K release appears",
                    icon = if (isOnRadar) Icons.Rounded.Check else Icons.Rounded.Radar,
                    iconTint = if (isOnRadar) HubTokens.AccentSuccess else HubTokens.AccentWarn,
                    accentBorder = if (isOnRadar) {
                        HubTokens.AccentSuccess.copy(alpha = 0.65f)
                    } else {
                        HubTokens.AccentWarn.copy(alpha = 0.55f)
                    },
                    onClick = onToggleRadar
                )
            }

            if (showQueueBestToRd) {
                MoreActionRow(
                    label = if (isOrderingStream) "Queueing..." else "Queue Best to RD",
                    subtitle = "Send top source to Real-Debrid",
                    icon = Icons.Rounded.CloudDownload,
                    iconTint = HubTokens.AccentWarn,
                    accentBorder = HubTokens.AccentWarn.copy(alpha = 0.55f),
                    onClick = onQueueBestToRd
                )
            }

            MoreActionRow(
                label = "Hide from Discovery",
                subtitle = "Remove from home & recommendations",
                icon = Icons.Rounded.VisibilityOff,
                iconTint = HubTokens.TextSecondary,
                onClick = onHideFromDiscovery
            )

            Spacer(modifier = Modifier.height(4.dp))
            HubGlassPill(
                label = "Close",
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
    iconTint: Color = Color.White,
    accentBorder: Color? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) HubTokens.GlassFillFocused else HubTokens.GlassFill)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> HubTokens.GlassBorderFocused
                    accentBorder != null -> accentBorder
                    else -> HubTokens.GlassBorder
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
            tint = if (focused) Color.White else iconTint,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = HubTokens.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun AiRecapModal(
    title: String,
    season: Int?,
    episode: Int?,
    isLoading: Boolean,
    bullets: List<String>?,
    errorMessage: String?,
    onDismiss: () -> Unit
) {
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }
    BackHandler(onBack = onDismiss)

    val subtitle = if (season != null && episode != null) {
        "Spoiler-free catch-up before S${season}E${episode}"
    } else {
        "Spoiler-free overview & setup"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF210141E))
                .border(1.5.dp, Color(0x88FFFFFF), RoundedCornerShape(22.dp))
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
                    tint = HubTokens.AccentWarn,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = "Catch Me Up · $title",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        color = HubTokens.TextSecondary,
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
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Generating spoiler-free recap...",
                            color = HubTokens.TextSecondary,
                            fontSize = 14.sp
                        )
                    }
                }

                !errorMessage.isNullOrBlank() -> {
                    Text(
                        text = errorMessage,
                        color = HubTokens.AccentDanger,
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

            Spacer(modifier = Modifier.height(4.dp))
            HubGlassPill(
                label = "Close",
                selected = true,
                onClick = onDismiss,
                modifier = Modifier.focusRequester(closeFocus)
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ExplainEndingModal(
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
    val primaryFocus = remember { FocusRequester() }
    LaunchedEffect(spoilerConfirmed) {
        runCatching { primaryFocus.requestFocus() }
    }
    BackHandler(onBack = onDismiss)

    val subtitle = if (season != null && episode != null) {
        "Ending breakdown for S${season}E${episode}"
    } else {
        "Ending & plot twist breakdown"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.76f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup()
            .padding(48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF210141E))
                .border(
                    width = 1.5.dp,
                    color = if (spoilerConfirmed) Color(0x88FFFFFF) else HubTokens.AccentWarn.copy(alpha = 0.75f),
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
                    tint = HubTokens.AccentWarn,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        text = "Explain Ending · $title",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }

            if (!spoilerConfirmed) {
                Text(
                    text = "Spoiler Warning: This AI breakdown reveals the ending, key twists, and thematic meaning of $title.",
                    color = HubTokens.AccentWarn,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HubGlassPill(
                        label = "Contains Spoilers — Reveal Ending Breakdown",
                        icon = Icons.Rounded.Visibility,
                        selected = true,
                        accentBorder = HubTokens.AccentWarn.copy(alpha = 0.85f),
                        onClick = onConfirmSpoilers,
                        modifier = Modifier.focusRequester(primaryFocus)
                    )
                    HubGlassPill(
                        label = "Cancel",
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
                                color = Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Analyzing ending...",
                                color = HubTokens.TextSecondary,
                                fontSize = 14.sp
                            )
                        }
                    }

                    !errorMessage.isNullOrBlank() -> {
                        Text(
                            text = errorMessage,
                            color = HubTokens.AccentDanger,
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
                                        tint = Color(0x33FFCF7D),
                                        borderTint = Color(0x66FFCF7D),
                                        textColor = HubTokens.AccentWarn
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

                Spacer(modifier = Modifier.height(4.dp))
                HubGlassPill(
                    label = "Close",
                    selected = true,
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(primaryFocus)
                )
            }
        }
    }
}

@Composable
private fun CastMemberCard(
    person: CastMember,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val avatarRequest = rememberOptimizedImageRequest(
        context = context,
        url = person.profileUrl("w185"),
        widthDp = 86.dp,
        heightDp = 86.dp
    )

    Column(
        modifier = Modifier
            .width(112.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) HubTokens.GlassFillFocused else Color.Transparent)
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) HubTokens.GlassBorderFocused else Color.Transparent,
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
                .background(HubTokens.GlassCard)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) Color.White else HubTokens.GlassBorder,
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
                    tint = HubTokens.TextMuted,
                    modifier = Modifier.size(34.dp)
                )
            }
        }
        Text(
            text = person.name,
            color = if (focused) Color.White else HubTokens.TextPrimary,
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
                color = HubTokens.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun StreamRowCard(
    rankIndex: Int = 1,
    ranked: RankedStream,
    isBestMatch: Boolean = false,
    tvSupportsDolbyVision: Boolean = false,
    playFocusRequester: FocusRequester? = null,
    onPlay: () -> Unit,
    onOrder: (() -> Unit)?
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val s = ranked.stream
    val isDvOnly = s.hdrTag.equals("DV", ignoreCase = true)
    val headline = remember(ranked, tvSupportsDolbyVision, isBestMatch) {
        val raw = StreamRanker.formatStreamHeadline(ranked, tvSupportsDolbyVision).first
        if (!isBestMatch) raw.replace(" · Top Pick", "") else raw
    }
    val sizeStr = remember(s.sizeBytes) { formatFileSize(s.sizeBytes) }
    val cleanFileLine = remember(s.filename, s.title) {
        s.filename?.takeIf { it.isNotBlank() }
            ?: s.title.lineSequence().firstOrNull()?.trim().orEmpty()
    }
    val isRemux = ranked.badges.any { it.equals("REMUX", ignoreCase = true) }
    val isUpscale = ranked.badges.any { it.equals("Upscale", ignoreCase = true) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    focused -> palette.pillSelectedFill
                    isBestMatch && !ranked.isCam -> Color(0x1A7CE8A8)
                    else -> palette.surface.copy(alpha = 0.86f)
                }
            )
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> palette.focusFill
                    isBestMatch && !ranked.isCam -> Color(0x557CE8A8)
                    else -> palette.borderSubtle
                },
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .then(if (playFocusRequester != null) Modifier.focusRequester(playFocusRequester) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .clickable(onClick = onPlay),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isBestMatch && !ranked.isCam) {
                    HubBadge(
                        text = "#1 Best",
                        tint = Color(0x387CE8A8),
                        borderTint = Color(0x887CE8A8),
                        textColor = HubTokens.AccentSuccess
                    )
                } else if (!ranked.isCam) {
                    HubBadge(
                        text = "#$rankIndex",
                        tint = Color(0x20FFFFFF),
                        textColor = HubTokens.TextSecondary
                    )
                }
                if (ranked.isCam) {
                    HubBadge(
                        text = "⚠ CAM",
                        tint = Color(0x44FF5A5A),
                        borderTint = HubTokens.AccentDanger.copy(alpha = 0.85f),
                        textColor = HubTokens.AccentDanger
                    )
                }
                Text(
                    text = headline,
                    color = when {
                        ranked.isCam -> HubTokens.AccentDanger
                        isDvOnly && !tvSupportsDolbyVision -> HubTokens.AccentWarn
                        else -> palette.textPrimary
                    },
                    fontSize = 15.sp,
                    fontWeight = if (focused || isBestMatch) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isRemux) {
                    HubBadge(
                        text = "REMUX",
                        tint = Color(0x287DD3FC),
                        textColor = Color(0xFF7DD3FC)
                    )
                }
                if (isUpscale) {
                    HubBadge(
                        text = "AI Upscale",
                        tint = Color(0x33FBBF24),
                        textColor = HubTokens.AccentWarn
                    )
                }
                s.audioTag?.takeIf { it.isNotBlank() }?.let { HubBadge(text = it) }
                if (isDvOnly && !tvSupportsDolbyVision) {
                    HubBadge(
                        text = "DV Only",
                        tint = Color(0x33FF7B7B),
                        textColor = HubTokens.AccentDanger
                    )
                }
            }
            Text(
                text = cleanFileLine.ifBlank { " " },
                color = if (focused || isBestMatch) palette.textMuted else palette.textMuted.copy(alpha = 0.65f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.height(16.dp)
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.widthIn(min = 84.dp)
            ) {
                if (sizeStr.isNotBlank()) {
                    Text(
                        text = sizeStr,
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                val metaSub = listOfNotNull(
                    s.source.takeIf { it.isNotBlank() },
                    s.seeders?.let { "$it seeds" }
                ).joinToString(" · ")
                if (metaSub.isNotBlank()) {
                    Text(
                        text = metaSub,
                        color = palette.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
            if (onOrder != null) {
                HubGlassPill(
                    label = "Order",
                    icon = Icons.Rounded.CloudDownload,
                    onClick = onOrder
                )
            }
        }
    }
}

@Composable
private fun EpisodeCard(
    episode: TvEpisodeMeta,
    selected: Boolean,
    progress: WatchProgressEntry?,
    onClick: () -> Unit,
    onFocused: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val isWatched = progress?.isCompleted == true
    val fraction = progress?.takeIf { !it.isCompleted && it.progressPercent > 2f }?.let { it.progressPercent / 100f }

    Column(
        modifier = Modifier
            .width(236.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) HubTokens.GlassFillFocused else HubTokens.GlassFill)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) HubTokens.GlassBorderFocused else if (selected) Color(0x88FFFFFF) else HubTokens.GlassBorder,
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
                .background(HubTokens.BgSurface)
        ) {
            val stillRequest = rememberOptimizedImageRequest(
                context = LocalContext.current,
                url = episode.stillUrl("w300"),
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
                    text = "E${episode.episodeNumber}",
                    tint = Color(0xCC0D1017)
                )
            }
            if (isWatched) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    HubBadge(
                        text = "✓ WATCHED",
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
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (episode.overview.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = episode.overview,
                    color = HubTokens.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
