package com.glassplayer.tv

import android.graphics.Bitmap
import android.os.Build
import android.view.Surface
import androidx.media3.common.TrackSelectionOverride
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One playback backend. Both [Media3Engine] (primary: hardware decode straight onto the HWC plane,
 * native 4K HDR10) and [MpvEngine] (fallback: exotic codecs, ASS styling, DV tone-mapping) implement it,
 * so MainActivity and MinimalGlassOverlay never know which engine is running.
 */
interface PlayerEngine {
    val engineName: String
    val state: StateFlow<PlayerUiState>

    /** True when the engine requests/abandons audio focus itself (Media3); MainActivity must then stay out. */
    val handlesAudioFocus: Boolean

    fun attachSurface(surface: Surface)
    fun detachSurface()
    fun onSurfaceSizeChanged(width: Int, height: Int)

    fun togglePlayPause()
    fun setPaused(paused: Boolean)
    fun seekRelative(seconds: Double)
    fun seekAbsolute(seconds: Double)

    fun selectAudioTrack(trackId: Int)
    fun selectSubtitleTrack(trackId: Int?)
    fun addAndSelectExternalSubtitle(uri: String, label: String, language: String? = null)

    /** Advances a Settings row. MainActivity handles rows that restart the engine or audio sink. */
    fun cycleSetting(setting: PlayerSetting)
    fun setPlaybackSpeed(speed: Double)
    fun setNightMode(enabled: Boolean)

    /** Toggles one language in the Language Filter; `null` clears it back to All Languages. */
    fun togglePreferredLanguage(code: String?)
    fun adjustSubDelay(deltaSec: Double)
    fun adjustAudioDelay(deltaSec: Double) {}
    fun setAudioDelayMs(delayMs: Int) {
        adjustAudioDelay((delayMs / 1000.0) - state.value.audioDelaySec)
    }

    fun attachExternalAudio(url: String, label: String): Boolean = false
    fun clearExternalAudio() {}
    fun activeExternalAudioLabel(): String? = null

    fun getPositionMs(): Long
    fun getDurationMs(): Long

    /** Snapshot used to restart the other engine at the same moment with the same choices. */
    fun handoff(): EngineHandoff

    /** Idempotent. */
    fun release()
}

const val ENGINE_MEDIA3 = "MEDIA3"
const val ENGINE_MPV = "MPV"
val ENGINES = listOf(ENGINE_MEDIA3, ENGINE_MPV)

fun engineLabel(name: String): String = if (name == ENGINE_MPV) "Compatibility" else "Fast"

/** One live-added external subtitle carried across engine handoffs. */
data class ExternalSubtitleSpec(
    val uri: String,
    val label: String,
    val lang: String? = null,
    val selected: Boolean = false
)

/** What a live engine switch carries across: position, speed and the user's track language choices. */
data class EngineHandoff(
    val positionMs: Long = 0L,
    val playbackSpeed: Double = 1.0,
    val audioLang: String? = null,
    val subLang: String? = null,
    val subtitlesOff: Boolean = false,
    val isPaused: Boolean = false,
    val subDelaySec: Double = 0.0,
    val frameRateOverride: TitleFrameRateOverride = TitleFrameRateOverride.AUTO,
    val audioDelaySec: Double = 0.0,
    val media3Overrides: List<TrackSelectionOverride> = emptyList(),
    val mpvAudioId: Int? = null,
    val mpvSubtitleId: Int? = null,
    val externalAudioUrl: String? = null,
    val externalAudioLabel: String? = null,
    val addedExternalSubtitles: List<ExternalSubtitleSpec> = emptyList()
)

/**
 * Log-safe one-line description of a handoff. Never interpolate the handoff itself: its generated
 * toString dumps external audio/subtitle URLs. Only scalars and counts are emitted; the language
 * strings pass through the shared FlightRecorder.redact so no second redactor exists.
 */
internal fun EngineHandoff.toLogSummary(): String {
    fun safe(s: String?): String = com.glassplayer.tv.hub.data.FlightRecorder.redact(s.orEmpty()).take(32)
    return "pos=${positionMs}ms speed=$playbackSpeed paused=$isPaused " +
        "audioLang=${safe(audioLang)} subLang=${safe(subLang)} subsOff=$subtitlesOff " +
        "subDelay=$subDelaySec audioDelay=$audioDelaySec mpvAudioId=$mpvAudioId mpvSubId=$mpvSubtitleId " +
        "extAudio=${externalAudioUrl != null} extSubs=${addedExternalSubtitles.size} overrides=${media3Overrides.size}"
}

