package com.glassplayer.tv

import com.glassplayer.tv.hub.data.FlightRecorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothnessStatsTest {
    private val ms = 1_000_000L
    private val logs = mutableListOf<String>()
    private val tracker = SmoothnessTracker({ 60f }) { event, detail -> logs += "$event $detail" }

    @Test
    fun `histogram reports jank and percentiles, then resets`() {
        val h = FrameHistogram()
        repeat(8) { h.add(10 * ms, 33 * ms) }
        repeat(2) { h.add(50 * ms, 33 * ms) }
        val s = h.drain()!!
        assertEquals(10, s.frames)
        assertEquals(20.0, s.jankPercent, 0.001)
        assertEquals(10.5, s.p50Ms, 0.001)
        assertEquals(50.5, s.p90Ms, 0.001)
        assertNull(h.drain())
    }

    @Test
    fun `very long and invalid frames stay in range`() {
        val h = FrameHistogram()
        h.add(0L, 33 * ms)
        h.add(-1L, 33 * ms)
        assertNull(h.drain())
        h.add(5_000 * ms, 33 * ms)
        assertEquals(250.0, h.drain()!!.p90Ms, 0.001)
    }

    @Test
    fun `newest screen owns the frames while the old one is still fading out`() {
        val home = ScreenVisit(SmoothScreen.HOME, 0L)
        val detail = ScreenVisit(SmoothScreen.DETAIL, 0L)
        tracker.enter(home)
        tracker.frame(10 * ms, 33 * ms)
        tracker.enter(detail)
        tracker.frame(10 * ms, 33 * ms)
        tracker.exit(home)
        tracker.exit(detail)
        assertEquals(
            listOf(
                "screen_frames screen=home frames=1 janky=0.0 p50=10.5 p90=10.5 hz=60.00",
                "screen_frames screen=detail frames=1 janky=0.0 p50=10.5 p90=10.5 hz=60.00"
            ),
            logs
        )
    }

    @Test
    fun `nothing is logged without frames or without a screen`() {
        tracker.frame(10 * ms, 33 * ms)
        val visit = ScreenVisit(SmoothScreen.SEARCH, 0L)
        tracker.enter(visit)
        tracker.flush()
        tracker.exit(visit)
        assertEquals(emptyList<String>(), logs)
    }

    @Test
    fun `the tick runs only for a measured screen on a started activity`() {
        assertTrue(shouldTick(stopped = false, hasActive = true))
        assertFalse(shouldTick(stopped = true, hasActive = true))
        assertFalse(shouldTick(stopped = false, hasActive = false))
        assertFalse(shouldTick(stopped = true, hasActive = false))
    }

    @Test
    fun `screen open time is logged once`() {
        val visit = ScreenVisit(SmoothScreen.PLAYER_OVERLAY, 100L)
        tracker.content(visit, 940L)
        tracker.content(visit, 2_000L)
        assertEquals(listOf("screen_open screen=player-overlay ms=840"), logs)
    }

    @Test
    fun `smoothness lines are capped and leave other history alone`() {
        FlightRecorder.resetForTesting()
        FlightRecorder.playback("first_frame", "ttff=1ms")
        repeat(FlightRecorder.MAX_ENTRIES + 10) { FlightRecorder.system("screen_frames", "screen=home n=$it") }
        val entries = FlightRecorder.snapshot()
        assertEquals("first_frame", entries.first().event)
        assertEquals(FlightRecorder.MAX_PERF_ENTRIES + 1, entries.size)
        assertEquals("screen=home n=${FlightRecorder.MAX_ENTRIES + 9}", entries.last().detail)
        FlightRecorder.resetForTesting()
    }
}
