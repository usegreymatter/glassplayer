package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTraceTest {

    private fun line(query: String, source: SearchSource = SearchSource.TYPED) =
        searchLogLine(SearchTrace(query, source), resultCount = 3, hasMore = false, latencyMs = 42L)

    @Test
    fun oneLineWithEveryField() {
        assertEquals(
            "q=\"movies with Tom Cruise since 2020\" src=voice person=\"Tom Cruise\" type=movie time=2020- " +
                "genre=- n=3 more=false ms=42",
            line("movies with Tom Cruise since 2020", SearchSource.VOICE)
        )
    }

    @Test
    fun genreAndPaginationAreReported() {
        val out = searchLogLine(SearchTrace("action movies", SearchSource.CHIP), 20, hasMore = true, latencyMs = 5L)
        assertTrue(out, out.contains("src=chip person=- type=movie"))
        assertFalse(out, out.contains("genre=-"))
        assertTrue(out, out.endsWith("n=20 more=true ms=5"))
    }

    @Test
    fun queryIsCutAtEightyCharactersAndStaysOnOneLine() {
        assertEquals("a ".repeat(40).trim(), loggableQuery("a ".repeat(100)).trim())
        assertEquals(80, loggableQuery("word ".repeat(100)).length)
        assertEquals("one two", loggableQuery("one\n\"two"))
        assertFalse(line("first\r\nsecond").contains('\n'))
    }

    @Test
    fun linksAndKeysNeverReachTheLog() {
        val secrets = listOf(
            "https://addon.example/abc123/manifest.json",
            "api_key=0123456789abcdef",
            "0123456789abcdef0123456789abcdef",
            "sk-proj-Ab12Cd34Ef56Gh78Ij90",
            "magnet:?xt=urn:btih:ABCDEF"
        )
        secrets.forEach { secret ->
            val out = line("find $secret please")
            assertFalse(out, out.contains(secret))
            assertFalse(out, out.contains("0123456789abcdef"))
        }
        assertEquals("the secret garden", loggableQuery("the secret garden"))
    }

    @Test
    fun latencyIsMeasuredInMilliseconds() {
        assertEquals(250L, SearchTrace("x", SearchSource.TYPED, startedNs = 1_000_000L).elapsedMs(nowNs = 251_000_000L))
    }
}
