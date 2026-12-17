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

/** Owner tri-state for the per-display HDR switch proof. */
enum class HdrSwitchOwner(val key: String, val label: String) {
    LEARNED("learned", "Learned automatically"),
    ON("on", "On"),
    OFF("off", "Off");

    fun next(): HdrSwitchOwner = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromKey(key: String?): HdrSwitchOwner = entries.firstOrNull { it.key == key } ?: LEARNED
    }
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

    /** Raw proof flag: this display switched PQ cleanly under an owner-kept manual switch. */
    fun getHdrSwitchProven(displayKey: String): Boolean = kv.getString(provenKey(displayKey)) == "1"

    fun setHdrSwitchProven(displayKey: String, proven: Boolean) {
        kv.putString(provenKey(displayKey), if (proven) "1" else "0")
    }

    /** Owner's "Smooth film motion for HDR on this TV" choice for this display; default [HdrSwitchOwner.LEARNED]. */
    fun getHdrSwitchOwner(displayKey: String): HdrSwitchOwner = HdrSwitchOwner.fromKey(kv.getString(ownerKey(displayKey)))

    /** ON sets proof now; OFF clears it and blocks learning; LEARNED leaves the proof as it is (Off -> Learned stays cleared). */
    fun setHdrSwitchOwner(displayKey: String, owner: HdrSwitchOwner) {
        kv.putString(ownerKey(displayKey), owner.key)
        when (owner) {
            HdrSwitchOwner.ON -> setHdrSwitchProven(displayKey, true)
            HdrSwitchOwner.OFF -> setHdrSwitchProven(displayKey, false)
            HdrSwitchOwner.LEARNED -> Unit
        }
    }

    /** What [frameRateDecision] sees: proof only counts when the owner has not switched it Off. */
    fun isHdrSwitchProven(displayKey: String): Boolean =
        getHdrSwitchOwner(displayKey) != HdrSwitchOwner.OFF && getHdrSwitchProven(displayKey)

    /** Learning path: records proof unless the owner disabled it. Returns whether it was recorded. */
    fun learnHdrSwitchProven(displayKey: String): Boolean {
        if (getHdrSwitchOwner(displayKey) == HdrSwitchOwner.OFF) return false
        setHdrSwitchProven(displayKey, true)
        return true
    }

    private fun provenKey(displayKey: String) = "$KEY_PROVEN_PREFIX${displayKey.trim()}"
    private fun ownerKey(displayKey: String) = "$KEY_OWNER_PREFIX${displayKey.trim()}"

    companion object {
        const val KEY_PROVEN_PREFIX = "hdrSwitchProven_"
        const val KEY_OWNER_PREFIX = "hdrSwitchOwner_"
        const val KEY_MODE = "matchFrameRateMode"
        const val KEY_LEGACY_AUTO_MATCH = "autoFrameRateMatch"
        const val KEY_SWITCH_PREFIX = "displaySwitchMs_"
    }
}
