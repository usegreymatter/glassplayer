package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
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
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.data.TvSeasonSummary
import com.glassplayer.tv.hub.data.WatchProgressEntry
import java.util.Locale

private val STREAM_CACHED_INSTANT_REGEX = Regex(
    "(?i)(?:\\[?(?:RD|AD|PM|TB|DL|EN)\\+\\]?|⚡|\\bcached\\b|\\binstant\\b)"
)

internal fun isLikelyCachedOrDirect(ranked: RankedStream): Boolean {
    val s = ranked.stream
    if (StreamRanker.isExplicitlyUncachedProxy(s)) return false
    if (!s.directUrl.isNullOrBlank()) return true
    return STREAM_CACHED_INSTANT_REGEX.containsMatchIn("${s.title} ${s.source}")
}

internal fun sortVersionsInstantFirst(rankedStreams: List<RankedStream>): List<RankedStream> {
    if (rankedStreams.size <= 1) return rankedStreams
    val (instant, needsDownload) = rankedStreams.partition { isLikelyCachedOrDirect(it) }
    return instant + needsDownload
}

internal data class PlainQualityPick(
    val tierLabel: String,
    val summary: String,
    val ranked: RankedStream,
    val estimatedMbps: Int?,
    val wifiAdvice: String?,
    val isWifiWarning: Boolean
)

private fun streamIdentityKey(ranked: RankedStream): String {
    val s = ranked.stream
    return "${s.infoHash.lowercase(Locale.US)}|${s.directUrl.orEmpty()}|${s.fileIdx ?: -1}|${s.title}"
}

private fun plainAudioPhrase(ranked: RankedStream): String? {
    val text = listOfNotNull(ranked.stream.audioTag, ranked.stream.title, ranked.stream.filename)
        .joinToString(" ")
    return when {
        text.contains("Atmos", ignoreCase = true) ||
            text.contains("TrueHD", ignoreCase = true) ||
            text.contains("DTS-HD", ignoreCase = true) ||
            text.contains("DTS:X", ignoreCase = true) -> "Cinema Sound"
        text.contains("DDP", ignoreCase = true) ||
            text.contains("DD+", ignoreCase = true) ||
            text.contains("EAC3", ignoreCase = true) ||
            text.contains("DTS", ignoreCase = true) ||
            text.contains("5.1") ||
            text.contains("7.1") -> "Surround Sound"
        else -> null
    }
}

private fun plainResolutionPhrase(ranked: RankedStream): String = when (ranked.stream.resolution?.lowercase(Locale.US)) {
    "2160p", "4k" -> "Ultra-Sharp 4K"
    "1080p" -> "Crisp 1080p HD"
    "720p" -> "Clean 720p HD"
    else -> "Standard HD"
}

