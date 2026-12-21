package com.glassplayer.tv

import android.content.Context
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import androidx.compose.foundation.layout.size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.joinMeta
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Paused Frame stages: the HUD calms into a pure frame, then drifts, then goes quiet. */
enum class PauseStage { Hud, PureFrame, Drift, Gallery }

internal const val PURE_FRAME_AT_MS = 6_000L
internal const val DRIFT_AT_MS = 60_000L
internal const val GALLERY_AT_MS = 180_000L
internal const val OLED_DIM_AT_MS = 300_000L
private const val FADE_MS = 900
private const val PAUSE_LOGO_W_DP = 240
private const val PAUSE_LOGO_H_DP = 72
private const val DRIFT_DP = 16f
private const val DRIFT_PERIOD_MS = 120_000
private val CaptionInk = Color(0xFFE6E6E6) // never pure white

/** Idle time since the last key/touch; any interaction resets it to 0, which restores [PauseStage.Hud]. */
internal fun pauseIdleMs(nowMs: Long, lastInputMs: Long): Long = (nowMs - lastInputMs).coerceAtLeast(0L)

fun pauseStageFor(idleMs: Long): PauseStage = when {
    idleMs >= GALLERY_AT_MS -> PauseStage.Gallery
    idleMs >= DRIFT_AT_MS -> PauseStage.Drift
    idleMs >= PURE_FRAME_AT_MS -> PauseStage.PureFrame
    else -> PauseStage.Hud
}

internal fun captionAlphaFor(stage: PauseStage): Float = when (stage) {
    PauseStage.Hud, PauseStage.Gallery -> 0f
    PauseStage.PureFrame -> 1f
    PauseStage.Drift -> 0.7f
}

/** Vignette strength outside the HUD (the HUD draws its own); halves in Gallery. */
internal fun vignetteStrengthFor(stage: PauseStage): Float = when (stage) {
    PauseStage.Hud -> 0f
    PauseStage.Gallery -> 0.5f
    else -> 1f
}

/** Slow Lissajous (x:y = 2:3) over [DRIFT_PERIOD_MS]; [phase] runs 0..2π. Offsets in dp, within ±16. */
internal fun driftOffsetDp(phase: Float): Pair<Float, Float> = DRIFT_DP * sin(2f * phase) to DRIFT_DP * sin(3f * phase)

/** Opt-in OLED burn-in guard (not user-exposed): 70% brightness (30% black) from +5 min idle. */
internal fun oledDimTarget(idleMs: Long, enabled: Boolean): Float = if (enabled && idleMs >= OLED_DIM_AT_MS) 0.30f else 0f

/** Caption lines. [episodeLine] is line 2, [castLine] is the optional line 4 (plain text). */
data class PauseCaption(val logoUrl: String?, val episodeLine: String?, val castLine: String?)

internal fun formatRuntime(min: Int, words: PauseWords = PauseWords()): String =
    if (min >= 60) String.format(words.hoursMinutes, min / 60, min % 60) else String.format(words.runtimeMinutes, min)

fun buildPauseCaption(
    logoUrl: String?,
    season: Int?,
    episode: Int?,
    episodeTitle: String?,
    year: Int?,
    runtimeMin: Int?,
    castNames: List<String>,
    words: PauseWords = PauseWords(),
    lang: LabelLang = LabelLang.EN
): PauseCaption {
    val line2Parts = if (season != null && episode != null) {
        listOfNotNull(String.format(words.season, season), String.format(words.episode, episode), episodeTitle?.takeIf { it.isNotBlank() }?.let { "\"$it\"" })
    } else {
        listOfNotNull(year?.toString(), runtimeMin?.takeIf { it > 0 }?.let { formatRuntime(it, words) })
    }
    val line2 = joinMeta(line2Parts, lang).ifEmpty { null }
    val cast = castNames.filter { it.isNotBlank() }.take(3).let { joinMeta(it, lang) }.ifEmpty { null }
    return PauseCaption(logoUrl?.takeIf { it.isNotBlank() }, line2, cast)
}

/** `47 min left · ends 11:42 PM`, honoring 12/24 h; reuses the HUD's [formatEndsAt]. */
fun formatRemainingLine(
    remainingMs: Long,
    nowMs: Long,
    is24h: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
    words: PauseWords = PauseWords()
): String {
    val mins = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
    val left = if (mins >= 60) String.format(words.hoursMinutes, mins / 60, mins % 60) else String.format(words.minutesLeft, mins)
    val now = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalTime()
    return String.format(words.leftEnds, left, formatEndsAt(remainingMs / 1000.0, is24h, now))
}

/** One source of truth for the caption logo request, shared by the play-start prefetch and the caption. */
data class PauseLogoSpec(val url: String, val widthPx: Int, val heightPx: Int)

