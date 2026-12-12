package com.glassplayer.tv

import android.media.AudioManager
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.glassplayer.tv.hub.data.FamilySkipEngine
import com.glassplayer.tv.hub.data.FamilySkipRange
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.SkipAction
import com.glassplayer.tv.hub.data.SkipCategory
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import com.glassplayer.tv.hub.ui.HubViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

internal val SUPPORTED_AUTO_SUB_LANGS = setOf("en", "ar", "es", "fr", "de", "tr", "hi")
internal val SUPPORTED_AUTO_AUDIO_LANGS = setOf("en", "ar", "es", "fr")

internal fun canonicalPreferredSubtitleLang(rawLang: String?): String? {
    val norm = normalizedLang(rawLang)
    if (norm.isBlank()) return null
    val code = LANGUAGE_OPTIONS.firstOrNull { norm in it.aliases }?.code ?: norm
    return code.takeIf { it in SUPPORTED_AUTO_SUB_LANGS }
}

internal fun canonicalPreferredAudioLang(rawLang: String?): String? {
    val norm = normalizedLang(rawLang)
    if (norm.isBlank() || norm == "orig") return null
    val code = LANGUAGE_OPTIONS.firstOrNull { norm in it.aliases }?.code ?: norm
    return code.takeIf { it in SUPPORTED_AUTO_AUDIO_LANGS }
}

internal fun matchSubtitleTrackForLanguage(
    tracks: List<MediaTrack>,
    preferredLang: String
): MediaTrack? {
    val norm = normalizedLang(preferredLang)
    if (norm.isBlank() || norm == "off" || tracks.isEmpty()) return null
    val canonical = LANGUAGE_OPTIONS.firstOrNull { norm in it.aliases }?.code ?: norm
    val aliases = languageAliases(setOf(canonical)) + canonical + norm
    return tracks.firstOrNull { !it.forced && normalizedLang(it.lang) in aliases }
        ?: tracks.firstOrNull { normalizedLang(it.lang) in aliases }
}

internal fun matchAudioTrackForLanguage(
    tracks: List<MediaTrack>,
    preferredLang: String
): MediaTrack? {
    val norm = normalizedLang(preferredLang)
    if (norm.isBlank() || norm == "orig" || tracks.isEmpty()) return null
    val canonical = LANGUAGE_OPTIONS.firstOrNull { norm in it.aliases }?.code ?: norm
    val aliases = languageAliases(setOf(canonical)) + canonical + norm
    return tracks.firstOrNull { !it.external && normalizedLang(it.lang) in aliases }
        ?: tracks.firstOrNull { normalizedLang(it.lang) in aliases }
}

internal fun resolveLocalSrtFile(rawUriOrPath: String?): File? {
    val raw = rawUriOrPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val path = if (raw.startsWith("file://", ignoreCase = true)) {
        runCatching { Uri.parse(raw).path }.getOrNull()
    } else if (!raw.contains("://")) {
        raw
    } else {
        null
    } ?: return null
    return File(path).takeIf { it.exists() && it.isFile }
}

/**
 * Applies user-preferred audio and subtitle languages automatically once playback tracks load:
 * 1) Audio: reads [PlayerPrefs.preferredAudioLanguage]; when not `"orig"` and non-blank, matches
 *    embedded audio tracks using language aliases (`en`/`eng`, `ar`/`ara`, `es`/`spa`, `fr`/`fre`/`fra`)
 *    and selects the match once per media session if not already active.
 * 2) Subtitles: reads [PlayerPrefs.preferredSubtitleLanguage] (`"off"` leaves subs off); matches
 *    embedded subtitle tracks first, or auto-fetches an external `.srt` when enabled.
 */
