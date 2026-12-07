package com.glassplayer.tv.hub.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

enum class HubThemeMode(val key: String, val label: String) {
    OBSIDIAN("obsidian", "Obsidian Dark"),
    MIDNIGHT("midnight", "Midnight Slate"),
    DAYLIGHT("daylight", "Daylight Glass");

    companion object {
        fun fromKey(key: String?): HubThemeMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: OBSIDIAN
    }
}

val LocalHubThemeMode = staticCompositionLocalOf { HubThemeMode.OBSIDIAN }

fun hubCanvasColor(mode: HubThemeMode): Color = when (mode) {
    HubThemeMode.OBSIDIAN -> Color(0xFF0B0D12)
    HubThemeMode.MIDNIGHT -> Color(0xFF0E172A)
    HubThemeMode.DAYLIGHT -> Color(0xFF283347)
}

fun hubSurfaceColor(mode: HubThemeMode): Color = when (mode) {
    HubThemeMode.OBSIDIAN -> Color(0xFF141824)
    HubThemeMode.MIDNIGHT -> Color(0xFF18243C)
    HubThemeMode.DAYLIGHT -> Color(0xFF34425B)
}

/**
 * 60fps PowerVR-safe Minimal Glass tokens matching MinimalGlassOverlay.kt.
 * Strictly avoids live Modifier.blur() to guarantee smooth 60fps on Google TV Streamer.
 */
object HubTokens {
    val BgDeep = Color(0xFF090B10)
    val BgSurface = Color(0xFF121620)
    val GlassFill = Color(0xB8111318)
    val GlassFillFocused = Color(0xE61F232C)
    val GlassCard = Color(0xCC131721)
    val GlassBorder = Color(0x38FFFFFF)
    val GlassBorderFocused = Color(0xF5FFFFFF)
    val TextPrimary = Color.White
    val TextSecondary = Color(0xB8FFFFFF)
    val TextMuted = Color(0x80FFFFFF)
    val Accent = Color(0xFFDDE3EE)
    val AccentSuccess = Color(0xFF7CE8A8)
    val AccentWarn = Color(0xFFFFCF7D)
    val AccentDanger = Color(0xFFFF7B7B)

    val BackgroundBrush = Brush.verticalGradient(
        colors = listOf(Color(0xFF141925), BgDeep, Color(0xFF06070B))
    )
}

@Composable
fun HubGlassPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    accentBorder: Color? = null,
    horizontalPadding: Dp = 18.dp,
    verticalPadding: Dp = 10.dp,
    onFocused: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> HubTokens.GlassFillFocused
        selected -> Color(0xD9242A38)
        else -> HubTokens.GlassFill
    }
    val border = when {
        focused -> HubTokens.GlassBorderFocused
        accentBorder != null -> accentBorder
        selected -> Color(0x99FFFFFF)
        else -> HubTokens.GlassBorder
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, border, RoundedCornerShape(999.dp))
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused?.invoke()
            }
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun HubBadge(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = Color(0x38FFFFFF),
    borderTint: Color = Color(0x55FFFFFF),
    textColor: Color = Color.White
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tint)
            .border(1.dp, borderTint, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            maxLines = 1
        )
    }
}

/**
 * Builds a PowerVR-friendly Coil 3 ImageRequest pinned to exact target pixel dimensions.
 * When [highQuality] is true (e.g. Hero / Detail 4K backdrops), uses ARGB_8888 (`allowRgb565(false)`)
 * to prevent gradient banding and ensures at least 1280x720 resolution for landscape backdrops.
 */