internal fun buildPlainQualityPicks(
    rankedStreams: List<RankedStream>,
    measuredWifiMbps: Int
): List<PlainQualityPick> {
    if (rankedStreams.isEmpty()) return emptyList()
    val cleanStreams = sortVersionsInstantFirst(
        rankedStreams.filterNot { it.isCam }.ifEmpty { rankedStreams }
    )
    val gb16 = 16L * 1024L * 1024L * 1024L
    val gb5 = 5L * 1024L * 1024L * 1024L

    val rawPicks = mutableListOf<Triple<String, String, RankedStream>>()
    val usedKeys = HashSet<String>()

    // 1. Best Picture: highest-scoring stream
    val best = cleanStreams.first()
    usedKeys += streamIdentityKey(best)
    val bestRes = plainResolutionPhrase(best)
    val bestAudio = plainAudioPhrase(best)
    val bestSummary = listOfNotNull(bestRes, bestAudio).joinToString(" · ")
    rawPicks += Triple("Best Picture", bestSummary, best)

    // 2. Balanced: mid-size 4K / high-1080p stream (<= 16 GB), distinct from Best Picture
    val balancedCandidates = cleanStreams.filter { candidate ->
        streamIdentityKey(candidate) !in usedKeys &&
            candidate.stream.sizeBytes?.let { it in 1L..gb16 } == true
    }
    val balanced = balancedCandidates.firstOrNull {
        it.stream.resolution.equals("2160p", ignoreCase = true) ||
            it.stream.resolution.equals("4k", ignoreCase = true)
    } ?: balancedCandidates.firstOrNull {
        it.stream.resolution.equals("1080p", ignoreCase = true)
    } ?: balancedCandidates.firstOrNull()

    if (balanced != null) {
        usedKeys += streamIdentityKey(balanced)
        val is4k = balanced.stream.resolution.equals("2160p", ignoreCase = true) ||
            balanced.stream.resolution.equals("4k", ignoreCase = true)
        val balancedSummary = if (is4k) "Sharp 4K · Smooth Streaming" else "Crisp HD · Smooth Streaming"
        rawPicks += Triple("Balanced", balancedSummary, balanced)
    }

    // 3. Fastest Load: lightest clean HD/1080p stream (<= 5 GB), distinct from above
    val fastCandidates = cleanStreams.filter { candidate ->
        streamIdentityKey(candidate) !in usedKeys &&
            candidate.stream.sizeBytes?.let { it in 1L..gb5 } == true
    }
    val fastest = fastCandidates
        .filter {
            val r = it.stream.resolution?.lowercase(Locale.US)
            r == "1080p" || r == "720p"
        }
        .minByOrNull { it.stream.sizeBytes ?: Long.MAX_VALUE }
        ?: fastCandidates.minByOrNull { it.stream.sizeBytes ?: Long.MAX_VALUE }

    if (fastest != null) {
        usedKeys += streamIdentityKey(fastest)
        rawPicks += Triple("Fastest Load", "Crisp HD · Works on Any Wi-Fi", fastest)
    }

    val safeThresholdMbps = if (measuredWifiMbps > 0) (measuredWifiMbps * 0.7).toInt().coerceAtLeast(1) else 0
    var recommendedAssigned = false

    return rawPicks.map { (tier, summary, ranked) ->
        val estMbps = ranked.stream.sizeBytes
            ?.takeIf { it > 0L }
            ?.let { ((it * 8L) / (7200L * 1_000_000L)).toInt().coerceAtLeast(1) }
        val exceedsWifi = measuredWifiMbps > 0 && estMbps != null && estMbps > safeThresholdMbps
        val advice = when {
            measuredWifiMbps <= 0 -> null
            exceedsWifi -> "May buffer on this Wi-Fi"
            !recommendedAssigned -> {
                recommendedAssigned = true
                "Best for your Wi-Fi"
            }
            else -> null
        }
        PlainQualityPick(
            tierLabel = tier,
            summary = summary,
            ranked = ranked,
            estimatedMbps = estMbps,
            wifiAdvice = advice,
            isWifiWarning = exceedsWifi
        )
    }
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
    onPlayEpisode: (TvEpisodeMeta) -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Seasons & Episodes",
            color = palette.textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(seasons, key = { it.seasonNumber }) { s ->
                HubGlassPill(
                    label = "Season ${s.seasonNumber}",
                    selected = s.seasonNumber == selectedSeason,
                    onClick = { onSelectSeason(s.seasonNumber) }
                )
            }
        }
        if (seasonEpisodes.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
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
                        onFocused = { onSelectEpisode(ep, 350L) }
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
    onOpenPart: (MediaItemMeta) -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Part of ${collectionInfo.name}",
                color = palette.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
            HubBadge(
                text = "${collectionInfo.parts.size} Films",
                tint = palette.pillSelectedFill,
                borderTint = palette.borderSubtle,
                textColor = palette.textSecondary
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
                val isCurrent = part.tmdbId == currentTmdbId
                HubPosterCard(
                    title = part.title,
                    subtitle = part.year?.toString().orEmpty(),
                    posterUrl = part.posterUrl("w500"),
                    badge = if (isCurrent) "CURRENT" else null,
                    badgeTint = if (isCurrent) Color(0xE00E2418) else Color(0xCC0D1017),
                    badgeBorderTint = if (isCurrent) HubTokens.AccentSuccess.copy(alpha = 0.85f) else Color(0x66FFFFFF),
                    badgeTextColor = if (isCurrent) HubTokens.AccentSuccess else Color.White,
                    onClick = {
                        if (!isCurrent) onOpenPart(part)
                    }
                )
            }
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
                    CastMemberCard(
                        person = person,
                        onClick = { onOpenPersonCredits(person) }
                    )
                }
            }
        }
    }
}

