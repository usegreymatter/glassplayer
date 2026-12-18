package com.glassplayer.tv.hub.data

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StreamProbePolicyTest {

    private val proxyUrl = "https://comet.elfhosted.com/playback/abc"
    private val gb = 1024L * 1024L * 1024L
    private val movie = ExpectedStream(isMovie = true, sizeBytes = 40L * gb)

    private fun clientAnswering(range: String?, code: Int = 206): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("x")
                    .apply { if (range != null) header("Content-Range", range) }
                    .header("Content-Type", "video/x-matroska")
                    .body("x".toResponseBody("video/x-matroska".toMediaType()))
                    .build()
            })
            .build()

    // ── classification ─────────────────────────────────────────────────────

    @Test
    fun sizeMismatch_isPlaceholder() {
        // A 700 MB clip served for a 40 GB movie
        val verdict = StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 700L * 1024L * 1024L, movie)
        assertEquals(ProbeVerdict.PLACEHOLDER, verdict)
        // Over 1 GB but far from the scraped size is still wrong
        assertEquals(
            ProbeVerdict.PLACEHOLDER,
            StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 20L * gb, movie)
        )
    }

    @Test
    fun matchingSize_isProven_withinFifteenPercent() {
        assertEquals(ProbeVerdict.PROVEN, StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 40L * gb, movie))
        assertEquals(ProbeVerdict.PROVEN, StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 45L * gb, movie))
        assertEquals(ProbeVerdict.PROVEN, StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 35L * gb, movie))
        assertEquals(ProbeVerdict.PLACEHOLDER, StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 47L * gb, movie))
    }

    @Test
    fun movieUnderOneGb_isPlaceholderEvenWithoutAKnownSize() {
        val noSize = ExpectedStream(isMovie = true, sizeBytes = null)
        assertEquals(ProbeVerdict.PLACEHOLDER, StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 900L * 1024L * 1024L, noSize))
        assertEquals(ProbeVerdict.PROVEN, StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", 3L * gb, noSize))
    }

    @Test
    fun unknownTotalSize_isNotProven_whenAnExpectationExists() {
        assertEquals(ProbeVerdict.NOT_PROVEN, StreamProbePolicy.classifyResponse(proxyUrl, 206, "video/mp4", null, movie))
    }

    @Test
    fun legacyPlaceholderSignalsStillWin() {
        assertEquals(
            ProbeVerdict.PLACEHOLDER,
            StreamProbePolicy.classifyResponse("https://x.example/not_cached.mp4", 206, "video/mp4", 40L * gb, movie)
        )
        assertEquals(ProbeVerdict.PLACEHOLDER, StreamProbePolicy.classifyResponse(proxyUrl, 503, null, null, movie))
    }

    // ── the prober end to end (no network: stubbed OkHttp) ─────────────────

    @Test
    fun timeoutOrError_isNotProven_neverReady() {
        val failing = OkHttpClient.Builder()
            .addInterceptor(Interceptor { throw IOException("timeout") })
            .build()
        val result = DirectStreamProber.probeDirectStream(proxyUrl, failing, movie)
        assertTrue(result is DirectStreamProber.ProbeResult.NotProven)
        assertEquals(ProbeVerdict.NOT_PROVEN, DirectStreamProber.verdictOf(result))
        // Same without an expectation: the legacy fail-open to Ready is gone
        assertTrue(DirectStreamProber.probeDirectStream(proxyUrl, failing) is DirectStreamProber.ProbeResult.NotProven)
    }

    @Test
    fun serverReportedSizeMismatch_isPlaceholder() {
        val result = DirectStreamProber.probeDirectStream(proxyUrl, clientAnswering("bytes 0-0/734003200"), movie)
        assertTrue(result is DirectStreamProber.ProbeResult.UncachedPlaceholder)
    }

    @Test
    fun serverReportedGoodSize_isProven() {
        val total = 40L * gb
        val result = DirectStreamProber.probeDirectStream(proxyUrl, clientAnswering("bytes 0-0/$total"), movie)
        assertEquals(DirectStreamProber.ProbeResult.Ready(proxyUrl), result)
    }

    @Test
    fun unknownTotalOnTheWire_isNotProven() {
        val result = DirectStreamProber.probeDirectStream(proxyUrl, clientAnswering("bytes 0-0/*"), movie)
        assertTrue(result is DirectStreamProber.ProbeResult.NotProven)
    }

    @Test
    fun notProven_carriesTheOriginalUrlOnlyForTheCaller() {
        val failing = OkHttpClient.Builder().addInterceptor(Interceptor { throw IOException("boom") }).build()
        val result = DirectStreamProber.probeDirectStream(proxyUrl, failing) as DirectStreamProber.ProbeResult.NotProven
        assertEquals(proxyUrl, result.url)
        assertFalse(result.reason.contains("http"))
    }

    // ── ordering ───────────────────────────────────────────────────────────

    @Test
    fun order_provenFirst_placeholdersLast_restKeepsRank() {
        val items = listOf("a", "b", "c", "d", "e")
        val verdicts = listOf(ProbeVerdict.PLACEHOLDER, ProbeVerdict.NOT_PROVEN, ProbeVerdict.PROVEN)
        assertEquals(listOf("c", "b", "d", "e", "a"), StreamProbePolicy.orderByVerdict(items, verdicts))
    }

    @Test
    fun order_noneProven_keepsBestRankedFirst() {
        val items = listOf("a", "b", "c", "d")
        val verdicts = listOf(ProbeVerdict.NOT_PROVEN, ProbeVerdict.NOT_PROVEN, ProbeVerdict.NOT_PROVEN)
        assertEquals(items, StreamProbePolicy.orderByVerdict(items, verdicts))
    }

    @Test
    fun order_unprobeableHashCandidateKeepsItsRank() {
        val items = listOf("hash1", "proxy2", "proxy3")
        val verdicts = listOf(null, ProbeVerdict.PROVEN, ProbeVerdict.PLACEHOLDER)
        assertEquals(listOf("hash1", "proxy2", "proxy3"), StreamProbePolicy.orderByVerdict(items, verdicts))
    }
}
