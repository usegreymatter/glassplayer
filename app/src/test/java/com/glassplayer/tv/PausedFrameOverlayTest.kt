package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class PausedFrameOverlayTest {
    companion object {
        @JvmStatic
        @BeforeClass
        fun pinLocale() {
            // The 12 h formatter is created when MinimalGlassOverlayKt loads; pin the locale first.
            java.util.Locale.setDefault(java.util.Locale.US)
        }
    }

    @Test
    fun stageTimingBoundaries() {
        assertEquals(PauseStage.Hud, pauseStageFor(0))
        assertEquals(PauseStage.Hud, pauseStageFor(5_999))
        assertEquals(PauseStage.PureFrame, pauseStageFor(6_000))
        assertEquals(PauseStage.PureFrame, pauseStageFor(59_999))
        assertEquals(PauseStage.Drift, pauseStageFor(60_000))
        assertEquals(PauseStage.Drift, pauseStageFor(179_999))
        assertEquals(PauseStage.Gallery, pauseStageFor(180_000))
        assertEquals(PauseStage.Hud, pauseStageFor(-5))
    }

    @Test
    fun anyKeyResetsToHud() {
        val lastKeyAt = 1_000_000L
        assertEquals(PauseStage.Gallery, pauseStageFor(pauseIdleMs(lastKeyAt + 200_000, lastKeyAt)))
        val keyAgain = lastKeyAt + 200_000
        assertEquals(PauseStage.Hud, pauseStageFor(pauseIdleMs(keyAgain, keyAgain)))
        assertEquals(0L, pauseIdleMs(5L, 10L)) // clock never goes negative
    }

    @Test
    fun captionAndVignetteStrengthPerStage() {
        assertEquals(0f, captionAlphaFor(PauseStage.Hud), 0f)
        assertEquals(1f, captionAlphaFor(PauseStage.PureFrame), 0f)
        assertEquals(0.7f, captionAlphaFor(PauseStage.Drift), 0f)
        assertEquals(0f, captionAlphaFor(PauseStage.Gallery), 0f)
        assertEquals(1f, vignetteStrengthFor(PauseStage.PureFrame), 0f)
        assertEquals(0.5f, vignetteStrengthFor(PauseStage.Gallery), 0f)
    }

    @Test
    fun episodeCaption() {
        val c = buildPauseCaption("logo", 2, 5, "Ozymandias", 2013, 47, listOf("A", "B", "C", "D"))
        assertEquals("S2 · E5 · \"Ozymandias\"", c.episodeLine)
        assertEquals("A · B · C", c.castLine)
        assertEquals("S2 · E5", buildPauseCaption(null, 2, 5, " ", null, null, emptyList()).episodeLine)
    }

    @Test
    fun movieCaptionAndMissingFields() {
        assertEquals("2013 · 2h 15m", buildPauseCaption(null, null, null, null, 2013, 135, emptyList()).episodeLine)
        assertEquals("2013", buildPauseCaption(null, null, null, null, 2013, null, emptyList()).episodeLine)
        assertEquals("45m", buildPauseCaption(null, null, null, null, null, 45, emptyList()).episodeLine)
        val empty = buildPauseCaption("", null, null, null, null, 0, listOf("", " "))
        assertNull(empty.episodeLine)
        assertNull(empty.castLine)
        assertNull(empty.logoUrl)
    }

    private val now = Instant.parse("2024-01-01T22:55:00Z").toEpochMilli() // 22:55 UTC

    @Test
    fun remainingLine24h() {
        assertEquals("47 min left · ends 23:42", formatRemainingLine(47 * 60_000L, now, true, ZoneOffset.UTC))
    }

    @Test
    fun remainingLine12h() {
        val line = formatRemainingLine(47 * 60_000L, now, false, ZoneOffset.UTC)
        assertTrue(line, Regex("""47 min left · ends 11:42[\s  ]?PM""").matches(line))
        assertTrue(formatRemainingLine(135 * 60_000L, now, true, ZoneOffset.UTC).startsWith("2h 15m left · ends 01:10"))
    }

    @Test
    fun driftStaysWithinSixteenDp() {
        var phase = 0f
        while (phase < 6.2832f) {
            val (x, y) = driftOffsetDp(phase)
            assertTrue(Math.abs(x) <= 16.001f && Math.abs(y) <= 16.001f)
            phase += 0.01f
        }
    }

    @Test
    fun bottomVignetteIsZeroAtFrameCentreAndBounded() {
        val w = 1920f
        val h = 1080f
        val band = 120f
        assertEquals(0f, bottomVignetteAlphaAt(w / 2, h / 2, w, h, band), 0f)
        assertEquals(0f, bottomVignetteAlphaAt(w * 0.9f, h * 0.2f, w, h, band), 0f)
        assertTrue(bottomVignetteAlphaAt(0f, h, w, h, band) <= 0.76f) // corner: 55% radial + 45% band composited
        assertTrue(bottomVignetteAlphaAt(0f, h - band - 1f, w, h, band) <= 0.56f)
        assertTrue(bottomVignetteAlphaAt(w, h, w, h, band) <= 0.45f + 0.001f)
    }

    @Test
    fun oledDimIsOffByDefaultAndOnlyAfterFiveMinutes() {
        assertEquals(0f, oledDimTarget(600_000, false), 0f)
        assertEquals(0f, oledDimTarget(299_999, true), 0f)
        assertEquals(0.30f, oledDimTarget(300_000, true), 0f)
    }

    @Test
    fun wakeConsumesEverythingButMediaTransportKeys() {
        for (stage in listOf(PauseStage.PureFrame, PauseStage.Drift, PauseStage.Gallery)) {
            assertTrue(wakeConsumesKey(stage, false))
            assertTrue(!wakeConsumesKey(stage, true))
        }
        assertTrue(!wakeConsumesKey(PauseStage.Hud, false)) // visible HUD: normal handling
    }

    @Test
    fun captionLogoRequestMatchesPrefetchRequest() {
        // The prefetch and the caption share one URL + size derivation, so pausing is a cache read.
        val url = "https://image.tmdb.org/t/p/w500/logo.png"
        val prefetch = pauseLogoSpec(url, 2f)
        val caption = buildPauseCaption(url, 1, 1, "x", null, null, emptyList())
        val captionSpec = pauseLogoSpec(caption.logoUrl, 2f)
        assertNotNull(prefetch)
        assertEquals(prefetch, captionSpec)
        assertEquals(480, prefetch!!.widthPx)
        assertEquals(144, prefetch.heightPx)
        assertNull(pauseLogoSpec(null, 2f))
    }
}