fun pauseLogoSpec(logoUrl: String?, density: Float): PauseLogoSpec? {
    val url = logoUrl?.takeIf { it.isNotBlank() } ?: return null
    // Same rounding as Dp.roundToPx in HubTitleLogoOrText, so memory-cache keys match.
    return PauseLogoSpec(
        url,
        (PAUSE_LOGO_W_DP * density).roundToInt().coerceAtLeast(1),
        (PAUSE_LOGO_H_DP * density).roundToInt().coerceAtLeast(1)
    )
}

/**
 * The single request builder for both the prefetch and the caption, so cache keys match.
 * Coil 3.0.4 has no networkCachePolicy; when the network is not allowed we send
 * `Cache-Control: only-if-cached` (OkHttp answers with a synthetic 504 without touching the network;
 * Coil consults its own memory/disk cache before fetching). Request headers are not part of Coil's
 * memory-cache key (only memoryCacheKeyExtras are), so key parity with the prefetch should hold.
 * RISK: not verified against the 3.0.4 sources here; the prefetch deliberately carries no headers.
 */
internal fun pauseLogoRequest(context: Context, spec: PauseLogoSpec, networkAllowed: Boolean): ImageRequest =
    ImageRequest.Builder(context)
        .data(spec.url)
        .size(spec.widthPx, spec.heightPx)
        .allowRgb565(false)
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.ENABLED)
        .apply {
            if (!networkAllowed) {
                httpHeaders(NetworkHeaders.Builder().add("Cache-Control", "only-if-cached").build())
            }
        }
        .build()

/** Warms Coil's caches at play start so pausing never touches the network. */
fun prefetchPauseLogo(context: Context, logoUrl: String?) {
    val spec = pauseLogoSpec(logoUrl, context.resources.displayMetrics.density) ?: return
    val app = context.applicationContext
    SingletonImageLoader.get(app).enqueue(pauseLogoRequest(app, spec, networkAllowed = true))
}

/**
 * Any key while the HUD is hidden (pure frame/drift/gallery) only wakes the HUD and is consumed,
 * so Back/OK/arrows/voice never act on an invisible HUD. Media transport keys also wake it but
 * then fall through to normal handling.
 */
internal fun wakeConsumesKey(stage: PauseStage, isMediaTransportKey: Boolean): Boolean =
    stage != PauseStage.Hud && !isMediaTransportKey

// Radial (stop, alpha) pairs for the bottom-left vignette: radius 70% of width, centred on (0, 1).
// Fully transparent from 75% of the radius, so the frame centre is never darkened.
private val RadialStops = arrayOf(0f to 0.55f, 0.35f to 0.28f, 0.75f to 0f)
private const val BOTTOM_BAND_DP = 120f
private const val BOTTOM_BAND_ALPHA = 0.45f
private const val TOP_BAND_DP = 140f
private const val TOP_BAND_ALPHA = 0.40f

/** Pure mirror of [pausedBottomVignette] used by tests (band height in px). */
internal fun bottomVignetteAlphaAt(x: Float, y: Float, w: Float, h: Float, bandPx: Float): Float {
    val t = hypot(x, h - y) / (0.7f * w)
    var radial = 0f
    for (i in 1 until RadialStops.size) {
        val (s0, a0) = RadialStops[i - 1]
        val (s1, a1) = RadialStops[i]
        if (t <= s1) { radial = a0 + (a1 - a0) * ((t - s0) / (s1 - s0)); break }
    }
    val band = (((y - (h - bandPx)) / bandPx).coerceIn(0f, 1f)) * BOTTOM_BAND_ALPHA
    return 1f - (1f - radial) * (1f - band)
}

/** Bottom-start radial + 120 dp bottom band. Replaces the flat 250 dp @85% band. Zero at frame centre. */
fun Modifier.pausedBottomVignette(): Modifier = drawBehind {
    drawRect(
        Brush.radialGradient(
            *RadialStops.map { (s, a) -> s to Color.Black.copy(alpha = a) }.toTypedArray(),
            center = Offset(size.width * visualFraction(0f, layoutDirection == LayoutDirection.Rtl), size.height),
            radius = size.width * 0.7f
        )
    )
    val band = BOTTOM_BAND_DP.dp.toPx()
    drawRect(
        Brush.verticalGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = BOTTOM_BAND_ALPHA)),
            startY = size.height - band,
            endY = size.height
        ),
        topLeft = Offset(0f, size.height - band),
        size = Size(size.width, band)
    )
}