/** Everything an engine needs to open a stream. */
data class MediaRequest(
    val url: String,
    val title: String,
    val mimeType: String? = null,
    val externalSubtitles: List<String> = emptyList(),
    val externalAudioUrl: String? = null,
    val externalAudioLabel: String? = null,
    /** Bumped on an automatic retry so an identical URL still counts as a new request. */
    val retryAttempt: Int = 0,
    /** Hub-known HDR flavour (HDR10+ is invisible to Media3 Format); feeds [frameRatePolicy]. */
    val hdrTag: ContentHdrTag = ContentHdrTag.UNKNOWN
)

data class MediaTrack(
    val id: Int,
    val type: String, // "audio" or "sub"
    val title: String,
    val lang: String,
    val codec: String,
    val channels: Int = 0,
    val selected: Boolean = false,
    val external: Boolean = false,
    val forced: Boolean = false,
    val sdh: Boolean = false
)

data class MediaChapter(
    val index: Int,
    val title: String,
    val timeSec: Double
)

/** A selectable stream source shown in the in-player Switch Source sheet for zero-interruption hot-swapping. */
data class SwitchableSource(
    val id: String,
    val label: String,
    val qualityBadge: String,
    val sizeBadge: String,
    val audioBadge: String
)

/** A downloadable subtitle candidate shown in the in-player Online Subtitles picker. */
data class OnlineSubtitleOption(
    val id: String,
    val label: String,
    val language: String,
    val source: String,
    val isHearingImpaired: Boolean = false
)

/** One cast member shown in the in-player X-Ray Cast sheet over the paused frame. */
data class XRayCastMember(
    val name: String,
    val character: String? = null,
    val photoUrl: String? = null
)

/**
 * Live bridge registered by [PlayerScreen] while playback is active so HubViewModel can power
 * mid-movie Star-button AI / Scene-Jump and the Phone Second-Screen Remote (`/remote`).
 */
data class LivePlayerBridge(
    val getPositionMs: () -> Long,
    val getDurationMs: () -> Long,
    val isPaused: () -> Boolean,
    val isNightMode: () -> Boolean,
    val getChapters: () -> List<MediaChapter>,
    val togglePause: () -> Unit,
    val seekRelativeMs: (Long) -> Unit,
    val toggleNightMode: () -> Unit,
    val triggerWhatDidTheySay: () -> Unit,
    val getTitle: () -> String = { "" },
    val setSubtitlesEnabled: (Boolean) -> Unit = {}
)

/**
 * Computes the subtitle delay (seconds) needed to align [cueStartSec] with [currentPlaybackPosSec].
 * Clamps to `[-30.0, 30.0]` and rounds to the nearest `0.1` second.
 */
fun computeTapSyncDelaySec(cueStartSec: Double, currentPlaybackPosSec: Double): Double {
    if (!cueStartSec.isFinite() || !currentPlaybackPosSec.isFinite()) return 0.0
    val raw = (currentPlaybackPosSec - cueStartSec).coerceIn(-30.0, 30.0)
    val rounded = (raw * 10.0).roundToInt() / 10.0
    return if (rounded == 0.0) 0.0 else rounded
}

/** Returns embedded [chapters] when present, otherwise falls back to [aiChapters]. */
fun effectiveChapters(
    chapters: List<MediaChapter>,
    aiChapters: List<MediaChapter>
): List<MediaChapter> = if (chapters.isNotEmpty()) chapters else aiChapters

/** Picks the best subtitle track for temporary "What Did They Just Say?" enablement. */
fun pickBestSubtitleTrackForTemp(
    tracks: List<MediaTrack>,
    preferredLang: String
): MediaTrack? {
    if (tracks.isEmpty()) return null
    val norm = normalizedLang(preferredLang)
    if (norm.isNotBlank()) {
        val aliases = languageAliases(setOf(norm)) + norm
        tracks.firstOrNull { !it.forced && normalizedLang(it.lang) in aliases }?.let { return it }
        tracks.firstOrNull { normalizedLang(it.lang) in aliases }?.let { return it }
    }
    return tracks.firstOrNull { !it.forced } ?: tracks.first()
}

