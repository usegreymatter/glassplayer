package com.glassplayer.tv.hub.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class HubThemeMode(val key: String, val label: String) {
    PURE_OLED("oled", "Pure OLED"),
    MINIMAL_GLASS("glass", "Minimal Glass"),
    WARM_CINEMA("warm", "Warm Cinema"),
    DAYLIGHT_PAPER("daylight", "Daylight Paper");

    companion object {
        fun fromKey(key: String?): HubThemeMode = when (key?.trim()?.lowercase()) {
            "oled", "obsidian" -> PURE_OLED
            "glass", "midnight" -> MINIMAL_GLASS
            "warm", "cinema" -> WARM_CINEMA
            "daylight", "paper" -> DAYLIGHT_PAPER
            else -> PURE_OLED
        }
    }
}

enum class HubHomeLayout(val key: String, val label: String) {
    LEFT_RAIL("left_rail", "Left Rail"),
    TOP_BAR("top_bar", "Top Bar"),
    SPATIAL_STAGE("spatial_stage", "Spatial Stage");

    companion object {
        fun fromKey(key: String?): HubHomeLayout = when (key?.trim()?.lowercase()) {
            "left_rail", "rail", "sidebar" -> LEFT_RAIL
            "top_bar", "topbar", "classic" -> TOP_BAR
            "spatial_stage", "spatial", "stage", "cinema_stage" -> SPATIAL_STAGE
            else -> SPATIAL_STAGE
        }
    }
}

data class HubThemePalette(
    val canvas: Color,
    val surface: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val focusFill: Color,
    val focusText: Color,
    val pillFill: Color,
    val pillSelectedFill: Color,
    val borderSubtle: Color,
    val accent: Color,
    val isLight: Boolean
)

val LocalHubThemeMode = staticCompositionLocalOf { HubThemeMode.PURE_OLED }
val LocalHubHomeLayout = staticCompositionLocalOf { HubHomeLayout.SPATIAL_STAGE }

fun hubThemePalette(mode: HubThemeMode): HubThemePalette = when (mode) {
    HubThemeMode.PURE_OLED -> HubThemePalette(
        canvas = Color(0xFF000000),
        surface = Color(0xFF111113),
        textPrimary = Color(0xFFFFFFFF),
        textSecondary = Color(0xCCFFFFFF),
        textMuted = Color(0xFF9A9AA0),
        focusFill = Color(0xFFFFFFFF),
        focusText = Color(0xFF000000),
        pillFill = Color(0xB818181C),
        pillSelectedFill = Color(0xD926262C),
        borderSubtle = Color(0x26FFFFFF),
        accent = Color(0xFFFFFFFF),
        isLight = false
    )
    HubThemeMode.MINIMAL_GLASS -> HubThemePalette(
        canvas = Color(0xFF0E1117),
        surface = Color(0xFF1A1F2B),
        textPrimary = Color(0xFFF8FAFC),
        textSecondary = Color(0xCCEEF2F8),
        textMuted = Color(0xFF94A3B8),
        focusFill = Color(0xFFFFFFFF),
        focusText = Color(0xFF0E1117),
        pillFill = Color(0xBF1A1F2B),
        pillSelectedFill = Color(0xE0263042),
        borderSubtle = Color(0x2EFFFFFF),
        accent = Color(0xFF7DD3FC),
        isLight = false
    )
    HubThemeMode.WARM_CINEMA -> HubThemePalette(
        canvas = Color(0xFF110F0D),
        surface = Color(0xFF1D1916),
        textPrimary = Color(0xFFF5EFE6),
        textSecondary = Color(0xCCF5EFE6),
        textMuted = Color(0xFFA89F91),
        focusFill = Color(0xFFF5EFE6),
        focusText = Color(0xFF110F0D),
        pillFill = Color(0xCC201C18),
        pillSelectedFill = Color(0xE62E2822),
        borderSubtle = Color(0x33F5EFE6),
        accent = Color(0xFFE5C185),
        isLight = false
    )
    HubThemeMode.DAYLIGHT_PAPER -> HubThemePalette(
        canvas = Color(0xFFF3F2EE),
        surface = Color(0xFFFFFFFF),
        textPrimary = Color(0xFF111214),
        textSecondary = Color(0xFF3A3E47),
        textMuted = Color(0xFF5C606A),
        focusFill = Color(0xFF111214),
        focusText = Color(0xFFFFFFFF),
        pillFill = Color(0xE6FFFFFF),
        pillSelectedFill = Color(0xFFE2E0D8),
        borderSubtle = Color(0x1F000000),
        accent = Color(0xFFD97706),
        isLight = true
    )
}