/** Top band: at most 40% black over 140 dp (was 190 dp @78%). */
fun Modifier.pausedTopVignette(): Modifier = drawBehind {
    val band = TOP_BAND_DP.dp.toPx()
    drawRect(
        Brush.verticalGradient(listOf(Color.Black.copy(alpha = TOP_BAND_ALPHA), Color.Transparent), startY = 0f, endY = band),
        size = Size(size.width, band)
    )
}

/**
 * Pure-frame layer: shaped bottom-left vignette plus the quiet bottom-left caption, faded in/out
 * by [stage]. Draws nothing in [PauseStage.Hud] (the HUD owns the screen then). No blur, no boxes.
 */
@Composable
fun PausedFrameOverlay(
    stage: PauseStage,
    caption: PauseCaption?,
    title: String,
    remainingLine: String?,
    insetDp: Int = 0,
    oledDimEnabled: Boolean = false,
    /** The HDR chip ("HDR10", "HDR10+", "HLG", "Dolby Vision"); blank = nothing drawn. */
    hdrBadge: String = "",
    modifier: Modifier = Modifier
) {
    val fade = tween<Float>(FADE_MS, easing = LinearOutSlowInEasing)
    val vignette by animateFloatAsState(vignetteStrengthFor(stage), fade, label = "pauseVignette")
    val captionAlpha by animateFloatAsState(captionAlphaFor(stage), fade, label = "pauseCaption")
    val driftAmount by animateFloatAsState(if (stage == PauseStage.Drift) 1f else 0f, fade, label = "pauseDrift")
    // The infinite transition only runs while drifting (or fading out of it); otherwise no per-frame work.
    val phaseState = if (stage == PauseStage.Drift || driftAmount > 0f) {
        rememberInfiniteTransition(label = "pauseDriftPath").animateFloat(
            0f, (2 * PI).toFloat(), infiniteRepeatable(tween(DRIFT_PERIOD_MS, easing = LinearEasing)), label = "pauseDriftPhase"
        )
    } else null
    var dimReached by remember { mutableStateOf(false) }
    LaunchedEffect(stage, oledDimEnabled) {
        dimReached = false
        if (oledDimEnabled && stage == PauseStage.Gallery) {
            delay(OLED_DIM_AT_MS - GALLERY_AT_MS)
            dimReached = true
        }
    }
    val dim by animateFloatAsState(oledDimTarget(if (dimReached) OLED_DIM_AT_MS else 0L, oledDimEnabled), tween(8_000), label = "pauseOledDim")

    Box(modifier.fillMaxSize()) {
        if (vignette > 0f) Box(Modifier.fillMaxSize().graphicsLayer { alpha = vignette }.pausedBottomVignette())
        if (captionAlpha > 0f) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = (56 + insetDp).dp, end = (56 + insetDp).dp, bottom = (56 + insetDp).dp)
                    .graphicsLayer {
                        val (dx, dy) = driftOffsetDp(phaseState?.value ?: 0f)
                        translationX = dx * driftAmount * density
                        translationY = dy * driftAmount * density
                        alpha = captionAlpha
                    },
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val logo = caption?.logoUrl
                var logoFailed by remember(logo) { mutableStateOf(false) }
                val ctx = LocalContext.current
                val density = LocalDensity.current.density
                val logoRequest = remember(ctx, logo, density) {
                    pauseLogoSpec(logo, density)?.let { pauseLogoRequest(ctx, it, networkAllowed = false) }
                }
                if (logoRequest != null && !logoFailed) {
                    AsyncImage(
                        model = logoRequest,
                        contentDescription = title,
                        modifier = Modifier.size(PAUSE_LOGO_W_DP.dp, PAUSE_LOGO_H_DP.dp),
                        alignment = Alignment.CenterStart,
                        contentScale = ContentScale.Fit,
                        alpha = 0.9f,
                        onError = { logoFailed = true }
                    )
                } else {
                    // "Now Playing" is the engines' placeholder for an unknown title.
                    val shownTitle = if (title == "Now Playing") stringResource(R.string.hud_title_unknown) else title
                    Text(shownTitle, color = CaptionInk, fontSize = 30.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                caption?.episodeLine?.let { Text(it, color = CaptionInk.copy(alpha = 0.78f), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                // Quiet chip line (start-aligned, so it mirrors under RTL like the title and episode lines).
                if (hdrBadge.isNotBlank()) {
                    Text(hdrBadge, color = CaptionInk.copy(alpha = 0.66f), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
                remainingLine?.let {
                    Text(it, color = CaptionInk.copy(alpha = 0.60f), style = TextStyle(fontSize = 14.sp, fontFeatureSettings = "tnum"))
                }
                caption?.castLine?.let { Text(it, color = CaptionInk.copy(alpha = 0.52f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        if (dim > 0f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
    }
}
