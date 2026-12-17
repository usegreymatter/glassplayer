package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameRatePrefsTest {

    private class MapKv : SimpleKv {
        val m = mutableMapOf<String, Any>()
        override fun getString(key: String) = m[key] as? String
        override fun putString(key: String, value: String) { m[key] = value }
        override fun getLong(key: String) = m[key] as? Long
        override fun putLong(key: String, value: Long) { m[key] = value }
        override fun getBoolean(key: String) = m[key] as? Boolean
    }

    @Test
    fun defaultIsMovies() {
        assertEquals(MatchFrameRateMode.MOVIES, FrameRatePrefs(MapKv()).mode)
    }

    @Test
    fun roundTripsEveryMode() {
        val kv = MapKv()
        for (mode in MatchFrameRateMode.entries) {
            FrameRatePrefs(kv).mode = mode
            assertEquals(mode, FrameRatePrefs(kv).mode) // fresh instance = re-read from storage
        }
    }

    @Test
    fun garbageFallsBackToDefault() {
        val kv = MapKv().apply { m[FrameRatePrefs.KEY_MODE] = "bogus" }
        assertEquals(MatchFrameRateMode.MOVIES, FrameRatePrefs(kv).mode)
    }

    @Test
    fun legacyToggleOffMigratesToOffAndNewValueWins() {
        val kv = MapKv().apply { m[FrameRatePrefs.KEY_LEGACY_AUTO_MATCH] = false }
        assertEquals(MatchFrameRateMode.OFF, FrameRatePrefs(kv).mode)
        FrameRatePrefs(kv).mode = MatchFrameRateMode.MOVIES
        assertEquals(MatchFrameRateMode.MOVIES, FrameRatePrefs(kv).mode)
        assertEquals(MatchFrameRateMode.MOVIES, FrameRatePrefs(MapKv().apply { m[FrameRatePrefs.KEY_LEGACY_AUTO_MATCH] = true }).mode)
    }

    @Test
    fun labelsMatchSettingsRow() {
        assertEquals(
            listOf("Movies (default)", "Seamless only", "Off"),
            MatchFrameRateMode.entries.map { it.label }
        )
    }

    @Test
    fun switchTimeRoundTripPerDisplayAndClamped() {
        val kv = MapKv()
        val p = FrameRatePrefs(kv)
        assertNull(p.getSwitchMs("0_A"))
        p.putSwitchMs("0_A", 1_100)
        p.putSwitchMs("1_B", 99_999)
        assertEquals(1_100L, FrameRatePrefs(kv).getSwitchMs("0_A"))
        assertEquals(DisplayModeSwitcher.MAX_WAIT_MS, FrameRatePrefs(kv).getSwitchMs("1_B"))
        assertNull(FrameRatePrefs(kv).getSwitchMs("2_C"))
    }
}