fun resolveEffectiveThemeMode(
    selected: HubThemeMode,
    autoDayNight: Boolean,
    hourOfDay: Int
): HubThemeMode {
    if (!autoDayNight) return selected
    val normalizedHour = ((hourOfDay % 24) + 24) % 24
    return if (normalizedHour in 7..17) {
        HubThemeMode.DAYLIGHT_PAPER
    } else {
        if (selected == HubThemeMode.DAYLIGHT_PAPER) HubThemeMode.PURE_OLED else selected
    }
}

data class HubLayoutMetrics(
    val isCompactPhone: Boolean,
    val horizontalPadding: Dp,
    val gridGap: Dp
)

@Composable
fun rememberHubLayoutMetrics(): HubLayoutMetrics {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    return remember(screenWidthDp) {
        if (screenWidthDp < 600) {
            HubLayoutMetrics(
                isCompactPhone = true,
                horizontalPadding = 16.dp,
                gridGap = 12.dp
            )
        } else {
            HubLayoutMetrics(
                isCompactPhone = false,
                horizontalPadding = 44.dp,
                gridGap = 18.dp
            )
        }
    }
}

fun adaptiveGridColumns(widthDp: Int): Int = when {
    widthDp < 600 -> 3
    widthDp < 900 -> 4
    else -> 5
}

fun adaptiveGridCardWidth(
    availableWidthDp: Dp,
    columns: Int,
    gapDp: Dp,
    horizontalContentPadDp: Dp = 16.dp
): Dp {
    val safeColumns = columns.coerceAtLeast(1)
    return ((availableWidthDp - horizontalContentPadDp - gapDp * (safeColumns - 1)) / safeColumns)
        .coerceIn(84.dp, 180.dp)
}

/**
 * Automatically falls back from Left Rail to Top Bar on narrow portrait phones / compact split-screen
 * windows (< 600dp) so navigation never crowds content, while respecting the user's choice on tablets & TVs.
 */
fun resolveEffectiveHomeLayout(preferred: HubHomeLayout, screenWidthDp: Int): HubHomeLayout =
    if (screenWidthDp < 600) HubHomeLayout.TOP_BAR else preferred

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

/** D1 type scale: floor 12sp (captions only), body/labels >= 14sp, row titles >= 15sp. */
object HubType {
    val Caption: TextUnit = 12.sp
    val Body: TextUnit = 14.sp
    val Label: TextUnit = 14.sp
    val RowTitle: TextUnit = 16.sp
    val SheetTitle: TextUnit = 22.sp
    val Headline: TextUnit = 28.sp
}

/** D1 TV safe area (48dp sides, 27dp top/bottom); primary content stays inside it. */
object HubSafeArea {
    val Horizontal: Dp = 48.dp
    val Vertical: Dp = 27.dp
}

/** D1 single focus treatment: white outline + scale (wide rows use [WideScale] so the outline is not clipped). */
object HubFocus {
    const val Scale = 1.06f
    const val WideScale = 1.02f
    const val DurationMs = 150
    val OutlineWidth: Dp = 2.dp
    val OutlineColor = Color.White
}

/** Single copy string for the TV remote long-press discoverability hint (all Home/Library variants). */
const val HUB_LONG_PRESS_HINT = "Hold OK for options"

/** Quiet one-line hint; callers position it in a footer slot, never inside the tab row. */
@Composable
fun HubLongPressHint(modifier: Modifier = Modifier) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    Text(
        text = HUB_LONG_PRESS_HINT,
        color = palette.textMuted.copy(alpha = if (palette.isLight) 0.90f else 0.72f),
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = modifier
    )
}

