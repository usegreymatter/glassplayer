package com.glassplayer.tv.hub.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.focus.SafeFocus
import com.glassplayer.tv.hub.versions.joinMeta
import com.glassplayer.tv.hub.versions.rememberLabelLang
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Full-screen 4K Ambient Cinema Screensaver ("Poster Gallery Mode").
 * Cycles Watchlist & Trending backdrops every 12 seconds with a 900ms Crossfade,
 * displaying only the official TMDB transparent logo, Year · Rating, and a minimalist clock.
 * Press OK/Enter to open the currently displayed movie, or any other key to wake.
 */
@Composable
fun AmbientScreensaverOverlay(
    items: List<MediaItemMeta>,
    onOpenItem: (MediaItemMeta) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onDismiss)
    val gallery = remember(items) {
        items.filter { !it.backdropPath.isNullOrBlank() }.distinctBy { it.tmdbId }.take(20)
    }
    if (gallery.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    var currentIndex by remember { mutableIntStateOf(0) }
    var clockText by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        SafeFocus.requestWhenAttached(focusRequester)
    }

    LaunchedEffect(gallery.size) {
        while (true) {
            delay(12_000L)
            currentIndex = (currentIndex + 1) % gallery.size
        }
    }

    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(15_000L)
        }
    }

    val currentItem = gallery[currentIndex % gallery.size]

    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestOpen by rememberUpdatedState({ onDismiss(); onOpenItem(currentItem) })
    DisposableEffect(Unit) {
        screensaverKeys.bind(onConfirm = { latestOpen() }) { latestDismiss() }
        onDispose { screensaverKeys.unbind() }
    }

    // Warm the next slide at the exact full-bleed key so the 900ms crossfade never fades to black.
    LaunchedEffect(currentIndex, gallery) {
        val next = gallery[(currentIndex + 1) % gallery.size]
        prefetchBackdrop(context, next.backdropUrl("w1280"), fullBleed = true)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(onClick = onDismiss)
            .focusRequester(focusRequester)
            .reach("surface")
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown) {
                    when (ev.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                            onDismiss()
                            onOpenItem(currentItem)
                        }
                        else -> onDismiss()
                    }
                    !isScreensaverSystemKey(ev.nativeKeyEvent.keyCode)
                } else {
                    false
                }
            }
    ) {
        Crossfade(
            targetState = currentItem,
            animationSpec = tween(900),
            label = "ambient_screensaver_slide",
            modifier = Modifier.fillMaxSize()
        ) { item ->
            val req = rememberOptimizedImageRequest(
                context = context,
                url = item.backdropUrl("w1280"),
                widthDp = 1280.dp,
                heightDp = 720.dp,
                highQuality = true,
                crossfadeMs = 0,
                fullBleed = true
            )
            Box(modifier = Modifier.fillMaxSize()) {
                if (req != null) {
                    AsyncImage(
                        model = req,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Black.copy(alpha = 0.25f),
                                0.55f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.85f)
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = tvSafeHorizontal(56.dp), bottom = tvSafeVertical(52.dp), end = tvSafeHorizontal(56.dp)),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HubTitleLogoOrText(
                        title = item.title,
                        logoUrl = if (item.logoPath != null) item.logoUrl("w500") else null,
                        maxWidth = 380.dp,
                        maxHeight = 84.dp,
                        fallbackFontSize = 36.sp,
                        fallbackLineHeight = 40.sp
                    )
                    val openHint = androidx.compose.ui.res.stringResource(com.glassplayer.tv.R.string.home_screensaver_open)
                    val metaLine = joinMeta(
                        buildList {
                            item.year?.let { add(it.toString()) }
                            if (item.rating > 0.1) add(String.format(Locale.US, "★ %.1f", item.rating))
                            add(openHint)
                        },
                        rememberLabelLang(),
                        wide = true
                    )
                    Text(
                        text = metaLine,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        if (clockText.isNotBlank()) {
            Text(
                text = clockText,
                color = Color.White.copy(alpha = 0.78f),
                fontSize = 28.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.5.sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = tvSafeVertical(36.dp), end = tvSafeHorizontal(48.dp))
            )
        }
    }
}
