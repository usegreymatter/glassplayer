package com.glassplayer.tv

import android.content.Context

/** Persists user-tunable player settings across launches. Unknown stored values fall back to defaults. */
class PlayerPrefs(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("glassplayer_prefs", Context.MODE_PRIVATE)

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

    var audioPassthrough: Boolean
        get() = prefs.getBoolean("audioPassthrough", false)
        set(v) = prefs.edit().putBoolean("audioPassthrough", v).apply()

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

    fun getAudioDelayForOutput(outputKey: String): Int =
        prefs.getInt(audioDelayKey(outputKey), 0)
            .coerceIn(AudioSyncHelper.MIN_DELAY_MS, AudioSyncHelper.MAX_DELAY_MS)

    fun setAudioDelayForOutput(outputKey: String, delayMs: Int) {
        val clamped = delayMs.coerceIn(AudioSyncHelper.MIN_DELAY_MS, AudioSyncHelper.MAX_DELAY_MS)
        prefs.edit().putInt(audioDelayKey(outputKey), clamped).apply()
    }

    fun clearAudioDelayForOutput(outputKey: String) {
        prefs.edit().remove(audioDelayKey(outputKey)).apply()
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
    }

    companion object {
        private const val KEY_ENGINE = "engine"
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
    }
}
