package com.glassplayer.tv

import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import com.glassplayer.tv.hub.ui.HubMotion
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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import com.glassplayer.tv.hub.data.LanguageCodes
import com.glassplayer.tv.hub.data.SkipAction
import com.glassplayer.tv.hub.data.SkipCategory
import com.glassplayer.tv.hub.ui.HubPlaybackSession
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.forCurrentViewer
import com.glassplayer.tv.hub.data.audioLanguageOrder
import com.glassplayer.tv.hub.data.firstDownloaded
import com.glassplayer.tv.hub.data.subtitleFallbackLang
import com.glassplayer.tv.hub.data.uiLanguage
import com.glassplayer.tv.hub.ui.rememberOptimizedImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal const val FAMILY_SKIP_MAX_BODY_BYTES = 512 * 1024 // 512 KiB hard cap
private const val FAMILY_SKIP_COOLDOWN_MS = 1_500L
private const val FAMILY_SKIP_REWIND_CLEAR_SEC = 3.0

internal val SUPPORTED_AUTO_SUB_LANGS = setOf("en", "ar", "es", "fr", "de", "tr", "hi")
internal val SUPPORTED_AUTO_AUDIO_LANGS = setOf("en", "ar", "es", "fr", "de", "ja", "ko", "tr", "hi")

internal fun isPrivateOrReservedInetAddress(addr: InetAddress): Boolean {
    if (addr.isAnyLocalAddress ||
        addr.isLoopbackAddress ||
        addr.isLinkLocalAddress ||
        addr.isSiteLocalAddress ||
        addr.isMulticastAddress
    ) {
        return true
    }
    return when (addr) {
        is Inet4Address -> isPrivateOrReservedIpv4Bytes(addr.address)
        is Inet6Address -> {
            val b = addr.address
            if (b.size != 16) return true
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // fc00::/7 Unique Local Address (ULA)
            if ((b0 and 0xFE) == 0xFC) return true
            // fe80::/10 Link-Local
            if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
            // ::ffff:0:0/96 IPv4-mapped IPv6
            val isIpv4Mapped = (0 until 10).all { b[it].toInt() == 0 } &&
                (b[10].toInt() and 0xFF) == 0xFF &&
                (b[11].toInt() and 0xFF) == 0xFF
            if (isIpv4Mapped) {
                return isPrivateOrReservedIpv4Bytes(byteArrayOf(b[12], b[13], b[14], b[15]))
            }
            // 64:ff9b::/96 NAT64 well-known prefix
            val isNat64 = b0 == 0x00 && b1 == 0x64 &&
                (b[2].toInt() and 0xFF) == 0xFF &&
                (b[3].toInt() and 0xFF) == 0x9B &&
                (4 until 12).all { b[it].toInt() == 0 }
            if (isNat64) {
                return isPrivateOrReservedIpv4Bytes(byteArrayOf(b[12], b[13], b[14], b[15]))
            }
            false
        }
        else -> true
    }
}

private fun isPrivateOrReservedIpv4Bytes(b: ByteArray): Boolean {
    if (b.size != 4) return true
    val b0 = b[0].toInt() and 0xFF
    val b1 = b[1].toInt() and 0xFF
    val b2 = b[2].toInt() and 0xFF
    return when {
        b0 == 0 -> true // 0.0.0.0/8 unspecified
        b0 == 10 -> true // 10.0.0.0/8 RFC1918
        b0 == 100 && b1 in 64..127 -> true // 100.64.0.0/10 CGNAT / Tailscale
        b0 == 127 -> true // 127.0.0.0/8 loopback
        b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 link-local / metadata
        b0 == 172 && b1 in 16..31 -> true // 172.16.0.0/12 RFC1918
        b0 == 192 && b1 == 168 -> true // 192.168.0.0/16 RFC1918
        b0 == 192 && b1 == 0 && b2 == 0 -> true // 192.0.0.0/24 IETF protocol assignments
        b0 == 192 && b1 == 0 && b2 == 2 -> true // 192.0.2.0/24 TEST-NET-1
        b0 == 198 && b1 in 18..19 -> true // 198.18.0.0/15 benchmark
        b0 == 198 && b1 == 51 && b2 == 100 -> true // 198.51.100.0/24 TEST-NET-2
        b0 == 203 && b1 == 0 && b2 == 113 -> true // 203.0.113.0/24 TEST-NET-3
        b0 >= 224 -> true // multicast & reserved
        else -> false
    }
}