@Composable
internal fun PlayerAutoTrackSelectionEffect(
    request: MediaRequest,
    engine: PlayerEngine,
    activeEngineProvider: () -> PlayerEngine?,
    uiState: PlayerUiState,
    prefs: PlayerPrefs,
    hubSession: HubPlaybackSession?,
    hubViewModel: HubViewModel?,
    preferredShowAudioLang: String?,
    preferredShowSubsOff: Boolean,
    onAutoRescueMissingSubtitles: ((preferredLang: String, onLoaded: (uri: String, label: String, lang: String?) -> Unit) -> Unit)?,
    onExternalSrtResolved: (File) -> Unit,
    onShowToast: (String) -> Unit
) {
    // Auto-Configured Audio Language
    var autoAudioSelected by remember(request) { mutableStateOf(false) }
    val audioTrackCount = uiState.audioTracks.size
    LaunchedEffect(
        request,
        audioTrackCount,
        preferredShowAudioLang
    ) {
        if (autoAudioSelected) return@LaunchedEffect
        if (!preferredShowAudioLang.isNullOrBlank()) return@LaunchedEffect
        if (!request.externalAudioUrl.isNullOrBlank()) return@LaunchedEffect
        val prefAudioLang = prefs.preferredAudioLanguage.trim().lowercase()
        if (prefAudioLang == "orig" || prefAudioLang.isBlank()) return@LaunchedEffect
        if (audioTrackCount == 0) return@LaunchedEffect

        val currentEngine = activeEngineProvider() ?: engine
        val tracks = currentEngine.state.value.audioTracks
        val matched = matchAudioTrackForLanguage(tracks, prefAudioLang)
        if (matched != null) {
            autoAudioSelected = true
            if (!matched.selected) {
                currentEngine.selectAudioTrack(matched.id)
            }
        }
    }

    // Auto-Configured Subtitles (Arabic / English / User Preference)
    var autoEmbeddedSelected by remember(request) { mutableStateOf(false) }
    var autoDownloadAttempted by remember(request) { mutableStateOf(false) }
    val durationReady = uiState.durationSec > 0.0
    val hasSubtitleTracks = uiState.subtitleTracks.isNotEmpty()
    LaunchedEffect(
        request,
        hasSubtitleTracks,
        durationReady,
        preferredShowSubsOff
    ) {
        if (preferredShowSubsOff) return@LaunchedEffect
        val prefLang = prefs.preferredSubtitleLanguage.trim().lowercase()
        if (prefLang == "off" || prefLang.isBlank()) return@LaunchedEffect
        if (!hasSubtitleTracks && !durationReady) return@LaunchedEffect

        delay(1_200L)
        val currentEngine = activeEngineProvider() ?: engine
        val tracks = currentEngine.state.value.subtitleTracks
        val embeddedMatch = matchSubtitleTrackForLanguage(tracks, prefLang)
        if (embeddedMatch != null) {
            if (!autoEmbeddedSelected) {
                autoEmbeddedSelected = true
                if (!embeddedMatch.selected) {
                    currentEngine.selectSubtitleTrack(embeddedMatch.id)
                }
            }
            return@LaunchedEffect
        }

        if (!durationReady || autoDownloadAttempted || !prefs.autoDownloadSubtitles) {
            return@LaunchedEffect
        }
        autoDownloadAttempted = true

        if (hubSession != null && hubViewModel != null) {
            val downloaded = hubViewModel.autoFetchPreferredSubtitle(hubSession, prefLang)
            if (downloaded != null && downloaded.exists()) {
                onExternalSrtResolved(downloaded)
                activeEngineProvider()?.addAndSelectExternalSubtitle(
                    Uri.fromFile(downloaded).toString(),
                    "Auto · ${prefLang.uppercase()}",
                    prefLang
                )
                onShowToast("Auto-loaded ${prefLang.uppercase()} subtitles")
            }
        } else if (onAutoRescueMissingSubtitles != null) {
            onAutoRescueMissingSubtitles(prefLang) { uri, label, lang ->
                resolveLocalSrtFile(uri)?.let(onExternalSrtResolved)
                activeEngineProvider()?.addAndSelectExternalSubtitle(uri, label, lang)
            }
        }
    }
}

