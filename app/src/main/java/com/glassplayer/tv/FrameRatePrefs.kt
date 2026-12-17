package com.glassplayer.tv

import android.content.SharedPreferences

/** Minimal key/value seam so the frame-rate prefs logic is unit-testable without Android. */
interface SimpleKv {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun getLong(key: String): Long?
    fun putLong(key: String, value: Long)
    fun getBoolean(key: String): Boolean?
}

class SharedPrefsKv(private val prefs: SharedPreferences) : SimpleKv {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
    override fun getLong(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0L) else null
    override fun putLong(key: String, value: Long) = prefs.edit().putLong(key, value).apply()
    override fun getBoolean(key: String): Boolean? = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
}

/**
 * "Match Frame Rate" mode plus measured per-display mode-switch times.
 * Default is [MatchFrameRateMode.MOVIES]; a user who had the old 24Hz toggle switched off keeps OFF.
 */
class FrameRatePrefs(private val kv: SimpleKv) : SwitchTimeStore {

    var mode: MatchFrameRateMode
        get() = MatchFrameRateMode.fromKey(kv.getString(KEY_MODE))
            ?: if (kv.getBoolean(KEY_LEGACY_AUTO_MATCH) == false) MatchFrameRateMode.OFF else MatchFrameRateMode.DEFAULT
        set(v) = kv.putString(KEY_MODE, v.key)

    override fun getSwitchMs(displayKey: String): Long? =
        kv.getLong(switchKey(displayKey))?.takeIf { it in 1L..DisplayModeSwitcher.MAX_WAIT_MS }

    override fun putSwitchMs(displayKey: String, ms: Long) {
        kv.putLong(switchKey(displayKey), ms.coerceIn(1L, DisplayModeSwitcher.MAX_WAIT_MS))
    }

    private fun switchKey(displayKey: String) = "$KEY_SWITCH_PREFIX${displayKey.trim()}"

    companion object {
        const val KEY_MODE = "matchFrameRateMode"
        const val KEY_LEGACY_AUTO_MATCH = "autoFrameRateMatch"
        const val KEY_SWITCH_PREFIX = "displaySwitchMs_"
    }
}