/**
 * True when at least one subtitle track matches [preferredLang] by code or alias.
 * When [requireFullDialogue] is true, forced-only tracks are excluded so Auto-Rescue
 * still fetches full dialogue subtitles.
 */
fun hasSubtitleTrackForLanguage(
    tracks: List<MediaTrack>,
    preferredLang: String,
    requireFullDialogue: Boolean = false
): Boolean {
    val norm = normalizedLang(preferredLang)
    if (norm.isBlank() || tracks.isEmpty()) return false
    val aliases = languageAliases(setOf(norm)) + norm
    return tracks.any { (!requireFullDialogue || !it.forced) && normalizedLang(it.lang) in aliases }
}

/** Sleep timer presets selectable from Player Settings. */
enum class SleepTimerMode(val label: String, val durationMs: Long?) {
    OFF("Off", null),
    MIN_30("30 min", 30 * 60_000L),
    MIN_60("60 min", 60 * 60_000L),
    END_OF_EPISODE("End of Episode", null);

    fun next(): SleepTimerMode = entries[(ordinal + 1) % entries.size]
    fun previous(): SleepTimerMode = entries[(ordinal - 1 + entries.size) % entries.size]
}

/**
 * Tracks non-seek rebuffer events inside a sliding time window. Ignores rebuffers within
 * 5,000 ms of playback start or a user seek so normal startup/scrub buffering never triggers
 * a false stream-switch rescue prompt.
 */
class RebufferTracker(
    private val windowMs: Long = 60_000L,
    private val threshold: Int = 3
) {
    private val rebufferTimestamps = ArrayDeque<Long>()
    private var lastGraceEventMs: Long = Long.MIN_VALUE

    fun recordPlaybackStart(nowMs: Long) {
        lastGraceEventMs = nowMs
        rebufferTimestamps.clear()
    }

    fun recordUserSeek(nowMs: Long) {
        lastGraceEventMs = nowMs
    }

    fun recordRebuffer(nowMs: Long): Boolean {
        if (lastGraceEventMs != Long.MIN_VALUE && nowMs - lastGraceEventMs in 0L..GRACE_WINDOW_MS) {
            return false
        }
        val cutoff = nowMs - windowMs
        while (rebufferTimestamps.isNotEmpty() && rebufferTimestamps.first() < cutoff) {
            rebufferTimestamps.removeFirst()
        }
        rebufferTimestamps.addLast(nowMs)
        return rebufferTimestamps.size >= threshold
    }

    fun reset() {
        rebufferTimestamps.clear()
        lastGraceEventMs = Long.MIN_VALUE
    }

    companion object {
        private const val GRACE_WINDOW_MS = 5_000L
    }
}

const val NIGHT_MODE_SUB_COLOR_HEX = "#EBECE5D8"
const val NIGHT_MODE_SUB_COLOR_INT: Int = 0xEBECE5D8.toInt()

enum class SkipSegmentKind(val label: String) {
    INTRO("Skip Intro →"),
    RECAP("Skip Recap →")
}

data class SkippableSegment(
    val chapterIndex: Int,
    val title: String,
    val kind: SkipSegmentKind,
    val startMs: Long,
    val endMs: Long,
    val id: String = "${kind.name}:${startMs}:${endMs}"
)

private val INTRO_RECAP_CHAPTER_REGEX =
    Regex("(?i)\\b(intro|opening|op|recap|previously(\\s+on)?|title\\s+sequence|main\\s+titles?)\\b")
private val RECAP_CHAPTER_REGEX =
    Regex("(?i)\\b(recap|previously(\\s+on)?)\\b")

private const val MIN_SKIP_CHAPTER_MS = 15_000L
private const val MAX_SKIP_CHAPTER_MS = 210_000L
private const val SKIP_END_MARGIN_MS = 2_000L

/**
 * Finds an active skippable Intro or Recap segment for the given playback position.
 * Prefers a matching chapter (title matches intro/recap keywords, length 15s..210s inclusive,
 * [positionMs] inside [startMs, endMs - 2000ms]), and falls back to [externalSegments]
 * (e.g. IntroDB) matching [startMs, endMs - 2000ms].
 */