internal fun readBoundedUtf8(
    input: InputStream,
    maxBytes: Int = FAMILY_SKIP_MAX_BODY_BYTES
): String? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
        val read = input.read(buf)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buf, 0, read)
    }
    return out.toString(Charsets.UTF_8.name())
}

private val familySkipDns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val resolved = Dns.SYSTEM.lookup(hostname)
        if (resolved.isEmpty() || resolved.any { isPrivateOrReservedInetAddress(it) }) {
            throw UnknownHostException("Blocked non-public address for family skip list host")
        }
        return resolved
    }
}

private val familySkipHttpClient: OkHttpClient by lazy {
    HubHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(10, TimeUnit.SECONDS)
        .dns(familySkipDns)
        .build()
}

internal fun canonicalPreferredSubtitleLang(rawLang: String?): String? {
    val code = LanguageCodes.normalize(rawLang)
    if (code.isBlank()) return null
    return code.takeIf { it in SUPPORTED_AUTO_SUB_LANGS }
}

internal fun canonicalPreferredAudioLang(rawLang: String?): String? {
    val code = LanguageCodes.normalize(rawLang)
    if (code.isBlank() || code == "orig") return null
    return code.takeIf { it in SUPPORTED_AUTO_AUDIO_LANGS }
}

private val FORCED_OR_PARTIAL_SUBTITLE_TITLE_REGEX = Regex(
    "(?i)(?:\\bforced\\b|\\bforeign\\b|\\bsigns\\b|\\bsongs\\b)"
)

internal fun isForcedOrPartialSubtitleTrack(track: MediaTrack): Boolean =
    track.forced || FORCED_OR_PARTIAL_SUBTITLE_TITLE_REGEX.containsMatchIn(track.title)

internal fun shouldAutoDownloadSubtitles(
    embeddedMatch: MediaTrack?,
    autoDownloadSubtitles: Boolean
): Boolean = autoDownloadSubtitles && (embeddedMatch == null || isForcedOrPartialSubtitleTrack(embeddedMatch))

internal fun matchSubtitleTrackForLanguage(
    tracks: List<MediaTrack>,
    preferredLang: String
): MediaTrack? {
    val canonical = LanguageCodes.normalize(preferredLang)
    if (canonical.isBlank() || canonical == "off" || tracks.isEmpty()) return null
    return tracks.firstOrNull { !isForcedOrPartialSubtitleTrack(it) && LanguageCodes.matches(it.lang, it.title, canonical) }
        ?: tracks.firstOrNull { !it.forced && LanguageCodes.matches(it.lang, it.title, canonical) }
        ?: tracks.firstOrNull { LanguageCodes.matches(it.lang, it.title, canonical) }
}

internal fun matchAudioTrackForLanguage(
    tracks: List<MediaTrack>,
    preferredLang: String
): MediaTrack? {
    val canonical = LanguageCodes.normalize(preferredLang)
    if (canonical.isBlank() || canonical == "orig" || tracks.isEmpty()) return null
    return tracks.firstOrNull { !it.external && LanguageCodes.matches(it.lang, it.title, canonical) }
        ?: tracks.firstOrNull { LanguageCodes.matches(it.lang, it.title, canonical) }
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
 * 1) Audio: the chosen [PlayerPrefs.preferredAudioLanguage] (`"orig"` leaves the track), else the UI language
 *    then the original language; matches by language alias and selects once per media session.
 * 2) Subtitles: reads [PlayerPrefs.preferredSubtitleLanguage] (`"off"` leaves subs off); matches
 *    embedded subtitle tracks first, or auto-fetches an external `.srt` when enabled.
 */
