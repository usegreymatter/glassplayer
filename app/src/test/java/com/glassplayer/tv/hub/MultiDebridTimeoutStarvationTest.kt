package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CLOUD_FALLBACK_TIMEOUT_MS
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.INTERACTIVE_RESOLVE_TIMEOUT_MS
import com.glassplayer.tv.hub.data.MAX_MULTI_RESOLVE_TIMEOUT_MS
import com.glassplayer.tv.hub.data.MultiDebridRouter
import com.glassplayer.tv.hub.data.PROVIDER_TIMEOUT_MS
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdTorrentFile
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.computeProviderSliceMs
import com.glassplayer.tv.hub.data.interactiveResolveTimeoutMs
import com.glassplayer.tv.hub.data.resolveWithDeadline
import com.glassplayer.tv.hub.data.runPrimaryWithCloudFallback
import com.glassplayer.tv.hub.ui.ResolveDeadline
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MultiDebridTimeoutStarvationTest {

    private fun sampleCandidate(): RankedStream = StreamRanker.scoreStream(
        ScraperStream(
            title = "Interstellar.2014.2160p.UHD.BluRay.x265.mkv",
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            source = "Torrentio",
            resolution = "2160p",
            sizeBytes = 24_000_000_000L,
            filename = "Interstellar.2014.2160p.UHD.BluRay.x265.mkv"
        )
    )

    private open class FakeProvider(
        private val onResolve: suspend () -> ResolvedStreamResult = { throw DebridException(404, false, "miss") },
        private val onTorrents: suspend () -> List<RdTorrent> = { emptyList() },
        private val onDetails: suspend (String) -> Result<RdTorrentDetails> = { Result.failure(DebridException(404, false, "missing")) },
        private val onUnrestrict: suspend (String) -> Result<String> = { Result.failure(DebridException(400, false, "unsupported")) },
        private val onOrder: suspend (String) -> Result<RdTorrent> = { Result.failure(DebridException(503, false, "down")) }
    ) : DebridProvider {
        val resolveCalls = AtomicInteger(0)

        override suspend fun resolveBestCachedStream(
            rankedStreams: List<RankedStream>,
            maxAttempts: Int,
            season: Int?,
            episode: Int?,
            onProgress: ((String) -> Unit)?
        ): ResolvedStreamResult {
            resolveCalls.incrementAndGet()
            return onResolve()
        }

        override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> = onOrder(magnetOrHash)
        override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = onTorrents()
        override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> = onDetails(torrentId)
        override suspend fun unrestrictDirectLink(link: String): Result<String> = onUnrestrict(link)
        override suspend fun deleteTorrent(torrentId: String) = Unit
        override fun clearAllCaches() = Unit
    }

    @Test
    fun dynamicProviderSlicesPreventThirdAndFourthProviderStarvationUnderTightDeadline() = runBlocking {
        val candidate = sampleCandidate()
        val unblockHangingCalls = CountDownLatch(1)
        val hangingProvider = {
            FakeProvider(onResolve = {
                // Simulate blocking OkHttp socket stall that ignores coroutine cancellation
                unblockHangingCalls.await(2, TimeUnit.SECONDS)
                throw IOException("timed out")
            })
        }
        val rd = hangingProvider()
        val torBox = hangingProvider()
        val allDebrid = hangingProvider()
        val premiumizeHit = ResolvedStreamResult(
            rankedStream = candidate,
            unrestrictedLink = RdUnrestrictedLink(
                id = "pm_123",
                filename = "Interstellar.2014.2160p.mkv",
                fileSize = 24_000_000_000L,
                downloadUrl = "https://cdn.premiumize.example/interstellar.mkv"
            ),
            torrentId = null
        )
        val premiumize = FakeProvider(onResolve = { premiumizeHit })

        // Even though providerTimeoutMs (8,000ms) > total budget (600ms), dynamic slicing gives
        // each of the 4 providers ~140ms so providers 1..3 time out cleanly and provider 4 succeeds!
        val router = MultiDebridRouter(
            entries = listOf(
                MultiDebridRouter.ProviderEntry("Real-Debrid", rd) { true },
                MultiDebridRouter.ProviderEntry("TorBox", torBox) { true },
                MultiDebridRouter.ProviderEntry("AllDebrid", allDebrid) { true },
                MultiDebridRouter.ProviderEntry("Premiumize", premiumize) { true }
            ),
            providerTimeoutMs = PROVIDER_TIMEOUT_MS
        )

        try {
            val resolved = ResolveDeadline(timeoutMs = 600L).run {
                router.resolveBestCachedStream(listOf(candidate))
            }
            assertEquals("https://cdn.premiumize.example/interstellar.mkv", resolved.unrestrictedLink.downloadUrl)
            assertEquals("Premiumize", resolved.providerName)
            assertEquals(1, rd.resolveCalls.get())
            assertEquals(1, torBox.resolveCalls.get())
            assertEquals(1, allDebrid.resolveCalls.get())
            assertEquals(1, premiumize.resolveCalls.get())
        } finally {
            unblockHangingCalls.countDown()
        }
    }

    @Test
    fun cloudFallbackRunsUnderItsOwnBoundedBudgetAfterPrimaryDeadlineExpires() = runBlocking {
        val candidate = sampleCandidate()
        val cloudFallbackRan = AtomicBoolean(false)
        val expectedFallback = ResolvedStreamResult(
            rankedStream = candidate,
            unrestrictedLink = RdUnrestrictedLink(
                id = "cloud_99",
                filename = "Interstellar.2014.2160p.mkv",
                fileSize = 24_000_000_000L,
                downloadUrl = "https://cloud.example/interstellar.mkv"
            ),
            torrentId = "99"
        )

        val spentDeadline = ResolveDeadline(timeoutMs = 120L)
        val result = runPrimaryWithCloudFallback(
            cloudFallbackTimeoutMs = 500L,
            primary = {
                spentDeadline.run {
                    delay(5_000L) // Exhausts primary 120ms budget -> throws 408 DebridException
                    error("unreachable")
                }
            },
            cloudFallback = { primaryErr ->
                assertTrue("expected 408 timeout from spent primary budget", primaryErr is DebridException && primaryErr.httpCode == 408)
                assertEquals(0L, spentDeadline.remainingMs())
                delay(80L) // Needs real time AFTER primary budget is 0ms
                cloudFallbackRan.set(true)
                expectedFallback
            }
        )

        assertTrue(cloudFallbackRan.get())
        assertEquals("https://cloud.example/interstellar.mkv", result.unrestrictedLink.downloadUrl)
    }

    @Test
    fun hungCloudFallbackIsBoundedAndRethrowsOriginalPrimaryError() = runBlocking {
        val unblock = CountDownLatch(1)
        try {
            val startNs = System.nanoTime()
            try {
                runPrimaryWithCloudFallback<String>(
                    cloudFallbackTimeoutMs = 120L,
                    primary = { throw DebridException(404, false, "No cached stream") },
                    cloudFallback = {
                        unblock.await(3, TimeUnit.SECONDS)
                        "late"
                    }
                )
                fail("Expected primary DebridException to be rethrown when cloud fallback times out")
            } catch (e: DebridException) {
                assertEquals(404, e.httpCode)
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("cloud fallback exceeded bounded timeout: ${elapsedMs}ms", elapsedMs < 1_000L)
        } finally {
            unblock.countDown()
        }
    }

    @Test
    fun cancellationExceptionPropagatesImmediatelyWithoutRunningCloudFallback() = runBlocking {
        val fallbackCalled = AtomicBoolean(false)
        try {
            runPrimaryWithCloudFallback<String>(
                cloudFallbackTimeoutMs = CLOUD_FALLBACK_TIMEOUT_MS,
                primary = { throw CancellationException("viewer pressed Back") },
                cloudFallback = {
                    fallbackCalled.set(true)
                    "unexpected"
                }
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // Expected
        }
        assertTrue(!fallbackCalled.get())
    }

    @Test
    fun multiDebridRouterFailsOverAcrossCloudTorrentsDetailsUnrestrictAndOrderMagnet() = runBlocking {
        val downRd = FakeProvider(
            onTorrents = { throw DebridException(503, false, "RD outage") },
            onDetails = { Result.failure(DebridException(503, false, "RD outage")) },
            onUnrestrict = { Result.failure(DebridException(503, false, "RD outage")) },
            onOrder = { Result.failure(DebridException(503, false, "RD outage")) }
        )
        val tbTorrent = RdTorrent(
            id = "tb-77",
            filename = "Severance.S01E01.2160p.mkv",
            hash = "abcdef0123456789abcdef0123456789abcdef01",
            bytes = 4_200_000_000L,
            status = "downloaded",
            progress = 100.0,
            links = listOf("torbox:tb-77:1"),
            files = listOf(RdTorrentFile(id = 1, path = "Severance.S01E01.2160p.mkv", bytes = 4_200_000_000L, selected = true, linkIndex = 0))
        )
        val healthyTorBox = FakeProvider(
            onTorrents = { listOf(tbTorrent) },
            onDetails = { id ->
                if (id == "tb-77") Result.success(RdTorrentDetails("tb-77", tbTorrent.filename, "downloaded", 100, tbTorrent.files, tbTorrent.links))
                else Result.failure(DebridException(404, false, "not found"))
            },
            onUnrestrict = { link ->
                if (link == "torbox:tb-77:1") Result.success("https://cdn.torbox.example/severance-s01e01.mkv")
                else if (link.startsWith("https://")) Result.success(link) // Mirrors TorBoxClient raw HTTP passthrough
                else Result.failure(IllegalArgumentException("bad link"))
            },
            onOrder = { Result.success(tbTorrent) }
        )

        val router = MultiDebridRouter(
            entries = listOf(
                MultiDebridRouter.ProviderEntry("Real-Debrid", downRd) { true },
                MultiDebridRouter.ProviderEntry("TorBox", healthyTorBox) { true }
            ),
            providerTimeoutMs = 1_000L
        )

        val torrents = resolveWithDeadline(2_000L) { router.getTorrents(limit = 50) }
        assertEquals(1, torrents.size)
        assertEquals("tb-77", torrents.first().id)

        val details = router.getTorrentDetails("tb-77").getOrThrow()
        assertEquals(listOf("torbox:tb-77:1"), details.links)

        val unlocked = router.unrestrictDirectLink("torbox:tb-77:1").getOrThrow()
        assertEquals("https://cdn.torbox.example/severance-s01e01.mkv", unlocked)

        // Ensure TorBox's raw HTTP passthrough never swallows a locked Real-Debrid /d/ hoster URL on RD outage
        val lockedRdAttempt = router.unrestrictDirectLink("https://real-debrid.com/d/LOCKEDTOKEN123")
        assertTrue("locked RD hoster link must not pass through raw as playable URL", lockedRdAttempt.isFailure)

        val ordered = router.orderMagnet("magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01").getOrThrow()
        assertEquals("tb-77", ordered.id)

        // Verify policy budget scaling helpers
        assertEquals(INTERACTIVE_RESOLVE_TIMEOUT_MS, interactiveResolveTimeoutMs(1))
        assertEquals(INTERACTIVE_RESOLVE_TIMEOUT_MS, interactiveResolveTimeoutMs(3))
        assertEquals(16_000L, interactiveResolveTimeoutMs(4))
        assertEquals(MAX_MULTI_RESOLVE_TIMEOUT_MS, interactiveResolveTimeoutMs(5))
        assertTrue(computeProviderSliceMs(8_000L, 15_000L, 4) in 3_500L..4_000L)
    }
}