fun findActiveSkipSegment(
    chapters: List<MediaChapter>,
    positionMs: Long,
    durationMs: Long = 0L,
    externalSegments: List<SkippableSegment> = emptyList()
): SkippableSegment? {
    if (positionMs < 0L) return null
    for (i in chapters.indices) {
        val chapter = chapters[i]
        val startMs = (chapter.timeSec * 1000.0).toLong()
        val endMs = chapters.getOrNull(i + 1)?.let { (it.timeSec * 1000.0).toLong() } ?: durationMs
        val lengthMs = endMs - startMs
        if (lengthMs !in MIN_SKIP_CHAPTER_MS..MAX_SKIP_CHAPTER_MS) continue
        if (positionMs < startMs || positionMs > endMs - SKIP_END_MARGIN_MS) continue
        if (!INTRO_RECAP_CHAPTER_REGEX.containsMatchIn(chapter.title)) continue
        val kind = if (RECAP_CHAPTER_REGEX.containsMatchIn(chapter.title)) {
            SkipSegmentKind.RECAP
        } else {
            SkipSegmentKind.INTRO
        }
        return SkippableSegment(
            chapterIndex = i,
            title = chapter.title,
            kind = kind,
            startMs = startMs,
            endMs = endMs
        )
    }
    for (seg in externalSegments) {
        if (seg.endMs - seg.startMs <= SKIP_END_MARGIN_MS) continue
        if (positionMs in seg.startMs..(seg.endMs - SKIP_END_MARGIN_MS)) {
            return seg
        }
    }
    return null
}

/** A bitmap subtitle cue (PGS/VobSub/DVB) in Media3's fractional screen coordinates. */
data class SubtitleImage(
    val bitmap: Bitmap,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val lineAnchor: Int
)

/** Subtitle size label -> mpv sub-font-size (scaled for Compose in the overlay). */
val SUB_SIZES = listOf("Small" to 36, "Medium" to 46, "Large" to 58)
const val DEFAULT_SUB_SIZE = "Medium"

/** Subtitle brightness label -> color. Soft HDR uses crisp Cinema White without HDR glare. */
val SUB_BRIGHTNESS = listOf("Soft HDR" to "#F5FFFFFF", "Bright" to "#FFFFFFFF", "Dim" to "#D6D6D6")

val ASPECT_MODES = listOf("Fit", "Fill", "16:9", "2.35:1")
val HWDEC_MODES = listOf("mediacodec,mediacodec-copy", "mediacodec-copy", "no")

/** One selectable language. [code] is the stored 2-letter key; [aliases] are every tag a track may carry. */
data class LanguageOption(val code: String, val label: String, val aliases: Set<String>)

val LANGUAGE_OPTIONS = listOf(
    LanguageOption("en", "English", setOf("en", "eng", "english")),
    LanguageOption("ar", "Arabic", setOf("ar", "ara", "arabic")),
    LanguageOption("es", "Spanish", setOf("es", "spa", "spanish")),
    LanguageOption("fr", "French", setOf("fr", "fra", "fre", "french")),
    LanguageOption("de", "German", setOf("de", "deu", "ger", "german")),
    LanguageOption("ja", "Japanese", setOf("ja", "jpn", "japanese")),
    LanguageOption("ko", "Korean", setOf("ko", "kor", "korean")),
    LanguageOption("pt", "Portuguese", setOf("pt", "por", "portuguese")),
    LanguageOption("it", "Italian", setOf("it", "ita", "italian")),
    LanguageOption("tr", "Turkish", setOf("tr", "tur", "turkish")),
    LanguageOption("ru", "Russian", setOf("ru", "rus", "russian")),
    LanguageOption("hi", "Hindi", setOf("hi", "hin", "hindi")),
    LanguageOption("zh", "Chinese", setOf("zh", "zho", "chi", "chinese"))
)
val PLAYBACK_SPEEDS = listOf(0.75, 1.0, 1.25, 1.5, 2.0)