@Composable
fun rememberOptimizedImageRequest(
    context: Context,
    url: String?,
    widthDp: Dp,
    heightDp: Dp,
    highQuality: Boolean = false
): ImageRequest? {
    val density = LocalDensity.current
    val rawWidthPx = with(density) { widthDp.roundToPx().coerceAtLeast(1) }
    val rawHeightPx = with(density) { heightDp.roundToPx().coerceAtLeast(1) }
    val widthPx = if (highQuality && rawWidthPx >= rawHeightPx) maxOf(rawWidthPx, 1280) else rawWidthPx
    val heightPx = if (highQuality && rawWidthPx >= rawHeightPx) maxOf(rawHeightPx, 720) else rawHeightPx
    return remember(context, url, widthPx, heightPx, highQuality) {
        url?.takeIf { it.isNotBlank() }?.let { validUrl ->
            ImageRequest.Builder(context)
                .data(validUrl)
                .size(widthPx, heightPx)
                .allowRgb565(!highQuality)
                .crossfade(120)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HubPosterCard(
    title: String,
    posterUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    badge: String? = null,
    badgeTint: Color = Color(0xCC0D1017),
    badgeBorderTint: Color = Color(0x66FFFFFF),
    badgeTextColor: Color = Color.White,
    progressFraction: Float? = null,
    width: Dp = 142.dp,
    height: Dp = 212.dp,
    onFocused: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val imageRequest = rememberOptimizedImageRequest(context, posterUrl, width, height)

    Column(
        modifier = modifier
            .width(width)
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused?.invoke()
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .clip(RoundedCornerShape(14.dp))
                .background(HubTokens.GlassCard)
                .border(
                    width = if (focused) 2.5.dp else 1.dp,
                    color = if (focused) HubTokens.GlassBorderFocused else HubTokens.GlassBorder,
                    shape = RoundedCornerShape(14.dp)
                )
        ) {
            if (imageRequest != null) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF1F2636), Color(0xFF0E1118))
                            )
                        )
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = title,
                        color = HubTokens.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Subtle dark bottom gradient for badge/progress legibility
            if (progressFraction != null || !badge.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
                            )
                        )
                )
            }

            if (!badge.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    HubBadge(
                        text = badge,
                        tint = badgeTint,
                        borderTint = badgeBorderTint,
                        textColor = badgeTextColor
                    )
                }
            }

            if (progressFraction != null && progressFraction > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.25f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(progressFraction.coerceIn(0.04f, 1f))
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = title,
            color = if (focused) Color.White else HubTokens.TextSecondary,
            fontSize = 13.sp,
            fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (subtitle.isNotBlank()) {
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

@Composable
fun QrCodeCard(
    content: String,
    size: Dp = 156.dp,
    modifier: Modifier = Modifier
) {
    val bitmap = remember(content) { generateQrImageBitmap(content, 384) }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .padding(10.dp),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "QR Code",
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private fun generateQrImageBitmap(content: String, sizePx: Int): ImageBitmap? {
    if (content.isBlank()) return null
    return runCatching {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val offset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[offset + x] = if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }.asImageBitmap()
    }.getOrNull()
}

fun formatFileSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return ""
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) {
        String.format(Locale.US, "%.1f GB", gb)
    } else {
        val mb = bytes / (1024.0 * 1024.0)
        String.format(Locale.US, "%.0f MB", mb)
    }
}

fun formatRuntimeMinutes(minutes: Int?): String {
    if (minutes == null || minutes <= 0) return ""
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

fun formatSecondsClock(seconds: Double): String {
    val total = abs(seconds).toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun OrderMagnetQrModal(
    lanServerUrl: String?,
    lanServerError: String?,
    titleHint: String? = null,
    queryTitle: String? = null,
    queryYear: Int? = null,
    onDismiss: () -> Unit
) {
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }
    BackHandler(onBack = onDismiss)

    val orderUrl = remember(lanServerUrl, queryTitle, queryYear) {
        val base = lanServerUrl?.trimEnd('/') ?: return@remember null
        val qTitle = queryTitle?.trim()?.takeIf { it.isNotBlank() }
        if (qTitle != null) {
            val encodedTitle = URLEncoder.encode(qTitle, "UTF-8")
            val yearParam = queryYear?.toString().orEmpty()
            "$base/order?title=$encodedTitle&year=$yearParam"
        } else {
            "$base/order"
        }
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
        Row(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF210141E))
                .border(1.5.dp, Color(0x88FFFFFF), RoundedCornerShape(22.dp))
                .padding(28.dp),
            horizontalArrangement = Arrangement.spacedBy(26.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!orderUrl.isNullOrBlank()) {
                QrCodeCard(content = orderUrl, size = 180.dp)
            } else {
                Box(
                    modifier = Modifier
                        .size(180.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HubTokens.BgSurface),
                    contentAlignment = Alignment.Center
                ) {
                    if (lanServerError != null) {
                        Text(
                            text = "Server Error",
                            color = HubTokens.AccentDanger,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp)
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Order Magnet to Real-Debrid",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                if (!titleHint.isNullOrBlank()) {
                    Text(
                        text = titleHint,
                        color = HubTokens.AccentWarn,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Scan from your phone on the same Wi-Fi to paste a magnet link or infoHash. GlassPlayer will queue it to Real-Debrid Cloud and notify you the moment it's ready to play.",
                    color = HubTokens.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
                Text(
                    text = orderUrl ?: lanServerError ?: "Starting local server on port 8765...",
                    color = if (lanServerError != null) HubTokens.AccentDanger else HubTokens.AccentSuccess,
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                HubGlassPill(
                    label = "Close",
                    selected = true,
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(closeFocus)
                )
            }
        }
    }
}
