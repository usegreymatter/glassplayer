package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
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
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchlistItem
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.versions.AvailabilityResolver
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.VersionMapper
import com.glassplayer.tv.hub.versions.LocalVersionsSidePadding
import com.glassplayer.tv.hub.versions.VersionsBack
import com.glassplayer.tv.hub.versions.versionsBack
import com.glassplayer.tv.hub.versions.versionsPanelItems
import com.glassplayer.tv.hub.versions.versionsSafeContentPadding
import com.glassplayer.tv.hub.versions.wholeBoundsIntoView
import com.glassplayer.tv.hub.versions.VersionsStyle
import com.glassplayer.tv.hub.versions.VersionsText
import com.glassplayer.tv.hub.versions.rememberVersionsEnv
import com.glassplayer.tv.hub.versions.rememberVersionsPanel
import com.glassplayer.tv.hub.focus.DetailFocusPolicy
import com.glassplayer.tv.hub.focus.DetailStart
import com.glassplayer.tv.hub.focus.SourcesOutcome
import com.glassplayer.tv.hub.focus.SourcesWait
import com.glassplayer.tv.hub.focus.focusSources
import com.glassplayer.tv.hub.focus.rememberFocusIntentOwner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** The most a "focus Versions" intent waits for the sources to arrive; the D-pad or another intent ends it sooner. */
private const val SOURCES_WAIT_MS = 10_000L
private val DPAD_KEYS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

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
    var showOrderQrModal by remember(kidsHides(KidsFeature.PHONE_ORDER)) { mutableStateOf(false) }
    var showEndingModal by remember { mutableStateOf(false) }
    var endingSpoilerConfirmed by remember { mutableStateOf(false) }
    val playFocus = remember { FocusRequester() }
    val morePillFocus = remember { FocusRequester() }
    val detailListState = rememberLazyListState()
    // Back from the player: reopen Versions on the copy that was playing.
    val returnVersion = remember(meta.tmdbId) { returnFocus.take("versions:${meta.tmdbId}") }
    var pendingSourceFocus by remember(meta.tmdbId, focusSourcesOnOpen) {
        mutableStateOf(focusSourcesOnOpen || returnVersion != null)
    }
    var showSources by remember(meta.tmdbId, focusSourcesOnOpen) {
        mutableStateOf(focusSourcesOnOpen || returnVersion != null)
    }

    // The ONE focus owner of this page: initial Play, restore-after-modal/Back and Versions focus all go through it,
    // newest intent wins, so a late request can never take focus back from a newer one.
    val focusOwner = rememberFocusIntentOwner()
    val sourcesRequested = focusSourcesOnOpen || returnVersion != null
    // The ONE way the viewer closes Versions: the in-flight focusSources intent lives on focusOwner (it outlives the
    // effect that started it), so closing must cancel it or late streams focus a section that is no longer shown.
    fun closeSources() { pendingSourceFocus = false; focusOwner.cancel(); showSources = false }
    LaunchedEffect(meta.tmdbId) {
        showMoreModal = false
        showOrderQrModal = false
        showEndingModal = false
        endingSpoilerConfirmed = false
        // Opening on Versions never asks for Play first: that request raced the Versions scroll and focus.
        if (DetailFocusPolicy.start(sourcesRequested) == DetailStart.PLAY) focusOwner.request(playFocus)
    }

    var wasResolvingStream by remember(meta.tmdbId) { mutableStateOf(false) }
    LaunchedEffect(state.isResolvingStream) {
        if (state.isResolvingStream) {
            wasResolvingStream = true
            focusOwner.request(playFocus)
        } else if (wasResolvingStream) {
            wasResolvingStream = false
            focusOwner.request(playFocus)
        }
    }

    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    val context = LocalContext.current

    val activeEpisode = if (meta.isTv) state.selectedEpisode else null
    val playLabel = detailPlayLabel(resumeEntry, activeEpisode)
    val showRecapModal = state.isLoadingRecap || state.recapBullets != null || !state.recapError.isNullOrBlank()
    val anyModalOpen = showMoreModal || showOrderQrModal || showRecapModal || showEndingModal
    val firstOrderableStream = state.rankedStreams.firstOrNull { it.stream.infoHash.isNotBlank() }
    // ONE versions model (shared with the in-player sheet): same VersionItem list, same availability resolver.
    val versionsEnv = rememberVersionsEnv()
    val versionsStyle = VersionsStyle.hub(hubThemePalette(LocalHubThemeMode.current))
    val versionItems = remember(state.rankedStreams, versionsEnv, meta.runtimeMin) {
        VersionMapper.fromRankedList(
            sortVersionsInstantFirst(state.rankedStreams), versionsEnv.caps,
            runtimeMin = meta.runtimeMin, // same scoring input as the in-player sheet
            preferArabic = versionsEnv.lang == LabelLang.AR
        ).distinctBy { it.id }
    }
    val rankedByVersionId = remember(state.rankedStreams) {
        HashMap<String, RankedStream>().also { m -> state.rankedStreams.forEach { m.putIfAbsent(rankedSourceId(it), it) } }
    }
    // Version rows are items of the page list itself (a nested list made two scrollers answer one focus move).
    val hasTopRow = isCompact || meta.providers.isNotEmpty()
    val sourcesHeaderIndex = if (hasTopRow) 2 else 1
    val versionsPanel = rememberVersionsPanel(
        items = versionItems, env = versionsEnv, style = versionsStyle, listState = detailListState,
        resetKey = meta.tmdbId, focusId = returnVersion, hostStartIndex = sourcesHeaderIndex + 1,
        focusOwner = focusOwner,
        onPlay = { v ->
            rankedByVersionId[v.id]?.let {
                returnFocus.save("versions:${meta.tmdbId}", v.id)
                onPlayStream(meta, it, activeEpisode?.seasonNumber, activeEpisode?.episodeNumber, activeEpisode?.title)
            }
        },
        onOrder = { v ->
            rankedByVersionId[v.id]?.let { r ->
                // No info hash (a caching proxy link) cannot be ordered: playing it starts the caching itself.
                if (AvailabilityResolver.canOrder(r.stream)) onOrderUncachedStream(r)
                else onPlayStream(meta, r, activeEpisode?.seasonNumber, activeEpisode?.episodeNumber, activeEpisode?.title)
            }
        }
    )
    // Versions focus is ONE intent per explicit open: it scrolls to the section once and waits for the sources to settle
    // (state flips are re-reads, not re-scrolls), until the viewer presses a D-pad key or another intent supersedes it.
    val latestState by rememberUpdatedState(state)
    val latestPanel by rememberUpdatedState(versionsPanel)
    val latestShowSources by rememberUpdatedState(showSources)
    LaunchedEffect(meta.tmdbId, showSources, pendingSourceFocus) {
        if (!(pendingSourceFocus && showSources)) return@LaunchedEffect
        focusOwner.request {
            val outcome = focusSources(
                scrollToSection = { runCatching { detailListState.scrollToItem(index = sourcesHeaderIndex) } },
                awaitSettled = {
                    withTimeoutOrNull(SOURCES_WAIT_MS) {
                        snapshotFlow {
                            val s = latestState
                            DetailFocusPolicy.sourcesWait(
                                s.rankedStreams.isNotEmpty(), s.isLoadingDetails, s.isLoadingStreams,
                                s.details != null, meta.isTv, s.seasonEpisodes.isNotEmpty()
                            )
                        }.first { it != SourcesWait.PENDING }
                    } ?: SourcesWait.SETTLED_EMPTY
                },
                // The panel waits until its entry row is attached (rows compose a frame later).
                // Re-checks the section is still open: it may have been closed while the intent waited on the streams.
                focusEntry = { intent ->
                    yield()
                    if (DetailFocusPolicy.mayFocusSourcesEntry(latestShowSources)) latestPanel.focusEntryIn(intent)
                }
            )
            if (outcome != SourcesOutcome.SUPERSEDED) pendingSourceFocus = false
        }
    }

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
            focusOwner.request(morePillFocus)
        }
    }

    // The one Back owner for Versions: collapse an opened-up list, else close the section and return to its pill.
    val versionsPillFocus = remember { FocusRequester() }
    val back = versionsBack(showSources, !hasConfiguredAddons, versionItems.isNotEmpty() && versionsPanel.canCollapse)
    BackHandler(enabled = back != VersionsBack.NOT_HANDLED && !anyModalOpen && !state.isResolvingStream) {
        if (back == VersionsBack.COLLAPSE) {
            versionsPanel.collapseOnBack()
        } else {
            pendingSourceFocus = false // synchronously: a late streams arrival must not re-focus a row about to unmount
            focusOwner.request {
                try {
                    // Focus moves to the pill (scrolled back into composition) BEFORE the panel goes, so it is never lost.
                    runCatching { detailListState.scrollToItem(index = 0) }
                    focus(versionsPillFocus)
                } finally {
                    showSources = false
                }
            }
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

    // Section rows run to the screen edges and pad themselves; every other item gets the same side inset.
    val sidePad = tvSafeHorizontal(if (isCompact) 16.dp else HubSafeArea.Horizontal)
    val sideInset = Modifier.padding(start = sidePad, end = sidePad)

    CompositionLocalProvider(LocalHubFlatPills provides true, LocalVersionsSidePadding provides sidePad) { Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasColor)
            .onPreviewKeyEvent { keyEvent ->
                // The viewer took the D-pad: a Versions focus still waiting for streams must not pull focus back later.
                if (pendingSourceFocus && keyEvent.type == KeyEventType.KeyDown && keyEvent.key in DPAD_KEYS) {
                    pendingSourceFocus = false
                    focusOwner.cancel()
                }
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

        DetailScrollHost(
            state = detailListState,
            contentPadding = versionsSafeContentPadding(vertical = if (isCompact) 18.dp else 28.dp),
            rowOwner = "${meta.mediaType}_${meta.tmdbId}"
        ) {
            val sectionGap = Modifier.padding(top = 14.dp)
            val versionsShown = (showSources || !hasConfiguredAddons) && versionItems.isNotEmpty()
            // UP from the first row under the versions goes to the last version row.
            val upToVersions: (() -> Boolean)? = if (versionsShown) ({ versionsPanel.focusLast() }) else null

            // Compact phone circular frosted glass Back button (hidden on TV) + minimal provider label
            if (hasTopRow) {
                item(key = "detail_top") {
                    Row(
                        modifier = sideInset.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (isCompact) {
                            DetailCompactGlassBackButton(onClick = onBack, modifier = Modifier.reach("back"))
                        }
                        if (meta.providers.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.detail_available_on, meta.providers.take(3).joinToString(com.glassplayer.tv.hub.versions.listSeparator(com.glassplayer.tv.hub.versions.rememberLabelLang())) { it.displayName }),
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
                            .clip(HubShape.Card)
                            .background(palette.surface)
                            .border(HubStroke.Hairline, palette.borderSubtle, HubShape.Card)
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
                        val metaLine = detailMetaLine(meta)
                        val isInTheaters = state.details?.isInTheaters == true
                        if (metaLine.isNotBlank() || isInTheaters) {
                            Spacer(modifier = Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (metaLine.isNotBlank()) {
                                    Text(
                                        text = metaLine,
                                        style = contentStyle(),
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
                                            .clip(HubShape.Pill)
                                            .background(warnColor.copy(alpha = if (palette.isLight) 0.14f else 0.16f))
                                            .border(
                                                width = HubStroke.Hairline,
                                                color = warnColor.copy(alpha = if (palette.isLight) 0.42f else 0.45f),
                                                shape = HubShape.Pill
                                            )
                                            .padding(horizontal = 10.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.detail_in_theaters),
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
                                style = contentStyle(),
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
                            val trailerKey = state.details?.trailerYoutubeKey?.takeIf { it.isNotBlank() }
                            val slots = detailActionSlots(trailerKey, resumeEntry != null && onStartOver != null, state.isResolvingStream)
                            slots.forEach { slot ->
                                androidx.compose.runtime.key<Unit>(slot.action) {
                                    when (slot.action) {
                                        DetailAction.PLAY -> if (state.isResolvingStream) {
                                            HubGlassPill(
                                                label = stringResource(R.string.profile_cancel),
                                                icon = Icons.Rounded.Close,
                                                selected = true,
                                                accentBorder = dangerColor.copy(alpha = 0.85f),
                                                onClick = onCancelSmartPlay,
                                                modifier = Modifier.focusRequester(playFocus).reach("play_cancel")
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
                                                    .reach("play")
                                                    .onFocusChanged { onPlayFocused?.invoke(it.isFocused) }
                                            )
                                        }

                                        DetailAction.VERSIONS -> HubGlassPill(
                                            label = if (state.rankedStreams.isEmpty()) stringResource(R.string.detail_versions)
                                                else stringResource(R.string.detail_versions_count, com.glassplayer.tv.hub.versions.rememberCountText(state.rankedStreams.size)),
                                            icon = Icons.Rounded.Tune,
                                            selected = showSources,
                                            modifier = Modifier.focusRequester(versionsPillFocus).reach("versions"),
                                            onClick = {
                                                if (showSources) closeSources() else {
                                                    showSources = true
                                                    pendingSourceFocus = true
                                                }
                                            }
                                        )

                                        DetailAction.MY_LIST -> HubGlassPill(
                                            label = stringResource(if (state.isInWatchlist) R.string.detail_in_my_list else R.string.detail_my_list),
                                            icon = if (state.isInWatchlist) Icons.Rounded.Bookmark else Icons.Rounded.Add,
                                            selected = state.isInWatchlist,
                                            modifier = Modifier.reach("my_list"),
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

                                        DetailAction.TRAILER -> HubGlassPill(
                                            label = stringResource(R.string.detail_trailer),
                                            icon = Icons.Rounded.Movie,
                                            enabled = slot.enabled,
                                            onClick = { trailerKey?.let { openTrailer(context, it) } }
                                        )

                                        DetailAction.MORE -> HubGlassPill(
                                            label = stringResource(R.string.detail_more),
                                            icon = Icons.Rounded.MoreHoriz,
                                            selected = showMoreModal,
                                            onClick = { showMoreModal = true },
                                            modifier = Modifier.focusRequester(morePillFocus).reach("more")
                                        )

                                        DetailAction.START_OVER -> if (onStartOver != null) {
                                            DetailStartOverPill(onStartOver)
                                        } else Unit
                                    }
                                }
                            }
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
                                    text = stringResource(R.string.detail_press_back_cancel, state.resolvingStatus.orEmpty()),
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
                                        stringResource(R.string.detail_cloud_not_ready)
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
                                            label = stringResource(if (state.isOrderingStream) R.string.detail_cloud_downloading else R.string.detail_cloud_download),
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

                Box((if (hasTopRow) sectionGap else Modifier).then(sideInset)) {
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
                            // Focus scrolling targets the whole hero, so focusing Play never pushes the title art off-screen.
                            modifier = Modifier.fillMaxWidth().wholeBoundsIntoView(),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            heroPoster()
                            heroMetaAndActions(Modifier.weight(1f))
                        }
                    }
                }
            }

            // Available Versions: the shared panel (3 "For this TV" picks by default, grouped full list on demand)
            if (showSources || !hasConfiguredAddons) {
            item(key = "stream_picker_header") {
                HubSectionHeader(
                    title = VersionsText.title(versionsEnv.lang),
                    modifier = sectionGap,
                    // Counts come from the same availability resolver as every row (never "Instant" next to "Needs Download").
                    count = VersionsText.headerSummary(versionItems, versionsEnv.lang).takeIf { it.isNotBlank() },
                    sidePadding = sidePad,
                    accessory = {
                        if (state.isLoadingStreams) {
                            CircularProgressIndicator(
                                color = palette.textPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                )
            }
            if (state.rankedStreams.isEmpty() && !state.isLoadingStreams) {
                item(key = "no_streams") {
                    Box(sectionGap.then(sideInset)) {
                        DetailNoStreams(hasConfiguredAddons, onRetryStreams, onOpenSettings) {
                            onEnsureLanServer()
                            showOrderQrModal = true
                        }
                    }
                }
            } else if (versionItems.isNotEmpty()) {
                versionsPanelItems(versionsPanel)
            }
            }

            // TV Show Season & Episode Picker
            val seasons = state.details?.seasons?.filter { it.seasonNumber > 0 }.orEmpty()
            if (meta.isTv && seasons.isNotEmpty()) {
                item(key = "tv_seasons") {
                    Box(sectionGap) { DetailSeasonsSection(
                        onUp = upToVersions,
                        seasons = seasons,
                        selectedSeason = state.selectedSeason,
                        seasonEpisodes = state.seasonEpisodes,
                        selectedEpisode = state.selectedEpisode,
                        episodeProgressMap = state.episodeProgressMap,
                        onSelectSeason = onSelectSeason,
                        onSelectEpisode = onSelectEpisode,
                        onPlayEpisode = { ep ->
                            onSmartPlay(meta, ep.seasonNumber, ep.episodeNumber, ep.title)
                        },
                        sidePadding = sidePad
                    ) }
                }
            }
            // UP out of the first row under the versions goes to the last version row: rows run in screen order
            // (seasons, cast, collection, similar) and only the first one present takes [upToVersions].
            val hasSeasonsRow = meta.isTv && seasons.isNotEmpty()

            // Cast & Director Row (above Similar Titles)
            val castList = state.details?.cast.orEmpty()
            val directorName = state.details?.director?.takeIf { it.isNotBlank() }
            // While the full TMDB payload is still loading, hold each section's slot with a calm
            // skeleton (same item key) so the page does not pop in all at once.
            val detailsPending = state.isLoadingDetails && state.details == null
            val hasCastRow = castList.isNotEmpty() && castHasAnyPhoto(castList)
            if (detailsPending) {
                item(key = "cast_row") {
                    Box(sectionGap) { DetailSectionSkeleton(title = stringResource(R.string.detail_cast), round = true, sidePadding = sidePad) }
                }
            }
            if (castList.isNotEmpty() || directorName != null) {
                item(key = "cast_row") {
                    Box(sectionGap) {
                        DetailCastSection(
                            castList = castList,
                            directorName = directorName,
                            onOpenPersonCredits = onOpenPersonCredits,
                            sidePadding = sidePad,
                            onUp = upToVersions.takeIf { !hasSeasonsRow }
                        )
                    }
                }
            }

            // Franchise / Collection Row (chronological, below Cast so its late arrival never moves the cast)
            val hasCollectionRow = collectionInfo != null && collectionInfo.parts.size > 1
            if (collectionInfo != null && collectionInfo.parts.size > 1) {
                item(key = "collection_row") {
                    Box(sectionGap) {
                        DetailCollectionSection(
                            collectionInfo = collectionInfo,
                            currentTmdbId = meta.tmdbId,
                            onOpenPart = onOpenSimilar,
                            sidePadding = sidePad,
                            onUp = upToVersions.takeIf { !hasSeasonsRow && !hasCastRow }
                        )
                    }
                }
            }

            // Similar / Recommended Row
            val similarList = (state.details?.recommendations.orEmpty() + state.details?.similar.orEmpty())
                .distinctBy { it.tmdbId }
                .take(16)
            if (detailsPending) {
                item(key = "similar_row") {
                    Box(sectionGap) { DetailSectionSkeleton(title = stringResource(R.string.detail_more_like_this), round = false, sidePadding = sidePad) }
                }
            }
            if (similarList.isNotEmpty()) {
                item(key = "similar_row") {
                    Box(sectionGap) {
                        DetailSimilarSection(
                            similarList = similarList,
                            onOpenSimilar = onOpenSimilar,
                            sidePadding = sidePad,
                            onUp = upToVersions.takeIf { !hasSeasonsRow && !hasCastRow && !hasCollectionRow }
                        )
                    }
                }
            }
        }

        // Compact Dark-Glass More Actions Modal
        if (showMoreModal) {
            MoreActionsModal(
                title = meta.title,
                hasOpenAiKey = hasOpenAiKey,
                hasHomeCacheServer = hasHomeCacheServer && !kidsHides(KidsFeature.HOME_CACHE),
                showRadarPill = showRadarPill && !kidsHides(KidsFeature.RADAR),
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
        if (showOrderQrModal && !kidsHides(KidsFeature.PHONE_ORDER)) {
            OrderMagnetQrModal(
                lanServerUrl = lanServerUrl,
                lanServerError = lanServerError,
                titleHint = if (meta.isTv && activeEpisode != null) {
                    stringResource(R.string.detail_title_episode, meta.title, activeEpisode.seasonNumber, activeEpisode.episodeNumber)
                } else meta.title,
                queryTitle = meta.title,
                queryYear = meta.year,
                onDismiss = { showOrderQrModal = false }
            )
        }
    } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DetailStreamRecoveryPills(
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
                label = stringResource(R.string.detail_retry_streams),
                icon = Icons.Rounded.Refresh,
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp,
                onClick = onRetryStreams
            )
        }
        if (!hasConfiguredAddons && onOpenSettings != null) {
            HubGlassPill(
                label = stringResource(R.string.detail_open_settings),
                icon = Icons.Rounded.Settings,
                horizontalPadding = 14.dp,
                verticalPadding = 8.dp,
                onClick = onOpenSettings
            )
        }
        if (!kidsHides(KidsFeature.PHONE_ORDER)) HubGlassPill(
            label = stringResource(R.string.detail_paste_magnet),
            icon = Icons.Rounded.QrCode2,
            horizontalPadding = 14.dp,
            verticalPadding = 8.dp,
            onClick = onPasteMagnetQr
        )
    }
}