/** Rows of the Settings sheet, in display order. Each engine lists only the rows it truly applies. */
enum class PlayerSetting(val label: String) {
    NIGHT_MODE("Late-Night Audio"),
    SLEEP_TIMER("Sleep Timer (◀ / ▶)"),
    ENGINE("Video Mode"),
    LANGUAGE_FILTER("Language Filter"),
    SUB_SIZE("Subtitle Size"),
    SUB_BRIGHTNESS("Subtitle Brightness"),
    SUB_DELAY("Subtitle Delay (◀ / ▶)"),
    SPEED("Playback Speed (◀ / ▶)"),
    ASPECT("Aspect Ratio"),
    FRAME_RATE_OVERRIDE("Match frame rate (this title)"),
    HWDEC("Hardware Decoding"),
    DIALOGUE_BOOST("Dialogue Boost"),
    AUDIO_PASSTHROUGH("Audio Passthrough"),
    AUTO_SKIP_INTRO("Auto-Skip Intro"),
    STATS("Stream Stats HUD")
}

val MEDIA3_SETTINGS = PlayerSetting.entries.filter { it != PlayerSetting.HWDEC }
val MPV_SETTINGS = PlayerSetting.entries.filter { it != PlayerSetting.DIALOGUE_BOOST }

fun <T> List<T>.nextAfter(predicate: (T) -> Boolean): T =
    this[(indexOfFirst(predicate) + 1).mod(size)]

data class PlayerUiState(
    val engineName: String = ENGINE_MEDIA3,
    val supportedSettings: List<PlayerSetting> = MEDIA3_SETTINGS,
    val title: String = "GlassPlayer",
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val isPaused: Boolean = false,
    val isBuffering: Boolean = true,
    val bufferPercent: Int = 0,
    val bufferedAheadSec: Double = 0.0,
    val resolutionBadge: String = "",
    val hdrBadge: String = "",
    val audioBadge: String = "",
    val videoCodec: String = "",
    val decoderName: String = "",
    val fps: Double = 0.0,
    val videoFrameRate: Float = 0f,
    /** Last frame-rate policy verdict + the evidence behind it (HUD line); null until the engine decided. */
    val frameRateDecision: FrameRateDecision? = null,
    val bitrateMbps: Double = 0.0,
    val hwdecMode: String = HWDEC_MODES.first(),
    val playbackSpeed: Double = 1.0,
    val subDelaySec: Double = 0.0,
    val frameRateOverride: TitleFrameRateOverride = TitleFrameRateOverride.AUTO,
    val audioDelaySec: Double = 0.0,
    val aspectMode: String = "Fit",
    val subSize: String = DEFAULT_SUB_SIZE,
    val subBrightness: String = "Soft HDR",
    /** Empty = All Languages. Otherwise 2-letter codes from [LANGUAGE_OPTIONS]. */
    val preferredLanguages: Set<String> = emptySet(),
    val nightMode: Boolean = false,
    val dialogueBoost: Boolean = false,
    /** True when the resolved passthrough set is non-empty (audio is actually being bitstreamed). */
    val audioPassthrough: Boolean = false,
    val passthroughMode: com.glassplayer.tv.hub.data.PassthroughMode = com.glassplayer.tv.hub.data.PassthroughMode.AUTO,
    val autoSkipIntro: Boolean = false,
    val showStats: Boolean = false,
    val audioTracks: List<MediaTrack> = emptyList(),
    val subtitleTracks: List<MediaTrack> = emptyList(),
    val chapters: List<MediaChapter> = emptyList(),
    val chapterPositions: List<Double> = emptyList(),
    val errorMessage: String? = null,
    /** Player error code behind [errorMessage], when the engine reports one (Media3 only). */
    val errorCode: Int? = null,
    val hasEnded: Boolean = false,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val pixelAspectRatio: Float = 1f,
    val droppedFrames: Long = 0L,
    /** Media3 only: current text cue(s), drawn by Compose. MPV burns subtitles into its own surface. */
    val activeSubtitleText: String = "",
    val activeSubtitleImages: List<SubtitleImage> = emptyList()
)

fun resolutionBadgeFor(width: Int, height: Int): String = when {
    width >= 3200 || height >= 2000 -> "4K"
    width >= 1800 || height >= 1000 -> "1080P"
    width >= 1200 || height >= 700 -> "720P"
    height > 0 -> "${height}P"
    else -> ""
}