/**
 * Language the automatic subtitle effect should use: a restored per-show subtitle language wins over the
 * global preference; blank show language falls back to global. Result is trimmed and lower-cased.
 */
internal fun effectiveAutoSubtitleLang(showLang: String?, globalLang: String): String =
    showLang?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: globalLang.trim().lowercase()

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
    preferredShowSubLang: String? = null,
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
        val order = audioLanguageOrder(prefs.preferredAudioLanguage.takeIf { prefs.chosenAudioLanguage != null }, uiLanguage(), hubSession?.meta?.originalLanguage)
        if (order.isEmpty() || audioTrackCount == 0) return@LaunchedEffect

        val currentEngine = activeEngineProvider() ?: engine
        val tracks = currentEngine.state.value.audioTracks
        val matched = order.firstNotNullOfOrNull { matchAudioTrackForLanguage(tracks, it) }
        if (matched != null) {
            autoAudioSelected = true
            if (!matched.selected) {
                currentEngine.selectAudioTrack(matched.id)
            }
        }
    }

    val context = LocalContext.current // Auto-Configured Subtitles (Arabic / English / User Preference)
    var autoEmbeddedSelected by remember(request) { mutableStateOf(false) }
    var autoDownloadAttempted by remember(request) { mutableStateOf(false) }
    var autoSubsOffApplied by remember(request) { mutableStateOf(false) }
    val durationReady = uiState.durationSec > 0.0
    val hasSubtitleTracks = uiState.subtitleTracks.isNotEmpty()
    LaunchedEffect(
        request,
        hasSubtitleTracks,
        durationReady,
        preferredShowSubsOff,
        preferredShowSubLang
    ) {
        val prefLang = effectiveAutoSubtitleLang(preferredShowSubLang, prefs.preferredSubtitleLanguage)
        if (preferredShowSubsOff || prefLang == "off") {
            if (hasSubtitleTracks && !autoSubsOffApplied) {
                autoSubsOffApplied = true
                val currentEngine = activeEngineProvider() ?: engine
                if (currentEngine.state.value.subtitleTracks.any { it.selected }) {
                    currentEngine.selectSubtitleTrack(null)
                }
            }
            return@LaunchedEffect
        }
        if (prefLang.isBlank()) return@LaunchedEffect
        if (!hasSubtitleTracks && !durationReady) return@LaunchedEffect

        delay(1_200L)
        val currentEngine = activeEngineProvider() ?: engine
        val tracks = currentEngine.state.value.subtitleTracks
        val embeddedMatch = matchSubtitleTrackForLanguage(tracks, prefLang)
        val backup = subtitleFallbackLang(!preferredShowSubLang.isNullOrBlank() || prefs.chosenSubtitleLanguage != null, prefLang)
        val backupMatch = backup?.let { matchSubtitleTrackForLanguage(tracks, it) }
        // Once per video: a later run of this effect must not undo the viewer's own choice.
        autoSubtitlePick(embeddedMatch ?: backupMatch, autoEmbeddedSelected)?.let { pick ->
            autoEmbeddedSelected = true
            if (!pick.selected) currentEngine.selectSubtitleTrack(pick.id)
        }
        if (embeddedMatch != null && !shouldAutoDownloadSubtitles(embeddedMatch, prefs.autoDownloadSubtitles)) {
            return@LaunchedEffect
        }

        if (!durationReady || autoDownloadAttempted || !prefs.autoDownloadSubtitles) {
            return@LaunchedEffect
        }
        autoDownloadAttempted = true

        if (hubSession != null && hubViewModel != null) {
            val langs = listOfNotNull(prefLang, backup.takeIf { backupMatch == null })
            val (downloaded, lang) = hubViewModel.forCurrentViewer { viewer ->
                firstDownloaded(langs) { if (viewer.isCurrent()) hubViewModel.autoFetchPreferredSubtitle(hubSession, it) else null }
            } ?: return@LaunchedEffect
            onExternalSrtResolved(downloaded)
            activeEngineProvider()?.addAndSelectExternalSubtitle(
                Uri.fromFile(downloaded).toString(),
                context.getString(R.string.player_track_auto, languageDisplayName(lang, context.resources.configuration.locales[0]).ifBlank { lang }),
                lang
            )
            onShowToast(context.getString(R.string.player_toast_subs_auto_loaded, languageDisplayName(lang, context.resources.configuration.locales[0]).ifBlank { lang }))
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
    // State, not value: this effect needs every position tick, its caller must not.
    engineState: State<PlayerUiState>,
    prefs: PlayerPrefs,
    audioManager: AudioManager,
    activeExternalSrtFile: File?,
    onShowToast: (String) -> Unit
) {
    val uiState by engineState
    val context = LocalContext.current
    val kidsViewer = com.glassplayer.tv.hub.ui.LocalKidsViewer.current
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
                val body = familySkipHttpClient.newCall(httpReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching emptyList()
                    val contentLength = resp.body?.contentLength() ?: -1L
                    if (contentLength > FAMILY_SKIP_MAX_BODY_BYTES) return@runCatching emptyList()
                    val stream = resp.body?.byteStream() ?: return@runCatching emptyList()
                    readBoundedUtf8(stream, FAMILY_SKIP_MAX_BODY_BYTES) ?: return@runCatching emptyList()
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
    var lastSkipRangeStartSec by remember(engine) { mutableDoubleStateOf(Double.NaN) }
    var lastSkipTargetSec by remember(engine) { mutableDoubleStateOf(Double.NaN) }
    var lastSkipAtMs by remember(engine) { mutableLongStateOf(0L) }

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
            lastFamilyRangeKey = null
            lastSkipRangeStartSec = Double.NaN
            lastSkipTargetSec = Double.NaN
            return@LaunchedEffect
        }
        if (uiState.isPaused) {
            restoreFamilyMuteIfNeeded()
            return@LaunchedEffect
        }

        val nowMs = SystemClock.elapsedRealtime()
        val inSkipCooldown = (nowMs - lastSkipAtMs) < FAMILY_SKIP_COOLDOWN_MS

        // Clear lastFamilyRangeKey when user rewinds well before the skipped range or moves cleanly past it,
        // while preserving cooldown + target-seek floor so keyframe snap-back never loops.
        val lastKey = lastFamilyRangeKey
        if (lastKey != null && lastKey.startsWith("skip:")) {
            val rewoundWellBefore = !lastSkipRangeStartSec.isNaN() &&
                uiState.positionSec < lastSkipRangeStartSec - FAMILY_SKIP_REWIND_CLEAR_SEC
            val cleanlyPastTarget = !inSkipCooldown &&
                !lastSkipTargetSec.isNaN() &&
                uiState.positionSec >= lastSkipTargetSec + 1.0
            if (rewoundWellBefore || cleanlyPastTarget) {
                lastFamilyRangeKey = null
                lastSkipRangeStartSec = Double.NaN
                lastSkipTargetSec = Double.NaN
            }
        }

        val active = FamilySkipEngine.findActiveRange(
            positionSec = uiState.positionSec,
            ranges = familyRanges,
            enabledCategories = enabledFamilyCategories
        )
        if (active == null) {
            restoreFamilyMuteIfNeeded()
            if (lastFamilyRangeKey?.startsWith("warn:") == true) {
                lastFamilyRangeKey = null
            }
            return@LaunchedEffect
        }
        when (active.action) {
            SkipAction.SKIP -> {
                restoreFamilyMuteIfNeeded()
                val rangeKey = "skip:${active.startSec}:${active.endSec}:${active.category}"
                if (lastFamilyRangeKey != rangeKey && !inSkipCooldown) {
                    val maxTarget = if (uiState.durationSec > 0.0) uiState.durationSec else active.endSec + 0.5
                    val rawTargetSec = (active.endSec + 0.5).coerceAtMost(maxTarget)
                    val targetSec = if (!lastSkipTargetSec.isNaN() && uiState.positionSec >= lastSkipRangeStartSec) {
                        maxOf(rawTargetSec, lastSkipTargetSec).coerceAtMost(maxTarget)
                    } else {
                        rawTargetSec
                    }
                    lastFamilyRangeKey = rangeKey
                    lastSkipRangeStartSec = active.startSec
                    lastSkipTargetSec = targetSec
                    lastSkipAtMs = nowMs
                    engine.seekAbsolute(targetSec)
                    val label = active.label.takeUnless { kidsViewer }.orEmpty().ifBlank { context.skipCategoryText(active.category) }
                    onShowToast(context.getString(R.string.player_toast_family_skip, label))
                }
            }
            SkipAction.MUTE -> {
                if (!familyMutedByRunner) {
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
                restoreFamilyMuteIfNeeded()
                val rangeKey = "warn:${active.startSec}:${active.endSec}"
                if (lastFamilyRangeKey != rangeKey) {
                    lastFamilyRangeKey = rangeKey
                    val label = active.label.takeUnless { kidsViewer }.orEmpty().ifBlank { context.skipCategoryText(active.category) }
                    onShowToast(context.getString(R.string.player_toast_advisory, label))
                }
            }
        }
    }
}

/**
 * Detects ElfHosted / debrid "Not ready yet" placeholder clips (typically ~10s) returned when a
 * movie or TV episode stream is uncached and still downloading to the debrid server.
 */
internal fun isSuspectedDebridPlaceholderClip(
    isMovie: Boolean,
    expectedRuntimeMin: Int?,
    loadedDurationSec: Double,
    videoWidth: Int
): Boolean {
    val minExpectedRuntimeMin = if (isMovie) 40 else 15
    return (expectedRuntimeMin == null || expectedRuntimeMin >= minExpectedRuntimeMin) &&
        videoWidth > 0 &&
        loadedDurationSec in 3.0..240.0
}

/**
 * Watches loaded playback metadata for a suspected debrid placeholder clip and notifies
 * [onPlaceholderClipDetected] at most once per [requestUrl] so Hub playback can automatically
 * skip to the next instant cached source.
 */
@Composable
internal fun PlaceholderClipAutoSkipEffect(
    requestUrl: String,
    hubSession: HubPlaybackSession?,
    uiState: PlayerUiState,
    onPlaceholderClipDetected: ((streamUrl: String, durationSec: Double) -> Unit)?
) {
    var firedForUrl by remember(requestUrl) { mutableStateOf(false) }
    val latestOnDetected by rememberUpdatedState(onPlaceholderClipDetected)
    val hasCallback = onPlaceholderClipDetected != null

    LaunchedEffect(
        requestUrl,
        hubSession?.meta,
        uiState.durationSec,
        uiState.videoWidth,
        hasCallback
    ) {
        if (firedForUrl) return@LaunchedEffect
        if (requestUrl.isBlank()) return@LaunchedEffect
        val callback = latestOnDetected ?: return@LaunchedEffect
        val meta = hubSession?.meta ?: return@LaunchedEffect
        if (isSuspectedDebridPlaceholderClip(
                isMovie = meta.isMovie,
                expectedRuntimeMin = meta.runtimeMin,
                loadedDurationSec = uiState.durationSec,
                videoWidth = uiState.videoWidth
            )
        ) {
            firedForUrl = true
            callback(requestUrl, uiState.durationSec)
        }
    }
}

/**
 * Theatrical Backdrop-to-Video Launch Overlay.
 * Renders the cached TMDB backdrop through the same full-bleed request as
 * `prefetchBackdrop(fullBleed = true)` (same URL rewrite and decode size, so it is a cache hit;
 * ARGB_8888, crossfade disabled) or a dark cinema gradient on frame 0, then fades out cleanly in 260ms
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
    val imageRequest = rememberOptimizedImageRequest(
        context = context,
        url = backdropUrl,
        widthDp = 960.dp,
        heightDp = 540.dp,
        highQuality = true,
        crossfadeMs = 0,
        fullBleed = true
    )

    AnimatedVisibility(
        visible = visible,
        enter = EnterTransition.None,
        exit = HubMotion.fadeOut(),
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
