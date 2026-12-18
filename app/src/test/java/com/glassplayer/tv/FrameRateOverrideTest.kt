package com.glassplayer.tv

import com.glassplayer.tv.ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
import com.glassplayer.tv.ContentHdrEvidence.SDR_CONFIRMED
import com.glassplayer.tv.ContentHdrEvidence.UNKNOWN
import com.glassplayer.tv.FrameRatePolicy.ALWAYS
import com.glassplayer.tv.FrameRatePolicy.OFF
import com.glassplayer.tv.FrameRatePolicy.SEAMLESS_ONLY
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v8.9.10 T2-F: the owner's per-title "Match frame rate" Auto / On / Off. */
class FrameRateOverrideTest {

    private val movie = 150L * 60_000L

    private fun tv(hdr10Plus: Boolean, vararg rates: Float) = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = if (hdr10Plus) setOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS) else emptySet(),
        refreshRatesHz = rates.toList()
    )

    private fun decide(
        ev: ContentHdrEvidence,
        display: TvProfile,
        choice: TitleFrameRateOverride,
        durationMs: Long = movie,
        tag: ContentHdrTag = ContentHdrTag.UNKNOWN,
        mode: MatchFrameRateMode = MatchFrameRateMode.MOVIES
    ) = frameRateDecision(FrameRateContent(23.976f, ev, durationMs, tag), display, mode, choice)

    @Test
    fun autoOnOffByEvidenceAndDisplay() {
        for (hdr10Plus in listOf(true, false)) {
            val display = tv(hdr10Plus, 23.976f, 24f, 60f)
            val auto = mapOf(
                SDR_CONFIRMED to ALWAYS,
                PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE to (if (hdr10Plus) SEAMLESS_ONLY else ALWAYS),
                UNKNOWN to SEAMLESS_ONLY
            )
            for ((ev, expected) in auto) {
                val a = decide(ev, display, TitleFrameRateOverride.AUTO)
                assertEquals("auto $ev hdr10+=$hdr10Plus", expected, a.policy)
                assertFalse("auto is not manual", a.manual)
                val on = decide(ev, display, TitleFrameRateOverride.ON)
                assertEquals("on $ev hdr10+=$hdr10Plus", ALWAYS, on.policy)
                assertTrue(on.manual)
                assertFalse("the owner decided, not the HDR10+ guard", on.hdrBlocked)
                val off = decide(ev, display, TitleFrameRateOverride.OFF)
                assertEquals("off $ev hdr10+=$hdr10Plus", OFF, off.policy)
                assertTrue(off.manual)
            }
        }
    }

    @Test
    fun onIgnoresTagDurationAndGlobalPrefButNeedsAMatchingMode() {
        val display = tv(true, 23.976f, 24f)
        assertEquals(ALWAYS, decide(UNKNOWN, display, TitleFrameRateOverride.ON, tag = ContentHdrTag.HDR10_PLUS).policy)
        assertEquals(ALWAYS, decide(UNKNOWN, display, TitleFrameRateOverride.ON, durationMs = 60_000L).policy)
        assertEquals(ALWAYS, decide(UNKNOWN, display, TitleFrameRateOverride.ON, mode = MatchFrameRateMode.OFF).policy)
        assertEquals(ALWAYS, decide(UNKNOWN, display, TitleFrameRateOverride.ON, mode = MatchFrameRateMode.SEAMLESS_ONLY).policy)
        // no 23.976 / 24 mode (or multiple): nothing to switch to
        val noMode = decide(UNKNOWN, tv(true, 25f, 50f, 60f), TitleFrameRateOverride.ON)
        assertEquals(SEAMLESS_ONLY, noMode.policy)
        assertTrue(noMode.manual)
        assertEquals(SEAMLESS_ONLY, decide(UNKNOWN, TvProfile.UNKNOWN, TitleFrameRateOverride.ON).policy)
    }

    @Test
    fun offBeatsEverythingAndAutoIsTheUnchangedLattice() {
        val display = tv(false, 23.976f, 24f)
        assertEquals(OFF, decide(SDR_CONFIRMED, display, TitleFrameRateOverride.OFF).policy)
        assertEquals(
            frameRateDecision(FrameRateContent(23.976f, SDR_CONFIRMED, movie), display, MatchFrameRateMode.MOVIES),
            decide(SDR_CONFIRMED, display, TitleFrameRateOverride.AUTO)
        )
        assertEquals(OFF, decide(SDR_CONFIRMED, display, TitleFrameRateOverride.AUTO, mode = MatchFrameRateMode.OFF).policy)
    }

    @Test
    fun hudMarksManualDecisionsOnly() {
        val display = tv(false, 23.976f, 60f)
        val on = decide(SDR_CONFIRMED, display, TitleFrameRateOverride.ON)
        assertEquals("23.976 · TV 23.976 Hz (manual)", frameRateHudLine(23.976f, 23.976f, on))
        assertEquals("23.976 · TV 60 Hz (switch requested) (manual)", frameRateHudLine(23.976f, 60f, on))
        val off = decide(SDR_CONFIRMED, display, TitleFrameRateOverride.OFF)
        assertEquals("TV 60 Hz (match off) (manual)", frameRateHudLine(23.976f, 60f, off))
        val auto = decide(SDR_CONFIRMED, display, TitleFrameRateOverride.AUTO)
        assertEquals("23.976 · TV 23.976 Hz", frameRateHudLine(23.976f, 23.976f, auto))
        // nothing to say -> nothing to mark
        assertEquals("", frameRateHudLine(0f, 60f, on))
    }

    @Test
    fun keyParseRoundTripsAndUnknownIsAuto() {
        for (o in TitleFrameRateOverride.entries) assertEquals(o, TitleFrameRateOverride.fromKey(o.key))
        assertEquals(TitleFrameRateOverride.AUTO, TitleFrameRateOverride.fromKey(null))
        assertEquals(TitleFrameRateOverride.AUTO, TitleFrameRateOverride.fromKey(""))
        assertEquals(TitleFrameRateOverride.AUTO, TitleFrameRateOverride.fromKey("always"))
        assertEquals(TitleFrameRateOverride.ON, TitleFrameRateOverride.fromKey("on"))
        assertEquals(TitleFrameRateOverride.OFF, TitleFrameRateOverride.fromKey("off"))
        assertEquals(TitleFrameRateOverride.ON, TitleFrameRateOverride.AUTO.next())
        assertEquals(TitleFrameRateOverride.OFF, TitleFrameRateOverride.ON.next())
        assertEquals(TitleFrameRateOverride.AUTO, TitleFrameRateOverride.OFF.next())
        assertTrue(TitleFrameRateOverride.ON.label.contains("May blank the screen for a second on some TVs"))
    }

    @Test
    fun settingsRowIsMutatingNeverFirstAndNeverTheInitialFocus() {
        assertTrue(SettingsFocusPolicy.isMutating(SettingsSheetRow.Setting(PlayerSetting.FRAME_RATE_OVERRIDE)))
        assertEquals("Match frame rate (this title)", PlayerSetting.FRAME_RATE_OVERRIDE.label)
        assertTrue(PlayerSetting.FRAME_RATE_OVERRIDE in MEDIA3_SETTINGS)
        assertTrue(PlayerSetting.FRAME_RATE_OVERRIDE in MPV_SETTINGS)
        assertTrue(MEDIA3_SETTINGS.first() != PlayerSetting.FRAME_RATE_OVERRIDE)
        for (ch in listOf(false, true)) for (cast in listOf(false, true)) {
            val rows = PlayerSettingsSheetModel.buildRows(ch, cast, MEDIA3_SETTINGS, moreExpanded = true)
            val idx = rows.indexOf(SettingsSheetRow.Setting(PlayerSetting.FRAME_RATE_OVERRIDE))
            assertTrue("row present and not first", idx > 0)
            assertEquals(SettingsFocusPolicy.PLAYER_SHEET_FIRST_ROW_INDEX, SettingsFocusPolicy.initialFocusIndex(rows))
            assertFalse(SettingsFocusPolicy.isMutating(rows[SettingsFocusPolicy.initialFocusIndex(rows)]))
        }
    }
}