/**
 * Live Family Skip & Offline Subtitle Profanity Mute Runner.
 * Parses local `.srt` profanity ranges when [PlayerPrefs.familyMuteProfanity] is enabled and loads
 * EDL/JSON skip lists from [PlayerPrefs.familySkipListUrl] when [PlayerPrefs.familyAutoSkipExplicit]
 * is enabled. Automatically restores `STREAM_MUSIC` mute state past ranges and on engine disposal.
 */
@Composable
internal fun FamilySkipRuntimeEffect(
    request: MediaRequest,
    engine: PlayerEngine,
    uiState: PlayerUiState,
    prefs: PlayerPrefs,
    audioManager: AudioManager,
    activeExternalSrtFile: File?,
    onShowToast: (String) -> Unit
) {
    var profanityRanges by remember(request) { mutableStateOf<List<FamilySkipRange>>(emptyList()) }
    LaunchedEffect(request, activeExternalSrtFile, prefs.familyMuteProfanity) {
        if (!prefs.familyMuteProfanity) {
            profanityRanges = emptyList()
            return@LaunchedEffect
        }
        val srtFile = activeExternalSrtFile ?: return@LaunchedEffect
        profanityRanges = withContext(Dispatchers.IO) {
            runCatching {
                if (srtFile.exists() && srtFile.length() in 1L..5_000_000L) {
                    FamilySkipEngine.parseSrtProfanityRanges(srtFile.readText(Charsets.UTF_8))
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())
        }
    }

    var explicitSkipRanges by remember(request) { mutableStateOf<List<FamilySkipRange>>(emptyList()) }
    LaunchedEffect(request, prefs.familyAutoSkipExplicit, prefs.familySkipListUrl) {
        val rawUrl = prefs.familySkipListUrl.trim()
        if (!prefs.familyAutoSkipExplicit || rawUrl.isBlank()) {
            explicitSkipRanges = emptyList()
            return@LaunchedEffect
        }
        explicitSkipRanges = withContext(Dispatchers.IO) {
            runCatching {
                val safeUrl = LanConfigServer.validateFamilySkipListUrl(rawUrl)
                    ?.takeIf { it.isNotBlank() }
                    ?: return@runCatching emptyList()
                val httpReq = okhttp3.Request.Builder().url(safeUrl).get().build()
                val body = HubHttpClient.shared.newCall(httpReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching emptyList()
                    resp.body?.string().orEmpty()
                }
                val trimmed = body.trimStart()
                if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    FamilySkipEngine.parseSkipJson(trimmed)
                } else {
                    FamilySkipEngine.parseEdl(body)
                }
            }.getOrDefault(emptyList())
        }
    }

    val familyRanges = remember(profanityRanges, explicitSkipRanges) {
        profanityRanges + explicitSkipRanges
    }
    val enabledFamilyCategories = remember(prefs.familyMuteProfanity, prefs.familyAutoSkipExplicit) {
        buildSet {
            if (prefs.familyMuteProfanity) add(SkipCategory.PROFANITY)
            if (prefs.familyAutoSkipExplicit) {
                add(SkipCategory.NUDITY)
                add(SkipCategory.SEX)
                add(SkipCategory.GORE)
                add(SkipCategory.CUSTOM)
            }
        }
    }

    var familyMutedByRunner by remember(engine) { mutableStateOf(false) }
    var savedStreamVolume by remember(engine) { mutableIntStateOf(-1) }
    var lastFamilyRangeKey by remember(engine) { mutableStateOf<String?>(null) }

    fun restoreFamilyMuteIfNeeded() {
        if (familyMutedByRunner) {
            familyMutedByRunner = false
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    audioManager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_UNMUTE,
                        0
                    )
                } else if (savedStreamVolume >= 0) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedStreamVolume, 0)
                }
            }
            savedStreamVolume = -1
        }
    }

    DisposableEffect(engine) {
        onDispose {
            restoreFamilyMuteIfNeeded()
        }
    }

    LaunchedEffect(uiState.positionSec, uiState.isPaused, familyRanges, enabledFamilyCategories) {
        if (familyRanges.isEmpty() || enabledFamilyCategories.isEmpty()) {
            restoreFamilyMuteIfNeeded()
            return@LaunchedEffect
        }
        val active = FamilySkipEngine.findActiveRange(
            positionSec = uiState.positionSec,
            ranges = familyRanges,
            enabledCategories = enabledFamilyCategories
        )
        if (active == null) {
            restoreFamilyMuteIfNeeded()
            return@LaunchedEffect
        }
        when (active.action) {
            SkipAction.SKIP -> {
                restoreFamilyMuteIfNeeded()
                val rangeKey = "skip:${active.startSec}:${active.endSec}:${active.category}"
                if (!uiState.isPaused && lastFamilyRangeKey != rangeKey) {
                    lastFamilyRangeKey = rangeKey
                    val maxTarget = if (uiState.durationSec > 0.0) uiState.durationSec else active.endSec + 0.25
                    val targetSec = (active.endSec + 0.25).coerceAtMost(maxTarget)
                    engine.seekAbsolute(targetSec)
                    val label = active.label.ifBlank {
                        active.category.name.lowercase().replaceFirstChar { it.uppercase() }
                    }
                    onShowToast("Family Skip · $label")
                }
            }
            SkipAction.MUTE -> {
                if (!uiState.isPaused && !familyMutedByRunner) {
                    familyMutedByRunner = true
                    runCatching {
                        savedStreamVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            audioManager.adjustStreamVolume(
                                AudioManager.STREAM_MUSIC,
                                AudioManager.ADJUST_MUTE,
                                0
                            )
                        } else {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                        }
                    }
                }
            }
            SkipAction.WARN -> {
                val rangeKey = "warn:${active.startSec}:${active.endSec}"
                if (lastFamilyRangeKey != rangeKey) {
                    lastFamilyRangeKey = rangeKey
                    val label = active.label.ifBlank {
                        active.category.name.lowercase().replaceFirstChar { it.uppercase() }
                    }
                    onShowToast("Advisory · $label")
                }
            }
        }
    }
}

