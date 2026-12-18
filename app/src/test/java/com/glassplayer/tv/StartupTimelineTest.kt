package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupTimelineTest {

    private var now = 1_000L
    private val lines = mutableListOf<String>()
    private val timeline = StartupTimeline(clock = { now }, sink = { lines += it })

    @Test
    fun stagesCarryMillisecondsSinceThePress_andAPerPressId() {
        timeline.begin("cw", "Dune Part Two", 120_000L)
        now += 250
        timeline.mark("imdb_ok")
        now += 4_100
        timeline.mark("scrape_done", "n" to 42, "detailReuse" to false)

        assertEquals("id=1 +0ms t0 src=cw title=Dune_Part_Two resumeMs=120000", lines[0])
        assertEquals("id=1 +250ms imdb_ok", lines[1])
        assertEquals("id=1 +4350ms scrape_done n=42 detailReuse=false", lines[2])

        timeline.begin("cw", "Sugah", 0L)
        assertTrue(lines.last().startsWith("id=2 +0ms t0"))
    }

    @Test
    fun marksAreSilentWithoutAPress_andAfterFinish() {
        assertFalse(timeline.mark("engine_create"))
        timeline.begin("play", "X", 0L)
        now += 10
        assertTrue(timeline.finish("rendered_first_frame"))
        assertFalse(timeline.mark("late_event"))
        assertEquals(2, lines.size)
        assertTrue(lines.last().contains("rendered_first_frame"))
    }

    @Test
    fun beginIfIdle_keepsARunningPress_butReplacesAStaleOne() {
        val first = timeline.begin("cw", "A", 0L)
        now += 1_000
        assertEquals(first, timeline.beginIfIdle("play", "B", 0L))
        now += StartupTimeline.STALE_MS
        assertEquals(first + 1, timeline.beginIfIdle("play", "B", 0L))
    }

    @Test
    fun neverEmitsUrlsHostsPathsTokensOrHashes() {
        val url = "https://addon.example.com/realdebrid/KEY123/playback/abc?token=SECRETTOKEN"
        timeline.begin("cw", url, 0L)
        timeline.mark("probe", "host" to "comet.elfhosted.com", "path" to "/playback/abc/def", "ip" to "192.168.1.20")
        timeline.mark("resolve_ok", "provider" to "Real-Debrid", "hash" to "ABCDEF0123456789ABCDEF0123456789ABCDEF01")
        timeline.mark("probe", "query" to "x?token=abc", "url" to url)

        val all = lines.joinToString("\n")
        for (leak in listOf("http", "://", "SECRET", "KEY123", "elfhosted", "/playback", "192.168", "ABCDEF0123", "token=")) {
            assertFalse("leaked $leak in: $all", all.contains(leak))
        }
        assertTrue(all.contains("provider=Real-Debrid"))
        assertTrue(all.contains("<redacted>"))
    }

    @Test
    fun formatLine_sanitisesKeysAndTruncatesTitles() {
        val line = StartupTimeline.formatLine(7, 12L, "st age", listOf("bad key!" to "ok"))
        assertEquals("id=7 +12ms st_age bad_key_=ok", line)
        timeline.begin("cw", "Word ".repeat(30), 0L)
        assertTrue(lines.first().contains("title=Word_Word_"))
        assertTrue(lines.first().length < 100)
    }
}
