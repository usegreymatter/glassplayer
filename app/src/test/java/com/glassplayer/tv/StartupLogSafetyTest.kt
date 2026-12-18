package com.glassplayer.tv

import com.glassplayer.tv.hub.data.LastGoodStreamStore
import com.glassplayer.tv.hub.data.LastGoodStreams
import com.glassplayer.tv.hub.data.ScraperStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StartupLogSafetyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val keyed = "https://addon.example.com/stream/APIKEY123456789SECRETTOKEN/movie.mkv" +
        "?token=abcdef0123456789abcdef0123456789&apikey=ZZZ"
    private val debrid = "http://192.168.1.50:8080/x/KEY"

    private val forbidden = listOf(
        keyed, debrid, "addon.example.com", "example.com", "/stream/", "APIKEY123456789SECRETTOKEN",
        "abcdef0123456789abcdef0123456789", "apikey=ZZZ", "token=", "ZZZ", "192.168.1.50", "8080",
        "/x/KEY", "movie.mkv", "SECRETTOKEN"
    )

    /** Each sensitive string as a bare value and embedded in longer text, with and without a scheme. */
    private val variants: List<String> = listOf(keyed, debrid).flatMap { u ->
        listOf(u, "failed to open $u now", "retry=$u;x", u.substringAfter("://"))
    } + listOf(
        "APIKEY123456789SECRETTOKEN", "abcdef0123456789abcdef0123456789", "addon.example.com",
        "192.168.1.50:8080", "/stream/APIKEY123456789SECRETTOKEN/movie.mkv"
    )

    private fun assertClean(out: String) {
        for (f in forbidden) assertFalse("leaked '$f' in: $out", out.contains(f))
    }

    @Test
    fun everyTimelineEntryPoint_neverEmitsUrlHostPathTokenKeyOrIp() {
        val lines = mutableListOf<String>()
        val t = StartupTimeline(clock = { 5L }, sink = { lines += it })
        for (v in variants) {
            t.begin(v, v, 0L)                       // src, title
            t.beginIfIdle(v, v, 12L)
            t.mark(v, v to v, "k" to v)             // stage, field key, value
            t.mark("probe", "i" to 1, "result" to v, "detail" to listOf(v, 3), "n" to Pair(v, v))
            t.finish("done", "err" to v)
            t.finish(v)
            lines += StartupTimeline.formatLine(1, 2L, v, listOf(v to v))
            lines += StartupTimeline.safeValue(v)
            lines += StartupTimeline.safeKey(v)
            lines += StartupTimeline.safeValue(RuntimeException(v))
        }
        assertFalse(lines.isEmpty())
        lines.forEach(::assertClean)
    }

    @Test
    fun lastGoodMarks_onlyCarryBooleansAndNumbers() {
        val lines = mutableListOf<String>()
        val t = StartupTimeline(clock = { 5L }, sink = { lines += it })
        t.begin("cw", "Dune", 0L)
        t.mark("lastgood", "tried" to true, "hit" to false)
        t.mark("lastgood_saved")
        assertEquals("id=1 +0ms lastgood tried=true hit=false", lines[1].replace(Regex("\\+\\d+ms"), "+0ms"))
        assertEquals("id=1 +0ms lastgood_saved", lines[2].replace(Regex("\\+\\d+ms"), "+0ms"))
    }

    @Test
    fun lastGoodPersistedPayload_containsNoUrlHostPathTokenKeyOrIp() {
        val stream = ScraperStream(
            infoHash = keyed,
            fileIdx = 2,
            title = keyed,
            filename = debrid,
            sizeBytes = 123_456L,
            source = keyed,
            directUrl = keyed
        )
        for (provider in variants + listOf(null)) {
            val id = LastGoodStreams.identityOf(stream.copy(source = provider ?: "Comet"), provider, 1L)
            assertClean(LastGoodStreams.encode(mapOf("movie:1:0:0" to id)))
        }
        // The file the store really writes
        val dir: File = tmp.newFolder()
        val store = LastGoodStreamStore { dir }
        store.put("movie:1:0:0", LastGoodStreams.identityOf(stream, debrid, 1L))
        store.put("movie:2:0:0", LastGoodStreams.identityOf(stream.copy(source = "addon.example.com/stream/APIKEY123456789SECRETTOKEN"), "192.168.1.50:8080/x/KEY", 1L))
        dir.walkTopDown().filter { it.isFile }.forEach { assertClean(it.readText()) }
    }
}
