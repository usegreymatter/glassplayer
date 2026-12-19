package com.glassplayer.tv

import android.content.Context
import com.glassplayer.tv.hub.data.PassthroughMode
import com.glassplayer.tv.hub.data.SecretMemo
import com.glassplayer.tv.hub.data.SecureKeyStore
import com.glassplayer.tv.hub.data.defaultSubtitleLang
import com.glassplayer.tv.hub.data.uiLanguage

/** Persists user-tunable player settings across launches. Unknown stored values fall back to defaults. */
class PlayerPrefs(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("glassplayer_prefs", Context.MODE_PRIVATE)
    private val keyStore by lazy { SecureKeyStore(appContext) }
    private val secretUrls by lazy { keyStore.secretUrlsOver(prefs) }

    /** Preferred engine; Media3 (native 4K HDR) unless the user picked MPV. Auto-fallback never writes this. */
    var engine: String
        get() = prefs.getString(KEY_ENGINE, null)?.takeIf { it in ENGINES } ?: ENGINE_MEDIA3
        set(v) = prefs.edit().putString(KEY_ENGINE, v).apply()

    var subSize: String
        get() = prefs.getString(KEY_SUB_SIZE, null)
            ?.takeIf { name -> SUB_SIZES.any { it.first == name } }
            ?: DEFAULT_SUB_SIZE
        set(v) = prefs.edit().putString(KEY_SUB_SIZE, v).apply()

    var subBrightness: String
        get() = prefs.getString(KEY_SUB_BRIGHTNESS, null)
            ?.takeIf { name -> SUB_BRIGHTNESS.any { it.first == name } }
            ?: SUB_BRIGHTNESS.first().first
        set(v) = prefs.edit().putString(KEY_SUB_BRIGHTNESS, v).apply()

    var aspectMode: String
        get() = prefs.getString(KEY_ASPECT, null)?.takeIf { it in ASPECT_MODES } ?: ASPECT_MODES.first()
        set(v) = prefs.edit().putString(KEY_ASPECT, v).apply()

    var hwdecMode: String
        get() = prefs.getString(KEY_HWDEC, null)?.takeIf { it in HWDEC_MODES } ?: HWDEC_MODES.first()
        set(v) = prefs.edit().putString(KEY_HWDEC, v).apply()

    var nightMode: Boolean
        get() = prefs.getBoolean(KEY_NIGHT_MODE, false)
        set(v) = prefs.edit().putBoolean(KEY_NIGHT_MODE, v).apply()

    var dialogueBoost: Boolean
        get() = prefs.getBoolean("media3DialogueBoost", false)
        set(v) = prefs.edit().putBoolean("media3DialogueBoost", v).apply()

    /** Passthrough tri-state (Auto default); legacy boolean key is migrated once in init. */
    var passthroughMode: PassthroughMode
        get() = PassthroughMode.parse(prefs.getString(KEY_PASSTHROUGH_MODE, null)) ?: PassthroughMode.AUTO
        set(v) = prefs.edit().putString(KEY_PASSTHROUGH_MODE, v.name).apply()

    var showStats: Boolean
        get() = prefs.getBoolean(KEY_STATS, false)
        set(v) = prefs.edit().putBoolean(KEY_STATS, v).apply()

    var autoSkipIntro: Boolean
        get() = prefs.getBoolean("autoSkipIntro", false)
        set(v) = prefs.edit().putBoolean("autoSkipIntro", v).apply()

    /** Automatically restore saved per-output audio sync offsets when playback starts. */
    var autoRestoreAudioSync: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RESTORE_AUDIO_SYNC, true)
        set(v) = prefs.edit().putBoolean(KEY_AUTO_RESTORE_AUDIO_SYNC, v).apply()

    /** Last measured Wi-Fi download throughput in Mbps (0 = not yet tested). */
    var measuredWifiMbps: Int
        get() = prefs.getInt(KEY_MEASURED_WIFI_MBPS, 0).coerceIn(0, 10_000)
        set(v) = prefs.edit().putInt(KEY_MEASURED_WIFI_MBPS, v.coerceIn(0, 10_000)).apply()

    /** Learned hint flag: true once the user has long-pressed a card to open quick actions. */
    var hasUsedLongPress: Boolean
        get() = prefs.getBoolean(KEY_HAS_USED_LONG_PRESS, false)
        set(v) = prefs.edit().putBoolean(KEY_HAS_USED_LONG_PRESS, v).apply()

    /** The subtitle language picked here or on the phone page; null = never picked. */
    val chosenSubtitleLanguage: String?
        get() = (prefs.getString(KEY_PREFERRED_SUBTITLE_LANG, null)?.lowercase() ?: keyStore.storedPreferredSubtitleLang())
            ?.takeIf { it in SUBTITLE_LANGUAGE_CODES }

    /** Preferred subtitle language code ("off", "en", "ar", "es", "fr", "de", "tr", "hi"); unchosen follows the UI. */
    var preferredSubtitleLanguage: String
        get() = chosenSubtitleLanguage ?: defaultSubtitleLang(uiLanguage(), SUBTITLE_LANGUAGE_CODES)
        set(v) {
            val normalized = v.trim().lowercase().takeIf { it in SUBTITLE_LANGUAGE_CODES } ?: DEFAULT_SUBTITLE_LANG
            prefs.edit().putString(KEY_PREFERRED_SUBTITLE_LANG, normalized).apply()
        }

    /** Automatically download and attach matching subtitles when playback starts. */
    var autoDownloadSubtitles: Boolean
        get() = prefs.getBoolean(KEY_AUTO_DOWNLOAD_SUBTITLES, true)
        set(v) = prefs.edit().putBoolean(KEY_AUTO_DOWNLOAD_SUBTITLES, v).apply()

    /** The audio language picked here or on the phone page; null = never picked (see `audioLanguageOrder`). */
    val chosenAudioLanguage: String?
        get() = (prefs.getString(KEY_PREFERRED_AUDIO_LANG, null)?.lowercase() ?: keyStore.storedPreferredAudioLang())
            ?.takeIf { it in AUDIO_LANGUAGE_CODES }

    /** Preferred audio track language code ("orig", "en", "ar", "es", "fr", "de", "ja", "ko", "tr", "hi"). */
    var preferredAudioLanguage: String
        get() = chosenAudioLanguage ?: DEFAULT_AUDIO_LANG
        set(v) {
            val normalized = v.trim().lowercase().takeIf { it in AUDIO_LANGUAGE_CODES } ?: DEFAULT_AUDIO_LANG
            prefs.edit().putString(KEY_PREFERRED_AUDIO_LANG, normalized).apply()
        }

    /** Panic Skip jump duration in seconds (15..120, default 45). */
    var panicSkipSeconds: Int
        get() = prefs.getInt(KEY_PANIC_SKIP_SECONDS, DEFAULT_PANIC_SKIP_SECONDS)
            .coerceIn(MIN_PANIC_SKIP_SECONDS, MAX_PANIC_SKIP_SECONDS)
        set(v) = prefs.edit().putInt(
            KEY_PANIC_SKIP_SECONDS,
            v.coerceIn(MIN_PANIC_SKIP_SECONDS, MAX_PANIC_SKIP_SECONDS)
        ).apply()

    /** Offline profanity mute/censoring from loaded `.srt` subtitles. */
    var familyMuteProfanity: Boolean
        get() = prefs.getBoolean(KEY_FAMILY_MUTE_PROFANITY, false)
        set(v) = prefs.edit().putBoolean(KEY_FAMILY_MUTE_PROFANITY, v).apply()

    /** Automatically skip marked explicit scenes from loaded EDL/JSON skip lists. */
    var familyAutoSkipExplicit: Boolean
        get() = prefs.getBoolean(KEY_FAMILY_AUTO_SKIP_EXPLICIT, false)
        set(v) = prefs.edit().putBoolean(KEY_FAMILY_AUTO_SKIP_EXPLICIT, v).apply()

    /** Optional user-provided URL for EDL/JSON family skip lists. May embed a credential, so stored encrypted. */
    var familySkipListUrl: String
        get() = familySkipListMemo.get { secretUrls.read(KEY_FAMILY_SKIP_LIST_URL).trim() }
        set(v) = familySkipListMemo.set(v.trim()) { secretUrls.write(KEY_FAMILY_SKIP_LIST_URL, v.trim()) }

    private val frameRatePrefs = FrameRatePrefs(SharedPrefsKv(prefs))

    /** "Match Frame Rate" setting (Movies by default); see [frameRatePolicy]. */
    var frameRateMode: MatchFrameRateMode
        get() = frameRatePrefs.mode
        set(v) { frameRatePrefs.mode = v }

    /** Measured per-display mode-switch times (keyed by display id/name). */
    val displaySwitchTimes: SwitchTimeStore get() = frameRatePrefs

    /** Per-display HDR switch proof + owner tri-state (same display key as [displaySwitchTimes]). */
    val hdrSwitchPrefs: FrameRatePrefs get() = frameRatePrefs

    /** Any frame-rate hinting at all (false only when Match Frame Rate is Off). */
    val autoFrameRateMatch: Boolean get() = frameRateMode != MatchFrameRateMode.OFF

    /** TV overscan edge safe margin in dp (0, 16, or 28). */
    var tvSafeAreaDp: Int
        get() = prefs.getInt(KEY_TV_SAFE_AREA_DP, 0).takeIf { it in TV_SAFE_AREA_OPTIONS } ?: 0
        set(v) = prefs.edit().putInt(KEY_TV_SAFE_AREA_DP, v.takeIf { it in TV_SAFE_AREA_OPTIONS } ?: 0).apply()

    /** Recent per-show release fingerprints for same-release continuity (bounded; see ReleaseContinuity). */
    var releaseHints: String
        get() = prefs.getString(KEY_RELEASE_HINTS, "").orEmpty()
        set(v) = prefs.edit().putString(KEY_RELEASE_HINTS, v).apply()

    /** Seconds to back up when resuming a saved position (0, 3, 5, 10). */
    var resumeRewindSec: Int
        get() = prefs.getInt(KEY_RESUME_REWIND_SEC, DEFAULT_RESUME_REWIND_SEC).takeIf { it in RESUME_REWIND_OPTIONS }
            ?: DEFAULT_RESUME_REWIND_SEC
        set(v) = prefs.edit().putInt(KEY_RESUME_REWIND_SEC, v.takeIf { it in RESUME_REWIND_OPTIONS } ?: DEFAULT_RESUME_REWIND_SEC).apply()

    /** "Still watching?" after this many unattended auto-played episodes (0 = off; 2, 3, 5). */
    var stillWatchingAfter: Int
        get() = prefs.getInt(KEY_STILL_WATCHING_AFTER, DEFAULT_STILL_WATCHING_AFTER).takeIf { it in STILL_WATCHING_OPTIONS }
            ?: DEFAULT_STILL_WATCHING_AFTER
        set(v) = prefs.edit().putInt(KEY_STILL_WATCHING_AFTER, v.takeIf { it in STILL_WATCHING_OPTIONS } ?: DEFAULT_STILL_WATCHING_AFTER).apply()

    fun getAudioDelayForOutput(outputKey: String): Int =
        prefs.getInt(audioDelayKey(outputKey), 0)
            .coerceIn(AudioSyncHelper.MIN_DELAY_MS, AudioSyncHelper.MAX_DELAY_MS)

    fun setAudioDelayForOutput(outputKey: String, delayMs: Int) {
        val clamped = delayMs.coerceIn(AudioSyncHelper.MIN_DELAY_MS, AudioSyncHelper.MAX_DELAY_MS)
        prefs.edit().putInt(audioDelayKey(outputKey), clamped).apply()
    }

    private fun audioDelayKey(outputKey: String): String =
        "$KEY_AUDIO_DELAY_PREFIX${outputKey.trim()}"

    /** Language Filter picks as 2-letter codes. Empty = All Languages (the default). */
    var preferredLanguages: Set<String>
        get() = prefs.getStringSet(KEY_PREF_LANGS, null)
            ?.filterTo(mutableSetOf()) { code -> LANGUAGE_OPTIONS.any { it.code == code } }
            ?: emptySet()
        set(v) = prefs.edit().putStringSet(KEY_PREF_LANGS, HashSet(v)).apply()

    init {
        if (!prefs.contains(KEY_PASSTHROUGH_MODE)) {
            val legacyPresent = prefs.contains(KEY_LEGACY_PASSTHROUGH)
            val legacy = runCatching { prefs.getBoolean(KEY_LEGACY_PASSTHROUGH, false) }.getOrDefault(false)
            prefs.edit()
                .putString(KEY_PASSTHROUGH_MODE, PassthroughMode.migrateLegacy(legacyPresent, legacy).name)
                .remove(KEY_LEGACY_PASSTHROUGH)
                .apply()
        }
        // v2.0.0 stored a single label; carry it over once, then drop it.
        if (prefs.contains(KEY_LEGACY_LANG_FILTER)) {
            if (prefs.getStringSet(KEY_PREF_LANGS, null) == null) {
                preferredLanguages = when (prefs.getString(KEY_LEGACY_LANG_FILTER, null)) {
                    "English + Arabic" -> setOf("en", "ar")
                    "English Only" -> setOf("en")
                    else -> emptySet()
                }
            }
            prefs.edit().remove(KEY_LEGACY_LANG_FILTER).apply()
        }
        // v1.x settings that never worked: Picture Mode left pixels unchanged under mediacodec, and
        // Dialogue Boost used lavfi dynaudnorm, which this libmpv build lacks (it muted audio entirely).
        if (prefs.contains(KEY_LEGACY_PICTURE) || prefs.contains(KEY_LEGACY_DIALOGUE)) {
            prefs.edit().remove(KEY_LEGACY_PICTURE).remove(KEY_LEGACY_DIALOGUE).apply()
        }
        // A plaintext skip-list URL from an older build is encrypted as soon as these prefs are opened.
        if (prefs.contains(KEY_FAMILY_SKIP_LIST_URL)) secretUrls.read(KEY_FAMILY_SKIP_LIST_URL)
    }

    companion object {
        /** Process-wide: the player reads the skip-list URL on each recomposition, from several instances. */
        private val familySkipListMemo = SecretMemo()

        private const val KEY_ENGINE = "engine"
        private const val KEY_PASSTHROUGH_MODE = "audioPassthroughMode"
        private const val KEY_LEGACY_PASSTHROUGH = "audioPassthrough"
        private const val KEY_LEGACY_PICTURE = "picturePreset"
        private const val KEY_LEGACY_DIALOGUE = "dialogueBoost"
        private const val KEY_SUB_SIZE = "subSize"
        private const val KEY_SUB_BRIGHTNESS = "subBrightness"
        private const val KEY_ASPECT = "aspectMode"
        private const val KEY_HWDEC = "hwdecMode"
        private const val KEY_STATS = "showStats"
        private const val KEY_NIGHT_MODE = "nightMode"
        private const val KEY_PREF_LANGS = "preferredLanguages"
        private const val KEY_LEGACY_LANG_FILTER = "languageFilter"
        private const val KEY_AUTO_RESTORE_AUDIO_SYNC = "autoRestoreAudioSync"
        private const val KEY_AUDIO_DELAY_PREFIX = "audioDelayMs_"
        private const val KEY_MEASURED_WIFI_MBPS = "measuredWifiMbps"
        private const val KEY_HAS_USED_LONG_PRESS = "hasUsedLongPress"
        private const val KEY_PREFERRED_SUBTITLE_LANG = "preferredSubtitleLanguage"
        private const val KEY_AUTO_DOWNLOAD_SUBTITLES = "autoDownloadSubtitles"
        private const val KEY_PREFERRED_AUDIO_LANG = "preferredAudioLanguage"
        private const val KEY_PANIC_SKIP_SECONDS = "panicSkipSeconds"
        private const val KEY_FAMILY_MUTE_PROFANITY = "familyMuteProfanity"
        private const val KEY_FAMILY_AUTO_SKIP_EXPLICIT = "familyAutoSkipExplicit"
        private const val KEY_FAMILY_SKIP_LIST_URL = "familySkipListUrl"
        private const val KEY_TV_SAFE_AREA_DP = "tvSafeAreaDp"
        private const val KEY_RELEASE_HINTS = "releaseHints"
        private const val KEY_RESUME_REWIND_SEC = "resumeRewindSec"
        private const val KEY_STILL_WATCHING_AFTER = "stillWatchingAfter"

        const val DEFAULT_RESUME_REWIND_SEC = 3
        val RESUME_REWIND_OPTIONS: List<Int> = listOf(0, 3, 5, 10)
        const val DEFAULT_STILL_WATCHING_AFTER = 3
        val STILL_WATCHING_OPTIONS: List<Int> = listOf(0, 2, 3, 5)

        const val DEFAULT_SUBTITLE_LANG = "en"
        const val DEFAULT_AUDIO_LANG = "orig"
        const val DEFAULT_PANIC_SKIP_SECONDS = 45
        const val MIN_PANIC_SKIP_SECONDS = 15
        const val MAX_PANIC_SKIP_SECONDS = 120

        val SUBTITLE_LANGUAGE_CODES: Set<String> = setOf("off", "en", "ar", "es", "fr", "de", "tr", "hi")
        val AUDIO_LANGUAGE_CODES: Set<String> = setOf("orig", "en", "ar", "es", "fr", "de", "ja", "ko", "tr", "hi")
        val TV_SAFE_AREA_OPTIONS: List<Int> = listOf(0, 16, 28)
    }
}
