package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {

    private val dead = "https://cdn.example/dead.mkv"

    // ── Recovery never outranks the viewer ──────────────────────────────────

    @Test
    fun recoveryWaitsForTheViewersActionAndStandsDownWhenItSucceeded() = runBlocking {
        var replaced = false
        var recovered = false
        val finish = CompletableDeferred<Unit>()
        coroutineScope {
            val viewer = launch { finish.await(); replaced = true }
            NetworkRecovery().schedule(this, viewer, stillFailing = { !replaced }) { recovered = true }
            yield()
            assertFalse(viewer.isCancelled)
            assertFalse(recovered)
            finish.complete(Unit)
        }
        assertTrue(replaced)
        assertFalse(recovered)
    }

    @Test
    fun recoveryRunsWhenTheViewersActionLeftTheDeadStreamPlaying() = runBlocking {
        var recovered = 0
        coroutineScope {
            val failedSwitch = launch { delay(10) }
            NetworkRecovery().schedule(this, failedSwitch, stillFailing = { true }) { recovered++ }
        }
        assertEquals(1, recovered)
    }

    @Test
    fun aNewViewerActionDropsThePendingRecovery() = runBlocking {
        var recovered = false
        coroutineScope {
            val recovery = NetworkRecovery()
            val viewer = launch { delay(10) }
            recovery.schedule(this, viewer, stillFailing = { true }) { recovered = true }
            recovery.cancel()
        }
        assertFalse(recovered)
    }

    @Test
    fun samePlaybackIsTheSameUrlAndAttempt() {
        val failed = MediaRequest(url = dead, title = "Movie")
        assertTrue(isSamePlayback(failed.copy(title = "Movie · enriched"), failed))
        assertFalse(isSamePlayback(failed.copy(url = "https://cdn.example/new.mkv"), failed))
        assertFalse(isSamePlayback(failed.copy(retryAttempt = 1), failed))
    }

    // ── A reconnect never replays the dead link ─────────────────────────────

    private fun candidate(hash: String, directUrl: String?) = RankedStream(
        stream = ScraperStream(title = "Movie.mkv", infoHash = hash, directUrl = directUrl, source = "addon"),
        score = 1
    )

    /** Like the debrid clients: an addon's direct link is returned as is, else the hash is resolved. */
    private fun resolveFirst(candidates: List<RankedStream>): ResolvedStreamResult {
        val first = candidates.first()
        val url = first.stream.directUrl ?: "https://debrid.example/${first.stream.infoHash}.mkv"
        return ResolvedStreamResult(first, RdUnrestrictedLink(id = "id", filename = "Movie.mkv", downloadUrl = url))
    }

    @Test
    fun aDeadDirectLinkIsRetriedThroughItsTorrentHash() = runBlocking {
        val result = resolveReplacement(listOf(candidate("aa", dead), candidate("bb", null)), dead) {
            resolveFirst(it)
        }
        assertEquals("https://debrid.example/aa.mkv", result.unrestrictedLink.downloadUrl)
    }

    @Test
    fun aDeadLinkWithoutAHashIsDroppedForTheNextCandidate() = runBlocking {
        val result = resolveReplacement(listOf(candidate("", dead), candidate("bb", null)), dead) {
            resolveFirst(it)
        }
        assertEquals("https://debrid.example/bb.mkv", result.unrestrictedLink.downloadUrl)
    }

    @Test
    fun nothingButTheDeadLinkIsAnErrorNotALoop() = runBlocking {
        var calls = 0
        val error = runCatching {
            resolveReplacement(listOf(candidate("", dead)), dead) { calls++; resolveFirst(it) }
        }.exceptionOrNull()
        assertTrue(error is DebridException)
        assertEquals(1, calls)
    }

    // ── One budget per request ──────────────────────────────────────────────

    @Test
    fun aStuckPrefetchUsesUpTheBudgetAndIsCancelled() = runBlocking {
        val prefetch = CompletableDeferred<String?>()
        val deadline = ResolveDeadline(timeoutMs = 100L)

        val error = runCatching { deadline.reuse(prefetch) }.exceptionOrNull()

        assertTrue(error is DebridException)
        assertTrue(prefetch.isCancelled)
        assertEquals(0L, deadline.remainingMs())
        assertTrue(runCatching { deadline.run { delay(50); "fresh" } }.exceptionOrNull() is DebridException)
    }

    @Test
    fun theStepsAfterAPrefetchGetOnlyWhatIsLeft() = runBlocking {
        var nowNs = 0L
        val deadline = ResolveDeadline(timeoutMs = 15_000L, nanoTime = { nowNs })
        nowNs = 9_000_000_000L
        assertEquals(6_000L, deadline.remainingMs())
        assertEquals("ready", deadline.reuse(CompletableDeferred<String?>("ready")))
    }

    @Test
    fun aFailedPrefetchFallsThroughToAFreshResolve() = runBlocking {
        val failed = CompletableDeferred<String?>().apply { completeExceptionally(IllegalStateException("x")) }
        val deadline = ResolveDeadline(timeoutMs = 1_000L)
        assertEquals(null, deadline.reuse(failed))
        assertEquals("fresh", deadline.run { "fresh" })
    }
}
