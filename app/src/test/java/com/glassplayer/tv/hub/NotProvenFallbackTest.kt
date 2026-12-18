package com.glassplayer.tv.hub

import com.glassplayer.tv.StartSeekPlan
import com.glassplayer.tv.hub.data.AllDebridClient
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DirectStreamProber
import com.glassplayer.tv.hub.data.DirectStreamProber.ProbeResult
import com.glassplayer.tv.hub.data.ExpectedStream
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ScraperStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotProvenFallbackTest {

    private fun hashless(n: Int, size: Long? = 4_000_000_000L) = RankedStream(
        stream = ScraperStream(
            infoHash = "",
            title = "Movie.$n.mkv",
            sizeBytes = size,
            source = "addon$n",
            directUrl = "https://comet.elfhosted.com/playback/$n"
        ),
        score = 1
    )

    private fun client() = AllDebridClient(
        apiKeyProvider = { "ad_key" },
        baseUrl = "https://mock.ad.local/v4",
        httpClient = OkHttpClient()
    )

    @After
    fun reset() {
        DirectStreamProber.probeOverrideForTest = null
        DirectStreamProber.clearProvenForTest()
    }

    @Test
    fun notProvenAtIndex0_losesToReadyAtIndex1() = runBlocking {
        DirectStreamProber.probeOverrideForTest = { url, _ ->
            if (url.endsWith("/0")) ProbeResult.NotProven("probe timed out or failed", url) else ProbeResult.Ready(url)
        }
        val result = client().resolveBestCachedStream(listOf(hashless(0), hashless(1)))
        assertEquals("https://comet.elfhosted.com/playback/1", result.unrestrictedLink.downloadUrl)
    }

    @Test
    fun allNotProven_returnsTheFirstAsFallback() = runBlocking {
        DirectStreamProber.probeOverrideForTest = { url, _ -> ProbeResult.NotProven("probe timed out or failed", url) }
        val result = client().resolveBestCachedStream(listOf(hashless(0), hashless(1)))
        assertEquals("https://comet.elfhosted.com/playback/0", result.unrestrictedLink.downloadUrl)
    }

    @Test
    fun placeholderThenNothing_stillFails() {
        DirectStreamProber.probeOverrideForTest = { _, _ -> ProbeResult.UncachedPlaceholder("placeholder clip") }
        val error = runCatching { runBlocking { client().resolveBestCachedStream(listOf(hashless(0))) } }.exceptionOrNull()
        assertTrue(error is DebridException)
    }

    @Test
    fun resolveProbe_passesTheExpectedSize() = runBlocking {
        var seen: ExpectedStream? = null
        DirectStreamProber.probeOverrideForTest = { url, expected -> seen = expected; ProbeResult.Ready(url) }
        client().resolveBestCachedStream(listOf(hashless(0, size = 123L)))
        assertEquals(123L, seen?.sizeBytes)
    }

    @Test
    fun alreadyProvenUrl_isNotProbedAgain() = runBlocking {
        DirectStreamProber.recordProven("https://comet.elfhosted.com/playback/0", "https://cdn.example.com/m.mkv", System.currentTimeMillis())
        DirectStreamProber.probeOverrideForTest = { _, _ -> error("must not probe again") }
        val result = client().resolveBestCachedStream(listOf(hashless(0)))
        assertEquals("https://cdn.example.com/m.mkv", result.unrestrictedLink.downloadUrl)
    }

    @Test
    fun startSeekPlan_resumeUsesPendingSeekWithPreviousSync() {
        val plan = StartSeekPlan.of(754_000L)
        assertNull(plan.startPositionInMediaItem)
        assertEquals(754_000L, plan.seekBeforePrepareMs)
        assertTrue(plan.previousSync)
    }

    @Test
    fun startSeekPlan_noResumeKeepsPlainStart() {
        for (pos in listOf(0L, -5L)) {
            val plan = StartSeekPlan.of(pos)
            assertEquals(0L, plan.startPositionInMediaItem)
            assertNull(plan.seekBeforePrepareMs)
            assertEquals(false, plan.previousSync)
        }
    }
}
