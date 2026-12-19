package com.glassplayer.tv.hub.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.glassplayer.tv.hub.data.MediaItemMeta

/** The focused title's w1280 backdrop under a movie-matched glow and a theme-anchored scrim. */
@Composable
internal fun BoxScope.SearchCinemaBackdropLayer(
    meta: MediaItemMeta?,
    ambientGlowColor: Color,
    canvasColor: Color,
    isLight: Boolean
) {
    val backdropUrl = meta?.backdropUrl("w1280")
    val context = LocalContext.current

    // Subtle full-bleed living w1280 ARGB_8888 backdrop with a HubMotion crossfade
    Crossfade(
        targetState = backdropUrl,
        animationSpec = HubMotion.spec(),
        label = "search_cinema_backdrop",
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
}