@Composable
internal fun DetailSimilarSection(
    similarList: List<MediaItemMeta>,
    onOpenSimilar: (MediaItemMeta) -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = "Similar Titles",
            color = palette.textPrimary,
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
                    posterUrl = sim.posterUrl("w500"),
                    onClick = { onOpenSimilar(sim) }
                )
            }
        }
    }
}

@Composable
internal fun PlainQualityPickCard(
    pick: PlainQualityPick,
    isBestPick: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    var focused by remember { mutableStateOf(false) }

    val sizeStr = remember(pick.ranked.stream.sizeBytes) {
        formatFileSize(pick.ranked.stream.sizeBytes)
    }
    val bg = when {
        focused -> palette.focusFill
        isBestPick -> successColor.copy(alpha = if (palette.isLight) 0.12f else 0.14f)
        else -> palette.surface.copy(alpha = 0.92f)
    }
    val borderColor = when {
        focused -> palette.focusFill
        isBestPick -> successColor.copy(alpha = 0.55f)
        else -> palette.borderSubtle
    }
    val primaryText = if (focused) palette.focusText else palette.textPrimary
    val secondaryText = if (focused) palette.focusText.copy(alpha = 0.82f) else palette.textSecondary
    val mutedText = if (focused) palette.focusText.copy(alpha = 0.72f) else palette.textMuted

    Column(
        modifier = modifier
            .width(236.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = pick.tierLabel,
                color = primaryText,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (sizeStr.isNotBlank()) {
                Text(
                    text = sizeStr,
                    color = mutedText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        Text(
            text = pick.summary,
            color = secondaryText,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        val advice = pick.wifiAdvice
        if (advice != null) {
            val pillColor = if (pick.isWifiWarning) warnColor else successColor
            HubBadge(
                text = advice,
                tint = if (focused) palette.focusText.copy(alpha = 0.14f) else pillColor.copy(alpha = 0.16f),
                borderTint = if (focused) palette.focusText.copy(alpha = 0.35f) else pillColor.copy(alpha = 0.45f),
                textColor = if (focused) palette.focusText else pillColor
            )
        } else {
            val metaHint = listOfNotNull(
                pick.ranked.stream.hdrTag?.takeIf { it.isNotBlank() },
                pick.ranked.stream.audioTag?.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            if (metaHint.isNotBlank()) {
                Text(
                    text = metaHint,
                    color = mutedText,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun AllVersionsToggleCard(
    totalCount: Int,
    onClick: () -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val bg = if (focused) palette.focusFill else palette.pillFill
    val borderColor = if (focused) palette.focusFill else palette.borderSubtle
    val primaryText = if (focused) palette.focusText else palette.textPrimary
    val mutedText = if (focused) palette.focusText.copy(alpha = 0.75f) else palette.textMuted

    Column(
        modifier = Modifier
            .width(196.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Tune,
            contentDescription = null,
            tint = primaryText,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = "All $totalCount Versions →",
            color = primaryText,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "Instant first · full list & sizes",
            color = mutedText,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
    LaunchedEffect(Unit) { runCatching { firstItemFocus.requestFocus() } }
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
                        text = "More Actions",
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
                    label = "Catch Me Up",
                    subtitle = "Spoiler-free AI recap",
                    icon = Icons.Rounded.AutoAwesome,
                    iconTint = warnColor,
                    onClick = onCatchMeUp,
                    modifier = Modifier.focusRequester(firstItemFocus)
                )
                MoreActionRow(
                    label = "Explain Ending",
                    subtitle = "Spoiler-gated plot breakdown",
                    icon = Icons.Rounded.Psychology,
                    iconTint = warnColor,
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
                    iconTint = successColor,
                    accentBorder = successColor.copy(alpha = 0.55f),
                    onClick = onPreloadToHomeServer
                )
            }

            if (showRadarPill) {
                MoreActionRow(
                    label = if (isOnRadar) "Watching 4K ✓" else "Watch for 4K",
                    subtitle = if (isOnRadar) "Monitoring for a 4K release" else "Alert when a 4K release appears",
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
                    label = if (isOrderingStream) "Queueing..." else "Queue Best to RD",
                    subtitle = "Send top source to Real-Debrid",
                    icon = Icons.Rounded.CloudDownload,
                    iconTint = warnColor,
                    accentBorder = warnColor.copy(alpha = 0.55f),
                    onClick = onQueueBestToRd
                )
            }

            MoreActionRow(
                label = "Hide from Discovery",
                subtitle = "Remove from home & recommendations",
                icon = Icons.Rounded.VisibilityOff,
                iconTint = palette.textSecondary,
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
                        text = "Catch Me Up · $title",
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
                            text = "Generating spoiler-free recap...",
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
                label = "Close",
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
                        text = "Explain Ending · $title",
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
                    text = "Spoiler Warning: This AI breakdown reveals the ending, key twists, and thematic meaning of $title.",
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
                        label = "Contains Spoilers — Reveal Ending Breakdown",
                        icon = Icons.Rounded.Visibility,
                        selected = true,
                        accentBorder = warnColor.copy(alpha = 0.85f),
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
                                color = palette.textPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Analyzing ending...",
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
        modifier = Modifier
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StreamRowCard(
    rankIndex: Int = 1,
    ranked: RankedStream,
    isBestMatch: Boolean = false,
    tvSupportsDolbyVision: Boolean = false,
    playFocusRequester: FocusRequester? = null,
    onPlay: () -> Unit,
    onOrder: (() -> Unit)?
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val infoColor = if (palette.isLight) Color(0xFF0369A1) else Color(0xFF7DD3FC)
    var focused by remember { mutableStateOf(false) }
    val s = ranked.stream
    val isDvOnly = s.hdrTag.equals("DV", ignoreCase = true)
    val isInstant = remember(ranked) { isLikelyCachedOrDirect(ranked) }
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
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isBestMatch && !ranked.isCam) {
                    HubBadge(
                        text = "#1 Best",
                        tint = successColor.copy(alpha = 0.18f),
                        borderTint = successColor.copy(alpha = 0.55f),
                        textColor = successColor
                    )
                } else if (!ranked.isCam) {
                    HubBadge(
                        text = "#$rankIndex",
                        tint = palette.pillSelectedFill,
                        borderTint = palette.borderSubtle,
                        textColor = palette.textSecondary
                    )
                }
                if (ranked.isCam) {
                    HubBadge(
                        text = "⚠ CAM",
                        tint = dangerColor.copy(alpha = 0.18f),
                        borderTint = dangerColor.copy(alpha = 0.65f),
                        textColor = dangerColor
                    )
                }
                Text(
                    text = headline,
                    color = when {
                        ranked.isCam -> dangerColor
                        isDvOnly && !tvSupportsDolbyVision -> warnColor
                        else -> palette.textPrimary
                    },
                    fontSize = 15.sp,
                    fontWeight = if (focused || isBestMatch) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isInstant) {
                    HubBadge(
                        text = "Instant",
                        tint = successColor.copy(alpha = 0.16f),
                        borderTint = successColor.copy(alpha = 0.50f),
                        textColor = successColor
                    )
                } else {
                    HubBadge(
                        text = "Needs Download",
                        tint = warnColor.copy(alpha = 0.16f),
                        borderTint = warnColor.copy(alpha = 0.50f),
                        textColor = warnColor
                    )
                }
                if (isRemux) {
                    HubBadge(
                        text = "REMUX",
                        tint = infoColor.copy(alpha = 0.16f),
                        borderTint = infoColor.copy(alpha = 0.45f),
                        textColor = infoColor
                    )
                }
                if (isUpscale) {
                    HubBadge(
                        text = "AI Upscale",
                        tint = warnColor.copy(alpha = 0.18f),
                        borderTint = warnColor.copy(alpha = 0.45f),
                        textColor = warnColor
                    )
                }
                s.audioTag?.takeIf { it.isNotBlank() }?.let { HubBadge(text = it) }
                if (isDvOnly && !tvSupportsDolbyVision) {
                    HubBadge(
                        text = "DV Only",
                        tint = dangerColor.copy(alpha = 0.18f),
                        borderTint = dangerColor.copy(alpha = 0.45f),
                        textColor = dangerColor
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
                modifier = Modifier.heightIn(min = 16.dp)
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
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val isWatched = progress?.isCompleted == true
    val fraction = progress?.takeIf { !it.isCompleted && it.progressPercent > 2f }?.let { it.progressPercent / 100f }

    Column(
        modifier = Modifier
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
                    text = "E${episode.episodeNumber}",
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
