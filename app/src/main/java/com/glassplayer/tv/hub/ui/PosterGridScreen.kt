package com.glassplayer.tv.hub.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.util.Locale

/**
 * VisionOS / Apple TV+ luxury poster grid shared across View All, More Like This,
 * Actor/Director Filmography, Voice recommendations, and Streaming Provider browsing.
 * Pairs a living w1280 ARGB_8888 backdrop + movie-matched ambient glow with a frosted
 * glass header bar, glowing Voice orb, quiet 1-line focused-movie preview strip,
 * and an adaptive w500 poster grid with index ± 1 backdrop prefetch.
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
    onVoiceFollowUp: (() -> Unit)? = null,
    onSmartPlay: (MediaItemMeta) -> Unit,
    onOpenDetails: (MediaItemMeta) -> Unit
) {
    val themeMode = LocalHubThemeMode.current
    val palette = hubThemePalette(themeMode)
    val context = LocalContext.current
    val isCompact = LocalConfiguration.current.screenWidthDp < 600
    var focusedItem by remember(routeKey) { mutableStateOf(items.firstOrNull()) }
    val activePreviewMeta = remember(focusedItem, items) {
        val current = focusedItem
        if (current != null && items.any { it.tmdbId == current.tmdbId && it.mediaType == current.mediaType }) {
            current
        } else {
            items.firstOrNull()
        }
    }
    val targetGlowColor = remember(activePreviewMeta?.tmdbId, activePreviewMeta?.genres, activePreviewMeta?.title) {
        resolveMovieAmbientGlow(activePreviewMeta)
    }
    val ambientGlowColor by animateColorAsState(
        targetValue = targetGlowColor,
        animationSpec = tween(420),
        label = "poster_grid_ambient_glow"
    )
    val initialFocus = remember { FocusRequester() }
    val returnIdx by rememberReturnIndex("grid:$routeKey", items)
    LaunchedEffect(routeKey) {
        if (returnIdx > 0 && gridState.layoutInfo.visibleItemsInfo.none { it.index == returnIdx }) gridState.scrollToItem(returnIdx) // only if off screen
        if (returnIdx >= 0 ||(gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0)) {
            com.glassplayer.tv.hub.focus.SafeFocus.requestWhenAttached(initialFocus)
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
    val headerFill = when {
        palette.isLight -> Color(0xE6FFFFFF)
        themeMode == HubThemeMode.PURE_OLED -> Color(0xCC0D1017)
        else -> Color(0xBD121620)
    }
    val headerSpecularBorder = remember(palette.isLight) {
        if (palette.isLight) {
            Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.14f), Color.Black.copy(alpha = 0.05f))
            )
        } else {
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.08f))
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.canvas)
    ) {
        // 1. Living Cinema w1280 ARGB_8888 Backdrop + Movie-Matched Ambient Glow + Theme-Anchored Glass Scrim
        PosterGridBackdropLayer(
            meta = activePreviewMeta,
            ambientGlowColor = ambientGlowColor,
            canvasColor = palette.canvas,
            isLight = palette.isLight
        )

        // 2. Foreground Content
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = if (isCompact) 16.dp else 44.dp,
                    vertical = if (isCompact) 14.dp else 24.dp
                )
        ) {
            // Sleek VisionOS Frosted Glass Top Header Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 14.dp)
            ) {
                PosterGridGlassBackButton(
                    isCompact = isCompact,
                    onClick = onBack,
                    modifier = if (items.isEmpty() && onVoiceFollowUp == null) {
                        Modifier.focusRequester(initialFocus)
                    } else {
                        Modifier
                    }
                )

                // Frosted Title + Item Count Badge Capsule
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = if (isCompact) 44.dp else 48.dp)
                        .shadow(
                            elevation = 10.dp,
                            shape = RoundedCornerShape(999.dp),
                            ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.40f),
                            spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.48f)
                        )
                        .clip(RoundedCornerShape(999.dp))
                        .background(headerFill)
                        .border(1.dp, headerSpecularBorder, RoundedCornerShape(999.dp))
                        .padding(
                            horizontal = if (isCompact) 14.dp else 20.dp,
                            vertical = if (isCompact) 7.dp else 8.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = title,
                            color = palette.textPrimary,
                            fontSize = if (isCompact) 16.sp else 19.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (subtitle.isNotBlank()) {
                            Text(
                                text = subtitle,
                                color = palette.textSecondary,
                                fontSize = if (isCompact) 11.sp else 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    val countBadgeFill = if (palette.isLight) {
                        Color.Black.copy(alpha = 0.06f)
                    } else {
                        Color.White.copy(alpha = 0.12f)
                    }
                    val countBadgeBorder = if (palette.isLight) {
                        Color.Black.copy(alpha = 0.10f)
                    } else {
                        Color.White.copy(alpha = 0.20f)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(countBadgeFill)
                            .border(1.dp, countBadgeBorder, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isCompact) {
                                "${items.size}"
                            } else {
                                pluralStringResource(R.plurals.home_title_count, items.size, items.size)
                            },
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }

                if (onVoiceFollowUp != null) {
                    PosterGridVoiceOrb(
                        isCompact = isCompact,
                        ambientGlowColor = ambientGlowColor,
                        onClick = onVoiceFollowUp,
                        modifier = if (items.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                    )
                }
            }

            Spacer(modifier = Modifier.height(if (isCompact) 10.dp else 14.dp))

            if (items.isEmpty()) {
                val emptyFill = if (palette.isLight) Color(0xCCFFFFFF) else Color(0x8C121620)
                val emptyBorder = if (palette.isLight) {
                    Color.Black.copy(alpha = 0.09f)
                } else {
                    Color.White.copy(alpha = 0.15f)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(emptyFill)
                            .border(1.dp, emptyBorder, RoundedCornerShape(22.dp))
                            .padding(horizontal = 28.dp, vertical = 22.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.home_grid_empty),
                            color = palette.textSecondary,
                            fontSize = 15.sp
                        )
                    }
                }
            } else {
                // Quiet 1-Line Focused-Movie Preview Strip (Title · Year · ★ Rating)
                PosterGridFocusedPreviewStrip(
                    meta = activePreviewMeta,
                    ambientGlowColor = ambientGlowColor,
                    isCompact = isCompact,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = if (isCompact) 8.dp else 12.dp)
                )

                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val columns = adaptiveGridColumns(maxWidth.value.toInt())
                    val spacing = if (isCompact) 10.dp else 16.dp
                    val sidePad = if (isCompact) 4.dp else 8.dp
                    val cardWidth = adaptiveGridCardWidth(
                        availableWidthDp = maxWidth,
                        columns = columns,
                        gapDp = spacing,
                        horizontalContentPadDp = sidePad * 2
                    )
                    val cardHeight = cardWidth * 1.45f

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(columns),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        verticalArrangement = Arrangement.spacedBy(if (isCompact) 14.dp else 20.dp),
                        contentPadding = PaddingValues(
                            start = sidePad,
                            end = sidePad,
                            top = 6.dp,
                            bottom = 32.dp
                        )
                    ) {
                        itemsIndexed(
                            items = items,
                            key = { _, it -> "${it.mediaType}_${it.tmdbId}" },
                            contentType = { _, _ -> "poster_grid_card" }
                        ) { idx, item ->
                            val sub = remember(item.year, item.rating) {
                                listOfNotNull(
                                    item.year?.toString(),
                                    if (item.rating > 0.1) String.format(Locale.US, "★ %.1f", item.rating) else null
                                ).joinToString(" · ")
                            }
                            val isInCloud = "${item.mediaType}:${item.tmdbId}" in inCloudKeys
                            HubPosterCard(
                                title = item.title,
                                subtitle = sub,
                                posterUrl = item.posterUrl("w500"),
                                badge = when {
                                    isInCloud -> stringResource(R.string.home_badge_in_cloud)
                                    item.isTv -> stringResource(R.string.home_badge_tv)
                                    else -> null
                                },
                                badgeTint = if (isInCloud) Color(0xE00E2418) else Color(0xCC0D1017),
                                badgeBorderTint = if (isInCloud) HubTokens.AccentSuccess.copy(alpha = 0.85f) else Color(0x66FFFFFF),
                                badgeTextColor = if (isInCloud) HubTokens.AccentSuccess else Color.White,
                                width = cardWidth,
                                height = cardHeight,
                                onClick = { returnFocus.save("grid:$routeKey", item.returnKey); onOpenDetails(item) },
                                onFocused = {
                                    focusedItem = item
                                    prefetchBackdrop(context, items.getOrNull(idx + 1)?.backdropUrl("w1280"))
                                    prefetchBackdrop(context, items.getOrNull(idx - 1)?.backdropUrl("w1280"))
                                },
                                modifier = if (idx == returnIdx.coerceAtLeast(0)) Modifier.focusRequester(initialFocus) else Modifier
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
}

@Composable
private fun BoxScope.PosterGridBackdropLayer(
    meta: MediaItemMeta?,
    ambientGlowColor: Color,
    canvasColor: Color,
    isLight: Boolean
) {
    val backdropUrl = meta?.backdropUrl("w1280")
    val context = LocalContext.current

    // Subtle full-bleed living w1280 ARGB_8888 backdrop with 220ms crossfade
    Crossfade(
        targetState = backdropUrl,
        animationSpec = HubMotion.spec(),
        label = "poster_grid_cinema_backdrop",
        modifier = Modifier.fillMaxSize()
    ) { url ->
        val backdropRequest = rememberOptimizedImageRequest(
            context = context,
            url = url,
            widthDp = 960.dp,
            heightDp = 540.dp,
            highQuality = true,
            crossfadeMs = 0
        )
        if (backdropRequest != null) {
            AsyncImage(
                model = backdropRequest,
                contentDescription = meta?.title,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (isLight) 0.24f else 0.44f
                    }
            )
        }
    }

    // Movie-matched ambient radial glow (0ms GPU gradient, zero Modifier.blur())
    val glowAlpha = if (isLight) 0.12f else 0.24f
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val radius = maxOf(size.width, size.height) * 0.75f
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ambientGlowColor.copy(alpha = glowAlpha),
                            ambientGlowColor.copy(alpha = glowAlpha * 0.42f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.35f, size.height * 0.18f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
    )

    // Theme-anchored vertical glass scrim preserving Daylight Paper & Pure OLED contrast
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.60f else 0.50f),
                    0.26f to canvasColor.copy(alpha = if (isLight) 0.74f else 0.64f),
                    0.56f to canvasColor.copy(alpha = if (isLight) 0.88f else 0.80f),
                    1.0f to canvasColor.copy(alpha = 0.96f)
                )
            )
    )

    // Subtle horizontal edge vignette anchored to palette.canvas
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.horizontalGradient(
                    0.0f to canvasColor.copy(alpha = if (isLight) 0.45f else 0.48f),
                    0.18f to Color.Transparent,
                    0.82f to Color.Transparent,
                    1.0f to canvasColor.copy(alpha = if (isLight) 0.45f else 0.48f)
                )
            )
    )
}

@Composable
private fun PosterGridGlassBackButton(
    isCompact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        animationSpec = HubMotion.spec(),
        label = "poster_grid_back_scale"
    )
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

    Row(
        modifier = modifier
            .height(if (isCompact) 44.dp else 48.dp)
            .then(if (isCompact) Modifier.width(44.dp) else Modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (focused) 12.dp else 8.dp,
                shape = RoundedCornerShape(999.dp),
                ambientColor = Color.Black.copy(alpha = if (palette.isLight) 0.12f else 0.38f),
                spotColor = Color.Black.copy(alpha = if (palette.isLight) 0.16f else 0.46f)
            )
            .clip(RoundedCornerShape(999.dp))
            .background(fill)
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, RoundedCornerShape(999.dp))
                } else {
                    Modifier.border(1.dp, specularBorder, RoundedCornerShape(999.dp))
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (isCompact) 0.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = stringResource(R.string.settings_cd_back),
            tint = contentColor,
            modifier = Modifier.size(19.dp)
        )
        if (!isCompact) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.settings_cd_back),
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PosterGridVoiceOrb(
    isCompact: Boolean,
    ambientGlowColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1.0f,
        animationSpec = HubMotion.spec(),
        label = "poster_grid_voice_orb_scale"
    )
    val orbSize = if (isCompact) 44.dp else 48.dp
    val orbFill = when {
        focused -> palette.focusFill
        palette.isLight -> Color(0xE6FFFFFF)
        else -> Color(0xC4161D2C)
    }
    val contentColor = if (focused) palette.focusText else palette.textPrimary
    val unfocusedBorder = if (palette.isLight) {
        Brush.verticalGradient(
            listOf(
                palette.accent.copy(alpha = 0.55f),
                Color.Black.copy(alpha = 0.12f)
            )
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.48f),
                palette.accent.copy(alpha = 0.28f)
            )
        )
    }

    Row(
        modifier = modifier
            .height(orbSize)
            .defaultMinSize(minWidth = orbSize)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                elevation = if (focused) 16.dp else 10.dp,
                shape = RoundedCornerShape(999.dp),
                ambientColor = if (palette.isLight) Color.Black.copy(alpha = 0.14f) else ambientGlowColor.copy(alpha = 0.65f),
                spotColor = if (palette.isLight) Color.Black.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.28f)
            )
            .clip(RoundedCornerShape(999.dp))
            .background(orbFill)
            .then(
                if (!focused) {
                    Modifier.drawBehind {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    palette.accent.copy(alpha = if (palette.isLight) 0.12f else 0.18f),
                                    Color.Transparent
                                ),
                                center = Offset(size.width * 0.5f, size.height * 0.5f),
                                radius = (maxOf(size.width, size.height) * 0.65f).coerceAtLeast(1f)
                            )
                        )
                    }
                } else {
                    Modifier
                }
            )
            .then(
                if (focused) {
                    Modifier.border(2.dp, palette.focusFill, RoundedCornerShape(999.dp))
                } else {
                    Modifier.border(1.2.dp, unfocusedBorder, RoundedCornerShape(999.dp))
                }
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = if (focused) 15.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = stringResource(R.string.home_grid_refine_cd),
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
        AnimatedVisibility(
            visible = focused,
            enter = HubMotion.fadeIn() + expandHorizontally(HubMotion.spec()),
            exit = HubMotion.fadeOut() + shrinkHorizontally(HubMotion.spec())
        ) {
            Text(
                text = stringResource(R.string.home_grid_refine),
                color = contentColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.padding(start = 7.dp)
            )
        }
    }
}

@Composable
private fun PosterGridFocusedPreviewStrip(
    meta: MediaItemMeta?,
    ambientGlowColor: Color,
    isCompact: Boolean,
    modifier: Modifier = Modifier
) {
    if (meta == null) return
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val stripFill = if (palette.isLight) Color(0xCCFFFFFF) else Color(0x8C10141D)
    val stripBorder = if (palette.isLight) {
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.11f), Color.Black.copy(alpha = 0.04f)))
    } else {
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.07f)))
    }

    val typeLabel = stringResource(if (meta.isTv) R.string.home_type_series else R.string.home_type_movie)
    val previewText = remember(meta, typeLabel, palette.textPrimary, palette.textSecondary, palette.textMuted) {
        val details = buildList {
            meta.year?.let { add(it.toString()) }
            if (meta.rating > 0.1) add(String.format(Locale.US, "★ %.1f", meta.rating))
            val primaryGenre = meta.genres.firstOrNull() ?: typeLabel
            add(primaryGenre)
        }.joinToString(" · ")

        buildAnnotatedString {
            withStyle(SpanStyle(color = palette.textPrimary, fontWeight = FontWeight.SemiBold)) {
                append(meta.title)
            }
            if (details.isNotBlank()) {
                withStyle(SpanStyle(color = palette.textMuted, fontWeight = FontWeight.Normal)) {
                    append("  ·  ")
                }
                withStyle(SpanStyle(color = palette.textSecondary, fontWeight = FontWeight.Medium)) {
                    append(details)
                }
            }
        }
    }

    val stripShape = RoundedCornerShape(if (isCompact) 14.dp else 999.dp)
    Row(
        modifier = modifier
            .clip(stripShape)
            .background(stripFill)
            .border(1.dp, stripBorder, stripShape)
            .padding(
                horizontal = if (isCompact) 12.dp else 16.dp,
                vertical = if (isCompact) 7.dp else 8.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(if (isCompact) 6.dp else 7.dp)
                    .clip(CircleShape)
                    .background(if (palette.isLight) palette.accent else ambientGlowColor.copy(alpha = 0.95f))
            )
            Text(
                text = previewText,
                fontSize = if (isCompact) 13.sp else 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!isCompact) {
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = stringResource(R.string.home_ok_for_details),
                color = palette.textMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}