/**
 * Theatrical Backdrop-to-Video Launch Overlay.
 * Renders the cached TMDB backdrop (matching [prefetchBackdrop]'s 960x540 RGB_565 cache key,
 * with crossfade disabled) or a dark cinema gradient on frame 0, then fades out cleanly in 260ms
 * once the decoder delivers the first video frame. Non-focusable so it never intercepts Back or HUD.
 */
@Composable
internal fun TheatricalLaunchOverlay(
    visible: Boolean,
    backdropUrl: String?,
    title: String,
    episodeSubtitle: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val imageRequest = remember(context, backdropUrl) {
        backdropUrl?.takeIf { it.isNotBlank() }?.let { validUrl ->
            ImageRequest.Builder(context)
                .data(validUrl)
                .size(960, 540)
                .precision(Precision.INEXACT)
                .scale(Scale.FILL)
                .allowRgb565(true)
                .crossfade(false)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = EnterTransition.None,
        exit = fadeOut(tween(260)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF141821),
                            Color(0xFF0A0D13),
                            Color(0xFF050608)
                        )
                    )
                )
        ) {
            if (imageRequest != null) {
                AsyncImage(
                    model = imageRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Subtle cinema dark scrim so lower-left typography stays effortlessly legible
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Black.copy(alpha = 0.22f),
                                0.55f to Color.Black.copy(alpha = 0.36f),
                                1.0f to Color.Black.copy(alpha = 0.84f)
                            )
                        )
                    )
            )

            // Lower-left title & optional episode subtitle (clear of MinimalGlassOverlay's center spinner)
            if (title.isNotBlank() || !episodeSubtitle.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 52.dp, end = 52.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (title.isNotBlank()) {
                        Text(
                            text = title,
                            color = Color.White.copy(alpha = 0.96f),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!episodeSubtitle.isNullOrBlank()) {
                        Text(
                            text = episodeSubtitle,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Whisper-thin 2dp progress bar along the bottom edge
            LinearProgressIndicator(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(2.dp),
                color = Color.White.copy(alpha = 0.78f),
                trackColor = Color.White.copy(alpha = 0.14f)
            )
        }
    }
}