fun audioBadgeFor(codec: String): String {
    val upper = codec.uppercase()
    return when {
        upper.contains("TRUEHD") || upper.contains("TRUE-HD") -> "TRUEHD"
        upper.contains("EAC3") || upper.contains("E-AC-3") -> "DD+"
        upper.contains("AC3") || upper.contains("AC-3") -> "DD 5.1"
        upper.contains("DTS") -> "DTS"
        upper.contains("AAC") || upper.contains("MP4A") -> "AAC"
        upper.contains("OPUS") -> "OPUS"
        upper.contains("FLAC") -> "FLAC"
        else -> upper.substringAfterLast('/').take(8)
    }
}

fun normalizedLang(lang: String?): String =
    lang.orEmpty().trim().lowercase().substringBefore('-').substringBefore('_')

/** Every tag (2-letter, 3-letter, name) the selected language codes can appear as. */
fun languageAliases(codes: Set<String>): Set<String> =
    LANGUAGE_OPTIONS.filter { it.code in codes }.flatMapTo(mutableSetOf()) { it.aliases }

/** Adds or removes [code]; `null` clears everything (All Languages). */
fun toggledLanguages(current: Set<String>, code: String?): Set<String> = when {
    code == null -> emptySet()
    code in current -> current - code
    LANGUAGE_OPTIONS.none { it.code == code } -> current
    else -> current + code
}

/** Settings-row text: "All Languages", "EN · AR", or "EN · AR +2" past three picks. */
fun formatLanguageFilter(codes: Set<String>): String {
    val ordered = LANGUAGE_OPTIONS.map { it.code }.filter { it in codes }.map { it.uppercase() }
    return when {
        ordered.isEmpty() -> "All Languages"
        ordered.size > 3 -> ordered.take(2).joinToString(" · ") + " +${ordered.size - 2}"
        else -> ordered.joinToString(" · ")
    }
}

/**
 * True when an engine should start with subtitles disabled: either the incoming [handoff]
 * explicitly turned subtitles off, or the user's [preferredSubtitleLanguage] is `"off"` and
 * [handoff] did not explicitly carry an active subtitle choice.
 */
internal fun shouldDisableSubtitlesOnInit(
    handoff: EngineHandoff,
    preferredSubtitleLanguage: String
): Boolean {
    if (handoff.subtitlesOff) return true
    if (!preferredSubtitleLanguage.trim().equals("off", ignoreCase = true)) return false
    val handoffRequestedSub = !handoff.subLang.isNullOrBlank() ||
        handoff.mpvSubtitleId != null ||
        handoff.addedExternalSubtitles.any { it.selected } ||
        handoff.media3Overrides.any { it.type == androidx.media3.common.C.TRACK_TYPE_TEXT }
    return !handoffRequestedSub
}

/** Language Filter shared by both engines. Never returns an empty list when tracks exist. */
fun filterTracksByLanguage(
    tracks: List<MediaTrack>,
    preferredLanguages: Set<String>,
    extraKeepLang: String? = null
): List<MediaTrack> {
    if (preferredLanguages.isEmpty() || tracks.isEmpty()) return tracks
    val extraCode = normalizedLang(extraKeepLang)
        .takeUnless { it.isBlank() || it == "off" || it == "orig" || it == "und" }
        ?.let { raw -> LANGUAGE_OPTIONS.firstOrNull { raw in it.aliases }?.code ?: raw }
    val effectiveCodes = if (extraCode != null) preferredLanguages + extraCode else preferredLanguages
    val allowed = languageAliases(effectiveCodes) + setOfNotNull(extraCode)
    val matched = tracks.filter { it.external || normalizedLang(it.lang) in allowed }
    // Safe fallback: a film with zero matching tracks shows everything instead of nothing
    return matched.ifEmpty { tracks }
}