@Composable
fun HubGlassPill(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    selected: Boolean = false,
    primary: Boolean = false,
    borderless: Boolean = false,
    accentBorder: Color? = null,
    horizontalPadding: Dp = 18.dp,
    verticalPadding: Dp = 10.dp,
    onFocused: (() -> Unit)? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        animationSpec = tween(100),
        label = "pill_focus_scale"
    )

    val bg = when {
        focused -> palette.focusFill
        primary -> palette.pillSelectedFill
        borderless && selected -> palette.pillSelectedFill
        borderless -> Color.Transparent
        selected -> palette.pillSelectedFill
        else -> palette.pillFill
    }
    val contentColor = when {
        focused -> palette.focusText
        primary -> palette.textPrimary
        selected -> palette.textPrimary
        borderless -> palette.textMuted
        else -> palette.textPrimary
    }
    val borderColor = when {
        focused -> palette.focusFill
        accentBorder != null -> accentBorder
        primary -> palette.accent
        borderless -> Color.Transparent
        selected -> palette.textPrimary.copy(alpha = 0.45f)
        else -> palette.borderSubtle
    }
    val borderWidth = when {
        focused -> 2.dp
        primary -> 1.5.dp
        borderColor == Color.Transparent -> 0.dp
        else -> 1.dp
    }

    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .then(
                if (borderWidth > 0.dp) Modifier.border(borderWidth, borderColor, RoundedCornerShape(999.dp))
                else Modifier
            )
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
                tint = contentColor,
                modifier = Modifier.size(18.dp)
            )
        }
        Text(
            text = label,
            color = contentColor,
            fontSize = 14.sp,
            fontWeight = if (focused || primary || selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun HubMediaSegmentControl(
    selectedType: String, // "all", "movie", "tv"
    onSelectType: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val segments = remember {
        listOf(
            "All" to "all",
            "Movies" to "movie",
            "TV Shows" to "tv"
        )
    }
    val selectedIndex = when (selectedType.lowercase()) {
        "movie" -> 1
        "tv" -> 2
        else -> 0
    }
    val segmentLefts = remember { mutableStateListOf(0f, 0f, 0f) }
    val segmentWidths = remember { mutableStateListOf(0f, 0f, 0f) }

    val indicatorX by animateFloatAsState(
        targetValue = segmentLefts[selectedIndex],
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "segment_indicator_x"
    )
    val indicatorW by animateFloatAsState(
        targetValue = segmentWidths[selectedIndex],
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "segment_indicator_w"
    )

    val indicatorFill = if (palette.isLight) {
        palette.pillSelectedFill
    } else {
        Color.White.copy(alpha = 0.18f)
    }
    val indicatorStroke = if (palette.isLight) {
        Color.Black.copy(alpha = 0.12f)
    } else {
        Color.White.copy(alpha = 0.30f)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(palette.surface.copy(alpha = 0.78f))
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(999.dp))
            .padding(3.dp)
    ) {
        Row(
            modifier = Modifier.drawBehind {
                if (indicatorW > 0f && size.height > 0f) {
                    val radius = CornerRadius(size.height / 2f, size.height / 2f)
                    drawRoundRect(
                        color = indicatorFill,
                        topLeft = Offset(indicatorX, 0f),
                        size = Size(indicatorW, size.height),
                        cornerRadius = radius
                    )
                    drawRoundRect(
                        color = indicatorStroke,
                        topLeft = Offset(indicatorX, 0f),
                        size = Size(indicatorW, size.height),
                        cornerRadius = radius,
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            segments.forEachIndexed { index, (label, typeKey) ->
                val isSelected = index == selectedIndex
                var isFocused by remember { mutableStateOf(false) }
                val textColor = when {
                    isFocused -> palette.focusText
                    isSelected -> palette.textPrimary
                    else -> palette.textMuted
                }
                Box(
                    modifier = Modifier
                        .onGloballyPositioned { coords ->
                            val x = coords.positionInParent().x
                            val w = coords.size.width.toFloat()
                            if (segmentLefts[index] != x) segmentLefts[index] = x
                            if (segmentWidths[index] != w) segmentWidths[index] = w
                        }
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isFocused) palette.focusFill else Color.Transparent)
                        .onFocusChanged { isFocused = it.isFocused }
                        .clickable { onSelectType(typeKey) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected || isFocused) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun HubBadge(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    borderTint: Color = Color.Unspecified,
    textColor: Color = Color.Unspecified
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val resolvedTint = if (tint != Color.Unspecified) tint else palette.pillSelectedFill
    val resolvedBorder = if (borderTint != Color.Unspecified) borderTint else palette.borderSubtle
    val resolvedText = if (textColor != Color.Unspecified) textColor else palette.textPrimary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(resolvedTint)
            .border(1.dp, resolvedBorder, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = resolvedText,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.6.sp,
            maxLines = 1
        )
    }
}

/** Decode geometry (pixels) chosen for an image request. */
internal data class ImageDecodeSize(val width: Int, val height: Int)

private val TmdbSizeSegment = Regex("/t/p/(?:w\\d+|h\\d+|original)/")

/**
 * SINGLE OWNER of the full-bleed (Spatial hero / screensaver / launch overlay) URL decision.
 * Normalizes ANY TMDB size (w780/w1280/w1920/original) into an ordered candidate list:
 * Compact -> [w1280]; High -> [w1920, w1280] minus [knownBad] (never empty; w1280 is the floor).
 * Non-TMDB URLs -> [url]. Display, prefetch and the failure listener only walk this list.
 */
internal fun backdropCandidates(inputUrl: String?, isCompact: Boolean, knownBad: BoundedUrlSet = FailedW1920Urls): List<String> {
    if (inputUrl.isNullOrBlank()) return emptyList()
    if (!inputUrl.contains("image.tmdb.org") || !TmdbSizeSegment.containsMatchIn(inputUrl)) return listOf(inputUrl)
    fun at(size: String) = TmdbSizeSegment.replace(inputUrl, "/t/p/$size/")
    val floor = at("w1280")
    if (isCompact) return listOf(floor)
    return listOf(at("w1920"), floor).filterNot { knownBad.contains(it) }.ifEmpty { listOf(floor) }
}

/** Small bounded, thread-safe URL set (evicts an arbitrary entry at [cap]). */
internal class BoundedUrlSet(private val cap: Int) {
    private val map = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    fun add(url: String) {
        if (map.size >= cap) map.keys.firstOrNull()?.let { map.remove(it) }
        map[url] = true
    }
    fun contains(url: String): Boolean = map.containsKey(url)
    val size: Int get() = map.size
}

/** w1920 URLs that failed to load (undocumented TMDB size); shared by requests and prefetch. */
internal val FailedW1920Urls = BoundedUrlSet(64)

/** Decode size for a full-bleed backdrop: 1920x1080 on High tier, 960x540 on Compact. */
internal fun fullBleedDecodeSize(isCompact: Boolean): ImageDecodeSize =
    if (isCompact) ImageDecodeSize(960, 540) else ImageDecodeSize(1920, 1080)

/** Decode size for dimmed backdrops (Detail/Library/Search/Grid): 1280x720 / 960x540. */
internal fun standardBackdropDecodeSize(isCompact: Boolean): ImageDecodeSize =
    if (isCompact) ImageDecodeSize(960, 540) else ImageDecodeSize(1280, 720)

/**
 * Decode geometry for a card/backdrop request. Aspect-aware: landscape cards (episode stills,
 * Continue Watching) cap at 780x440 (Compact 640x360) instead of the portrait-poster 500 cap;
 * portrait posters keep 500x750 (Compact 360x540). [maxWidthPx] lowers the width cap further
 * (height scaled proportionally), e.g. Continue Watching <= 720.
 */
internal fun optimizedDecodeSize(
    url: String?,
    rawWidthPx: Int,
    rawHeightPx: Int,
    highQuality: Boolean,
    isCompact: Boolean,
    fullBleed: Boolean = false,
    maxWidthPx: Int? = null
): ImageDecodeSize {
    if (fullBleed) return fullBleedDecodeSize(isCompact)
    val isBackdrop = url?.contains("/w1280/") == true ||
        url?.contains("/w1920/") == true ||
        (highQuality && rawWidthPx >= rawHeightPx)
    if (isBackdrop) {
        val std = standardBackdropDecodeSize(isCompact)
        return if (maxWidthPx != null && maxWidthPx > 0 && std.width > maxWidthPx) {
            ImageDecodeSize(maxWidthPx, (std.height.toLong() * maxWidthPx / std.width).toInt().coerceAtLeast(1))
        } else std
    }
    val landscape = rawWidthPx > rawHeightPx
    val capW = if (landscape) (if (isCompact) 640 else 780) else (if (isCompact) 360 else 500)
    val capH = if (landscape) (if (isCompact) 360 else 440) else (if (isCompact) 540 else 750)
    var w = (rawWidthPx * 3 / 2).coerceIn(1, capW)
    var h = (rawHeightPx * 3 / 2).coerceIn(1, capH)
    if (maxWidthPx != null && maxWidthPx > 0 && w > maxWidthPx) {
        h = (h.toLong() * maxWidthPx / w).toInt().coerceAtLeast(1)
        w = maxWidthPx
    }
    return ImageDecodeSize(w, h)
}

/**
 * Builds a crystal-clear Coil 3 ImageRequest pinned to exact target pixel dimensions.
 * Uses Precision.EXACT + full 32-bit ARGB_8888 color (no RGB_565 banding or half-res inSampleSize=2
 * blur on 4K TVs), decoding full-screen w1280 backdrops at 1280x720 (matching [prefetchBackdrop])
 * and posters at 1.5x supersampled density (capped at 500x750) on standard/high-RAM devices;
 * landscape stills decode up to 780x440 (see [optimizedDecodeSize]).
 * On compact 1.5–2 GB TV sticks ([com.glassplayer.tv.hub.data.DeviceMemoryBudget.isCompact]), caps
 * backdrops at 960x540 and posters at 360x540 (still ARGB_8888, matching [prefetchBackdrop] cache
 * keys) to stay crisp without Coil memory-cache thrashing.
 *
 * [fullBleed] (Spatial hero, screensaver, launch overlay only): High tier loads the w1920 URL and
 * decodes 1920x1080; if w1920 fails (undocumented TMDB size) the request retries the w1280 URL.
 * Compact tier is unchanged (960x540). [maxDecodeWidthPx] caps the decoded width (Continue Watching).
 */
@Composable
fun rememberOptimizedImageRequest(
    context: Context,
    url: String?,
    widthDp: Dp,
    heightDp: Dp,
    highQuality: Boolean = false,
    crossfadeMs: Int = 120,
    fullBleed: Boolean = false,
    maxDecodeWidthPx: Int? = null
): ImageRequest? {
    val density = LocalDensity.current
    val isCompactRam = remember(context) { DisplayCapabilities.currentMemoryBudget(context).isCompact }
    val rawWidthPx = with(density) { widthDp.roundToPx().coerceAtLeast(1) }
    val rawHeightPx = with(density) { heightDp.roundToPx().coerceAtLeast(1) }
    val candidates = remember(url, fullBleed, isCompactRam) {
        if (fullBleed) backdropCandidates(url, isCompactRam) else listOfNotNull(url)
    }
    var failures by remember(candidates) { mutableStateOf(0) }
    val index = failures.coerceAtMost((candidates.size - 1).coerceAtLeast(0))
    val effectiveUrl = candidates.getOrNull(index)
    val size = optimizedDecodeSize(
        url = url,
        rawWidthPx = rawWidthPx,
        rawHeightPx = rawHeightPx,
        highQuality = highQuality,
        isCompact = isCompactRam,
        fullBleed = fullBleed,
        maxWidthPx = maxDecodeWidthPx
    )
    val widthPx = size.width
    val heightPx = size.height
    val hasNext = index < candidates.lastIndex
    return remember(context, effectiveUrl, widthPx, heightPx, crossfadeMs, hasNext) {
        effectiveUrl?.takeIf { it.isNotBlank() }?.let { validUrl ->
            val builder = ImageRequest.Builder(context)
                .data(validUrl)
                .size(widthPx, heightPx)
                .precision(Precision.EXACT)
                .scale(Scale.FILL)
                .allowRgb565(false)
                .crossfade(crossfadeMs)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
            if (hasNext) {
                builder.listener(object : ImageRequest.Listener {
                    override fun onError(request: ImageRequest, result: ErrorResult) {
                        FailedW1920Urls.add(validUrl)
                        failures = index + 1
                    }
                })
            }
            builder.build()
        }
    }
}

/**
 * Prefetches a backdrop into Coil's memory/disk cache at the exact ARGB_8888 decode
 * geometry used by Hero/Card views (1280x720 on standard/high-RAM devices, 960x540 on compact
 * sticks) so stepping left/right on Home hits memory cache at 0 ms. With [fullBleed] it uses the
 * same URL rewrite + decode size as `rememberOptimizedImageRequest(fullBleed = true)` (1920x1080
 * High / 960x540 Compact) and falls back to the w1280 URL if w1920 fails.
 */
fun prefetchBackdrop(context: Context, backdropUrl: String?, fullBleed: Boolean = false) {
    val app = context.applicationContext
    val isCompactRam = DisplayCapabilities.currentMemoryBudget(app).isCompact
    val size = if (fullBleed) fullBleedDecodeSize(isCompactRam) else standardBackdropDecodeSize(isCompactRam)
    val loader = SingletonImageLoader.get(app)
    submitBackdropPrefetch(backdropPrefetcher, backdropUrl, fullBleed, isCompactRam) { url, onError ->
        val builder = ImageRequest.Builder(app)
            .data(url)
            .size(size.width, size.height)
            .precision(Precision.EXACT)
            .scale(Scale.FILL)
            .allowRgb565(false)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
        if (onError != null) {
            builder.listener(object : ImageRequest.Listener {
                override fun onError(request: ImageRequest, result: ErrorResult) = onError()
            })
        }
        loader.enqueue(builder.build()).asPrefetchHandle()
    }
}

/**
 * Scheduler-side logic of [prefetchBackdrop] (Coil-free, unit-tested). Walks [backdropCandidates];
 * every request, including a fallback (= next candidate), goes through [scheduler] so it is deduped
 * by key, counted against maxInFlight and cancellable. The last candidate has no failure listener.
 */
internal fun submitBackdropPrefetch(
    scheduler: ImagePrefetchScheduler,
    backdropUrl: String?,
    fullBleed: Boolean,
    isCompact: Boolean,
    knownBad: BoundedUrlSet = FailedW1920Urls,
    enqueue: (url: String, onError: (() -> Unit)?) -> PrefetchHandle,
) {
    val list = if (fullBleed) backdropCandidates(backdropUrl, isCompact, knownBad) else listOfNotNull(backdropUrl?.takeIf { it.isNotBlank() })
    fun submitAt(i: Int) {
        val url = list.getOrNull(i) ?: return
        // Key includes fullBleed so 1280x720 and 1920x1080 prefetches of one URL don't dedupe each other.
        scheduler.submit(if (fullBleed) "$url|fb" else url) {
            enqueue(url, if (i < list.lastIndex) ({ knownBad.add(url); submitAt(i + 1) }) else null)
        }
    }
    submitAt(0)
}

/**
 * Warms the first posters of a row the user is about to enter (next/previous deck) at the same
 * decode geometry [rememberOptimizedImageRequest] uses for a [widthDp] x [heightDp] card, so the
 * first paint after a tab switch is a memory-cache hit instead of an empty card. Bounded and
 * superseded by the next call (fast tab scrolling cancels the stale row).
 */
fun prefetchPosters(context: Context, urls: List<String?>, widthDp: Int = 136, heightDp: Int = 204) {
    val app = context.applicationContext
    val density = app.resources.displayMetrics.density
    val isCompactRam = DisplayCapabilities.currentMemoryBudget(app).isCompact
    // Same rounding as rememberOptimizedImageRequest (Dp.roundToPx) so memory-cache keys match.
    val w = ((widthDp * density).roundToInt().coerceAtLeast(1) * 3 / 2).coerceIn(1, if (isCompactRam) 360 else 500)
    val h = ((heightDp * density).roundToInt().coerceAtLeast(1) * 3 / 2).coerceIn(1, if (isCompactRam) 540 else 750)
    posterPrefetcher.replace(urls) { url ->
        val request = ImageRequest.Builder(app)
            .data(url)
            .size(w, h)
            .precision(Precision.EXACT)
            .scale(Scale.FILL)
            .allowRgb565(false)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
        SingletonImageLoader.get(app).enqueue(request).asPrefetchHandle()
    }
}

private fun coil3.request.Disposable.asPrefetchHandle() = object : PrefetchHandle {
    override val isActive: Boolean get() = !this@asPrefetchHandle.isDisposed
    override fun cancel() = this@asPrefetchHandle.dispose()
}

private val backdropPrefetcher = ImagePrefetchScheduler(maxInFlight = 3)
private val posterPrefetcher = ImagePrefetchScheduler(maxInFlight = 8)

/**
 * Renders an official TMDB transparent PNG logo when available, falling back cleanly
 * to bold title text if [logoUrl] is null/blank or fails to load.
 * Always forces ARGB_8888 (`allowRgb565(false)`) to preserve alpha transparency.
 */
@Composable
fun HubTitleLogoOrText(
    title: String,
    logoUrl: String?,
    maxWidth: Dp,
    maxHeight: Dp,
    fallbackFontSize: TextUnit = 34.sp,
    fallbackLineHeight: TextUnit = 38.sp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val maxWidthPx = with(density) { maxWidth.roundToPx().coerceAtLeast(1) }
    val maxHeightPx = with(density) { maxHeight.roundToPx().coerceAtLeast(1) }
    var logoFailed by remember(logoUrl) { mutableStateOf(false) }
    val logoRequest = remember(context, logoUrl, maxWidthPx, maxHeightPx) {
        logoUrl?.takeIf { it.isNotBlank() }?.let { validUrl ->
            ImageRequest.Builder(context)
                .data(validUrl)
                .size(maxWidthPx, maxHeightPx)
                .allowRgb565(false)
                .crossfade(140)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }
    }

    if (logoRequest != null && !logoFailed) {
        Box(
            modifier = modifier
                .heightIn(max = maxHeight)
                .widthIn(max = maxWidth),
            contentAlignment = Alignment.CenterStart
        ) {
            AsyncImage(
                model = logoRequest,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                alignment = Alignment.CenterStart,
                onError = { logoFailed = true },
                modifier = Modifier
                    .heightIn(max = maxHeight)
                    .widthIn(max = maxWidth)
            )
        }
    } else {
        val palette = hubThemePalette(LocalHubThemeMode.current)
        Text(
            text = title,
            color = palette.textPrimary,
            fontSize = fallbackFontSize,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = fallbackLineHeight,
            textAlign = TextAlign.Start,
            modifier = modifier
        )
    }
}

/**
 * Real Android TV D-pad remote long-press handler.
 * Intercepts sustained OK/Enter key presses (and remote Menu/Info keys) before
 * [combinedClickable] sees the KeyUp so releasing OK after a long-press never triggers onClick.
 */
fun Modifier.tvLongPress(onLongClick: (() -> Unit)?): Modifier {
    if (onLongClick == null) return this
    return composed {
        val latestOnLongClick by rememberUpdatedState(onLongClick)
        var longPressFired by remember { mutableStateOf(false) }
        onPreviewKeyEvent { keyEvent ->
            val key = keyEvent.key
            val native = keyEvent.nativeKeyEvent
            val isConfirmKey = key == Key.DirectionCenter ||
                key == Key.Enter ||
                key == Key.NumPadEnter
            val isMenuOrInfo = native.keyCode == android.view.KeyEvent.KEYCODE_MENU ||
                native.keyCode == android.view.KeyEvent.KEYCODE_INFO

            when {
                keyEvent.type == KeyEventType.KeyDown && isMenuOrInfo -> {
                    latestOnLongClick()
                    true
                }
                keyEvent.type == KeyEventType.KeyDown && isConfirmKey -> {
                    if (native.isLongPress || native.repeatCount >= 1) {
                        if (!longPressFired) {
                            longPressFired = true
                            latestOnLongClick()
                        }
                        true
                    } else {
                        longPressFired = false
                        false
                    }
                }
                keyEvent.type == KeyEventType.KeyUp && isConfirmKey -> {
                    if (longPressFired) {
                        longPressFired = false
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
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
    onLongClick: (() -> Unit)? = null,
    maxDecodeWidthPx: Int? = null
) {
    val palette = hubThemePalette(LocalHubThemeMode.current)
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "poster_focus_scale"
    )
    val captionAlpha by animateFloatAsState(
        targetValue = if (focused) 1f else 0.58f,
        animationSpec = tween(120),
        label = "poster_caption_alpha"
    )
    val subtitleAlpha by animateFloatAsState(
        targetValue = if (focused) 0.85f else 0.45f,
        animationSpec = tween(120),
        label = "poster_subtitle_alpha"
    )
    val context = LocalContext.current
    val density = LocalDensity.current
    val imageRequest = rememberOptimizedImageRequest(context, posterUrl, width, height, maxDecodeWidthPx = maxDecodeWidthPx)
    val focusRimBrush = remember(palette.focusFill, width, height, density) {
        val maxDimPx = with(density) { maxOf(width, height).toPx().coerceAtLeast(1f) }
        // 28° diagonal specular catchlight (cos 28° ≈ 0.883, sin 28° ≈ 0.469)
        Brush.linearGradient(
            colors = listOf(
                palette.focusFill.copy(alpha = 0.95f),
                palette.focusFill.copy(alpha = 0.62f),
                palette.focusFill.copy(alpha = 0.35f),
                palette.focusFill.copy(alpha = 0.72f)
            ),
            start = Offset.Zero,
            end = Offset(maxDimPx * 0.883f, maxDimPx * 0.469f)
        )
    }

    Column(
        modifier = modifier
            .width(width)
            .zIndex(if (focused) 1f else 0f)
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused?.invoke()
            }
            .tvLongPress(onLongClick)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(14.dp))
                .background(palette.surface)
                .then(
                    if (focused) {
                        Modifier.border(
                            width = 2.dp,
                            brush = focusRimBrush,
                            shape = RoundedCornerShape(14.dp)
                        )
                    } else {
                        Modifier.border(
                            width = 1.dp,
                            color = palette.borderSubtle,
                            shape = RoundedCornerShape(14.dp)
                        )
                    }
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
                            if (palette.isLight) {
                                Brush.linearGradient(
                                    listOf(palette.surface, palette.pillSelectedFill)
                                )
                            } else {
                                Brush.linearGradient(
                                    listOf(Color(0xFF1F2636), Color(0xFF0E1118))
                                )
                            }
                        )
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = title,
                        color = palette.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Subtle top specular highlight rim when focused (Apple TV+ / Infuse tactile glass)
            if (focused) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.horizontalGradient(
                                0.0f to Color.Transparent,
                                0.2f to palette.focusFill.copy(alpha = 0.65f),
                                0.5f to palette.focusFill.copy(alpha = 0.92f),
                                0.8f to palette.focusFill.copy(alpha = 0.65f),
                                1.0f to Color.Transparent
                            )
                        )
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(palette.focusFill.copy(alpha = 0.14f), Color.Transparent)
                            )
                        )
                )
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
            color = palette.textPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.graphicsLayer { alpha = captionAlpha }
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                color = palette.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer { alpha = subtitleAlpha }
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

fun buildLanSubpageUrl(
    baseUrl: String,
    subPath: String,
    extraParams: Map<String, String> = emptyMap()
): String {
    val trimmedBase = baseUrl.trim()
    val qIdx = trimmedBase.indexOf('?')
    val origin = (if (qIdx >= 0) trimmedBase.substring(0, qIdx) else trimmedBase).trimEnd('/')
    val existingQuery = if (qIdx >= 0) trimmedBase.substring(qIdx + 1).trim().trimEnd('&') else ""
    val cleanSubPath = subPath.trim().trimStart('/')
    val fullPath = if (cleanSubPath.isEmpty()) origin else "$origin/$cleanSubPath"

    val queryParts = mutableListOf<String>()
    if (existingQuery.isNotEmpty()) {
        queryParts.add(existingQuery)
    }
    for ((rawKey, rawVal) in extraParams) {
        val key = rawKey.trim()
        if (key.isEmpty()) continue
        queryParts.add("${URLEncoder.encode(key, "UTF-8")}=${URLEncoder.encode(rawVal, "UTF-8")}")
    }
    return if (queryParts.isEmpty()) fullPath else "$fullPath?${queryParts.joinToString("&")}"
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
    val palette = hubThemePalette(LocalHubThemeMode.current)
    val successColor = if (palette.isLight) Color(0xFF15803D) else HubTokens.AccentSuccess
    val warnColor = if (palette.isLight) Color(0xFFB45309) else HubTokens.AccentWarn
    val dangerColor = if (palette.isLight) Color(0xFFB91C1C) else HubTokens.AccentDanger
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }
    BackHandler(onBack = onDismiss)

    val orderUrl = remember(lanServerUrl, queryTitle, queryYear) {
        val base = lanServerUrl?.takeIf { it.isNotBlank() } ?: return@remember null
        val qTitle = queryTitle?.trim()?.takeIf { it.isNotBlank() }
        val params = if (qTitle != null) {
            linkedMapOf(
                "title" to qTitle,
                "year" to queryYear?.toString().orEmpty()
            )
        } else {
            emptyMap()
        }
        buildLanSubpageUrl(base, "/order", params)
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
                .background(palette.surface)
                .border(1.5.dp, palette.borderSubtle, RoundedCornerShape(22.dp))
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
                        .background(palette.canvas),
                    contentAlignment = Alignment.Center
                ) {
                    if (lanServerError != null) {
                        Text(
                            text = "Server Error",
                            color = dangerColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        CircularProgressIndicator(color = palette.textPrimary, strokeWidth = 2.5.dp)
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Order Magnet to Real-Debrid",
                    color = palette.textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold
                )
                if (!titleHint.isNullOrBlank()) {
                    Text(
                        text = titleHint,
                        color = warnColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "Scan from your phone on the same Wi-Fi to paste a magnet link or infoHash. GlassPlayer will queue it to Real-Debrid Cloud and notify you the moment it's ready to play.",
                    color = palette.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
                Text(
                    text = orderUrl ?: lanServerError ?: "Starting local server on port 8765...",
                    color = if (lanServerError != null) dangerColor else successColor,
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
