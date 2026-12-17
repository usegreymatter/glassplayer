package com.glassplayer.tv

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class P1FixRoundTest {

    // M1
    @Test
    fun replacementWithLivePosition_dropsResumeFraction() {
        assertNull(resumeFractionForReplacement(0.4f, 95_000L))
        assertEquals(0.4f, resumeFractionForReplacement(0.4f, 0L))
        assertNull(resumeFractionForReplacement(null, 0L))
    }

    // M2
    @Test
    fun exitAndEnd_neverFallBackToSavedOrZeroPosition() {
        assertNull(scrobblePositionFor(ScrobbleEvent.EXIT, 0L, 0L, 500L, 1_000L))
        assertNull(scrobblePositionFor(ScrobbleEvent.EXIT, 0L, 600_000L, 500L, 1_000L))
        assertNull(scrobblePositionFor(ScrobbleEvent.ENDED, 10L, 0L, 500L, 1_000L))
        assertEquals(540_000L to 600_000L, scrobblePositionFor(ScrobbleEvent.EXIT, 540_000L, 600_000L, 1L, 2L))
    }

    @Test
    fun startAndPause_mayUseSavedEntryButNotNothing() {
        assertEquals(500L to 1_000L, scrobblePositionFor(ScrobbleEvent.PLAYING, 0L, 0L, 500L, 1_000L))
        assertNull(scrobblePositionFor(ScrobbleEvent.PAUSED, 0L, 0L, null, null))
        assertNull(scrobblePositionFor(ScrobbleEvent.PAUSED, 0L, 0L, 5L, 0L))
    }

    // M3
    @Test
    fun serialQueue_runsTasksInSubmissionOrderEvenWhenEarlierIsSlower() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = SerialTaskQueue(scope, Dispatchers.Default)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val done = CompletableDeferred<Unit>()
        queue.submit { delay(80); order.add("start") }
        queue.submit { throw IllegalStateException("boom") }
        queue.submit { order.add("pause") }
        queue.submit { order.add("stop"); done.complete(Unit) }
        done.await()
        assertEquals(listOf("start", "pause", "stop"), order.toList())
        scope.cancel()
    }

    // M4
    private val staged = StagedNextProgress(
        tmdbId = 7, season = 1, episode = 3, nextSeason = 1, nextEpisode = 4,
        positionMs = 100L, durationMs = 1_000L, markComplete = true, stagedAtMs = 1_000L
    )

    @Test
    fun stagedNext_commitsOnlyForExactNextEpisodeWithinTtl() {
        assertTrue(shouldCommitStagedNext(staged, 7, 1, 4, 2_000L))
        assertFalse(shouldCommitStagedNext(staged, 7, 1, 5, 2_000L))
        assertFalse(shouldCommitStagedNext(staged, 8, 1, 4, 2_000L))
        assertFalse(shouldCommitStagedNext(staged, 7, 1, 4, 1_000L + STAGED_NEXT_TTL_MS + 1))
        assertFalse(shouldCommitStagedNext(null, 7, 1, 4, 2_000L))
    }

    // M5 relies on the same predicate recordPlaybackProgress uses
    @Test
    fun placeholderClip_isRejectedForScrobbleDurations() {
        assertTrue(isSuspectedDebridPlaceholderClip(true, 120, 10.0, 1280))
        assertFalse(isSuspectedDebridPlaceholderClip(true, 120, 7_200.0, 1280))
    }
}