/** Turns release-style names into a clean title; rejects URLs and opaque proxy tokens. */
fun cleanTitle(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    var s = raw.trim()
    if (s.startsWith("http://") || s.startsWith("https://")) return ""
    if (s.all { it.isDigit() }) return ""
    val hasSpaceOrDot = s.contains(' ') || s.contains('.')
    if (!hasSpaceOrDot && s.length >= 8 && s.any { it.isDigit() } && s.any { it.isUpperCase() } && s.any { it.isLowerCase() }) {
        return ""
    }
    if (!hasSpaceOrDot && !s.contains('_') && !s.contains('-') && s.length > 24) return ""
    s = s.replace(Regex("\\.(mkv|mp4|m4v|avi|mov|ts|m3u8|webm)$", RegexOption.IGNORE_CASE), "")
    val dotSpaced = s.replace('.', ' ').replace('_', ' ').replace(Regex("\\s+"), " ").trim()
    val cutMatch = Regex("\\b(2160p|1080p|720p|4K|UHD|BluRay|BDRip|WEB-DL|WEBRip|REMUX|HDR10|HDR|DV|DoVi|x265|HEVC|H\\.?265|x264|MULTI|TRUEFRENCH|VFF|VOSTFR|10bit|DDP5 1|Atmos)\\b", RegexOption.IGNORE_CASE)
        .find(dotSpaced)
    val cleaned = if (cutMatch != null && cutMatch.range.first > 0) {
        dotSpaced.substring(0, cutMatch.range.first).trim(' ', '-', '[', '(')
    } else {
        dotSpaced
    }
    return cleaned.takeIf { it.length >= 2 } ?: ""
}

internal fun titleFromUrl(url: String): String = cleanTitle(android.net.Uri.parse(url).lastPathSegment)

/**
 * Validates and snaps raw container/decoder frame rates to canonical cinema/broadcast values.
 * Returns `null` for non-finite, non-positive, or out-of-range (`< 15f` or `> 120f`) values.
 */
fun normalizeCinemaFrameRate(rawFps: Float): Float? {
    if (!rawFps.isFinite() || rawFps < 15f || rawFps > 120f) return null
    return when {
        rawFps in 23.95f..23.99f -> 23.976f
        rawFps in 23.991f..24.05f -> 24.0f
        rawFps in 24.95f..25.05f -> 25.0f
        rawFps in 29.94f..29.99f -> 29.97f
        rawFps in 29.991f..30.05f -> 30.0f
        rawFps in 47.90f..47.98f -> 47.952f
        rawFps in 47.981f..48.10f -> 48.0f
        rawFps in 49.70f..50.30f -> 50.0f
        rawFps in 59.90f..59.98f -> 59.94f
        rawFps in 59.981f..60.10f -> 60.0f
        else -> rawFps
    }
}

/**
 * Deliberately seamless-only (owner decision): a non-seamless HDMI mode switch makes a Samsung HDR10+
 * panel renegotiate HDCP and flash a black frame. Do not change to `CHANGE_FRAME_RATE_ALWAYS`.
 */
internal const val CINEMA_FRAME_RATE_CHANGE_STRATEGY = Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS

/**
 * Applies a cinema/broadcast refresh rate hint to [surface] for true 24p/23.976p playback.
 * API 31+ passes [CINEMA_FRAME_RATE_CHANGE_STRATEGY]; API 30 uses the 2-arg call.
 */
fun applySurfaceFrameRate(surface: Surface?, rawFps: Float) {
    if (surface == null) return
    val fps = normalizeCinemaFrameRate(rawFps) ?: return
    runCatching {
        if (!surface.isValid) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            surface.setFrameRate(
                fps,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                CINEMA_FRAME_RATE_CHANGE_STRATEGY
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            surface.setFrameRate(
                fps,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            )
        }
    }
}

/** Resets [surface] frame rate hint back to default so TV menus return smoothly to 60Hz. */
fun resetSurfaceFrameRate(surface: Surface?) {
    if (surface == null) return
    runCatching {
        if (!surface.isValid) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            surface.setFrameRate(
                0f,
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                CINEMA_FRAME_RATE_CHANGE_STRATEGY
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
    }
}

/** Compact HUD badge label for matched cinema frame rates (e.g. "23.98p", "24p", "25p"). */
fun formatCinemaFrameRateBadge(fps: Float): String {
    val normalized = normalizeCinemaFrameRate(fps) ?: return ""
    return when {
        abs(normalized - 23.976f) < 0.01f -> "23.98p"
        abs(normalized - normalized.roundToInt()) < 0.01f -> "${normalized.roundToInt()}p"
        else -> String.format(Locale.US, "%.2fp", normalized)
    }
}
