package com.glassplayer.tv.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.Locale

/**
 * Shared 5-column Minimal Glass poster grid for Voice recommendations
 * ("Movies similar to Interstellar") and Streaming Provider browsing.
 * Includes a docked Voice Pill for live follow-ups ("Only after 2015").
 */
@Composable
fun PosterGridScreen(
    routeKey: String,
    title: String,
    subtitle: String,
    items: List<MediaItemMeta>,
    inCloudKeys: Set<String> = emptySet(),
    gridState: LazyGridState = rememberLazyGridState(),
    isLoadingMore: Boolean = false,
    hasMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    onBack: () -> Unit,
    onVoiceFollowUp: () -> Unit,
    onSmartPlay: (MediaItemMeta) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focusedItem by remember(routeKey) { mutableStateOf(items.firstOrNull()) }
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(routeKey) {
        if (gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0) {
            runCatching { initialFocus.requestFocus() }
        }
    }

    val shouldLoadMore by remember(items.size, hasMore, isLoadingMore) {
        derivedStateOf {
            if (!hasMore || isLoadingMore || items.isEmpty()) return@derivedStateOf false
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= (items.size - 5).coerceAtLeast(0)
        }
    }
    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) onLoadMore()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
            .padding(horizontal = 44.dp, vertical = 24.dp)
    ) {
        // Header Row + Docked Voice Follow-Up Pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                HubGlassPill(
                    label = "Back",
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    onClick = onBack
                )
                Column {
                    Text(
                        text = title,
                        color = palette.textPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            color = palette.textSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                focusedItem?.let { current ->
                    HubGlassPill(
                        label = "Details",
                        icon = Icons.Rounded.Info,
                        onClick = { onOpenDetails(current) }
                    )
                }
                HubGlassPill(
                    label = "Refine with Voice...",
                    icon = Icons.Rounded.Mic,
                    accentBorder = palette.textPrimary.copy(alpha = 0.45f),
                    onClick = onVoiceFollowUp,
                    modifier = if (items.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        if (items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No matching titles found. Try a voice follow-up or another filter.",
                    color = palette.textMuted,
                    fontSize = 15.sp
                )
            }
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                val columns = adaptiveGridColumns(maxWidth.value.toInt())
                val spacing = 16.dp
                val cardWidth = ((maxWidth - spacing * (columns - 1)) / columns).coerceIn(96.dp, 180.dp)
                val cardHeight = cardWidth * 1.45f

                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    contentPadding = PaddingValues(bottom = 28.dp)
                ) {
                    itemsIndexed(items, key = { _, it -> "${it.mediaType}_${it.tmdbId}" }) { idx, item ->
                        val sub = listOfNotNull(
                            item.year?.toString(),
                            if (item.rating > 0.1) String.format(Locale.US, "★ %.1f", item.rating) else null
                        ).joinToString(" · ")
                        val isInCloud = "${item.mediaType}:${item.tmdbId}" in inCloudKeys
                        HubPosterCard(
                            title = item.title,
                            subtitle = sub,
                            posterUrl = item.posterUrl("w342"),
                            badge = when {
                                isInCloud -> "✓ In Cloud"
                                item.isTv -> "TV"
                                else -> null
                            },
                            badgeTint = if (isInCloud) Color(0xE00E2418) else Color(0xCC0D1017),
                            badgeBorderTint = if (isInCloud) HubTokens.AccentSuccess.copy(alpha = 0.85f) else Color(0x66FFFFFF),
                            badgeTextColor = if (isInCloud) HubTokens.AccentSuccess else Color.White,
                            width = cardWidth,
                            height = cardHeight,
                            onClick = { onOpenDetails(item) },
                            onFocused = { focusedItem = item },
                            modifier = if (idx == 0) Modifier.focusRequester(initialFocus) else Modifier
                        )
                    }
                    if (isLoadingMore) {
                        item(
                            key = "grid_loading_more",
                            span = { GridItemSpan(maxLineSpan) }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    color = palette.textSecondary,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
