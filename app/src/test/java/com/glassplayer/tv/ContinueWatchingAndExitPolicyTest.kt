package com.glassplayer.tv

import com.glassplayer.tv.hub.data.ContinueWatchingPolicy
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.data.publishContinueWatchingRemoval
import com.glassplayer.tv.hub.data.removeFromContinueWatchingEverywhere
import com.glassplayer.tv.hub.data.shouldWriteProgress
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingAndExitPolicyTest {
    private val sec = 1_000L
    private val min = 60_000L

    @Test fun qualifiesOnlyFromThreeMinutesAndTwoPercent() {
        assertFalse(ContinueWatchingPolicy.qualifies(2 * min + 59 * sec, 100 * min))
        assertFalse(ContinueWatchingPolicy.qualifies(3 * min, 3 * min * 1000 / 19)) // 3:00 is 1.9 %
        assertTrue(ContinueWatchingPolicy.qualifies(3 * min, 150 * min)) // 3:00 is exactly 2 %
    }

    @Test fun unknownDurationNeedsOnlyThreeMinutes() {
        assertTrue(ContinueWatchingPolicy.qualifies(3 * min, 0L))
        assertFalse(ContinueWatchingPolicy.qualifies(3 * min - 1, 0L))
    }

    @Test fun aNewTitleIsNotSavedBelowTheThresholdButCompletionIs() {
        assertFalse(shouldWriteProgress(null, 2 * min, 100 * min, 2 * min, ended = false))
        assertTrue(shouldWriteProgress(null, 3 * min, 100 * min, 3 * min, ended = false))
        // A 3 minute short at 2:55: under the floor, but complete
        assertTrue(shouldWriteProgress(null, 2 * min + 55 * sec, 3 * min, 0L, ended = false, expectedRuntimeMin = 3))
    }

    @Test fun scrobblePauseAndStopAreSuppressedBelowTheThreshold() {
        for (action in listOf(ScrobbleAction.PAUSE, ScrobbleAction.STOP)) {
            assertFalse(shouldSendScrobble(action, 2 * min + 59 * sec, 100 * min))
            assertTrue(shouldSendScrobble(action, 3 * min, 100 * min))
        }
        assertTrue(shouldSendScrobble(ScrobbleAction.START, 1 * sec, 100 * min))
        // A stop that marks a short item watched creates no paused progress
        assertTrue(shouldSendScrobble(ScrobbleAction.STOP, 2 * min, 2 * min))
        assertFalse(shouldSendScrobble(ScrobbleAction.PAUSE, 2 * min, 2 * min))
    }

    private fun withStore(block: (WatchProgressStore) -> Unit) {
        val dir = Files.createTempDirectory("cw-remove").toFile()
        try {
            val store = WatchProgressStore(File(dir, "hub_watch_progress.json"))
            store.setActiveProfileId("A")
            store.upsertProgress(
                WatchProgressEntry(tmdbId = 7, mediaType = "movie", title = "M", positionMs = 10 * min, durationMs = 100 * min)
            )
            block(store)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun removalDropsTheLocalEntryAndCallsTheTraktDelete() = withStore { store ->
        var deletes = 0
        assertTrue(
            removeFromContinueWatchingEverywhere(store, 7, "movie", "A", false, { runBlocking { it() } }) { deletes++ }
        )
        assertTrue(store.getContinueWatching().isEmpty())
        assertEquals(1, deletes)
    }

    @Test fun aFailingTraktDeleteStillRemovesLocally() = withStore { store ->
        removeFromContinueWatchingEverywhere(store, 7, "movie", "A", false, { runBlocking { it() } }) {
            throw java.io.IOException("offline")
        }
        assertTrue(store.getContinueWatching().isEmpty())
    }

    @Test fun removalForAnotherProfileDoesNothing() = withStore { store ->
        var deletes = 0
        assertFalse(
            removeFromContinueWatchingEverywhere(store, 7, "movie", "B", false, { runBlocking { it() } }) { deletes++ }
        )
        assertEquals(1, store.getContinueWatching().size)
        assertEquals(0, deletes)
    }

    @Test fun aKidsRemovalStaysLocalAndNeverCallsTrakt() = withStore { store ->
        var submitted = 0
        var deletes = 0
        assertTrue(
            removeFromContinueWatchingEverywhere(store, 7, "movie", "A", true, { submitted++; runBlocking { it() } }) {
                deletes++
            }
        )
        assertTrue(store.getContinueWatching().isEmpty())
        assertEquals(0, submitted)
        assertEquals(0, deletes)
    }

    /** Profile B has the same title in its own Continue Watching; A is active again on return. */
    private fun seedProfileB(store: WatchProgressStore) {
        store.setActiveProfileId("B")
        store.upsertProgress(
            WatchProgressEntry(tmdbId = 7, mediaType = "movie", title = "B", positionMs = 10 * min, durationMs = 100 * min)
        )
        store.setActiveProfileId("A")
    }

    @Test fun aSwitchBeforeTheRemovalPublishesNothing() = withStore { store ->
        seedProfileB(store)
        store.setActiveProfileId("B")
        var loads = 0
        var publishes = 0
        runBlocking {
            publishContinueWatchingRemoval(
                remove = { removeFromContinueWatchingEverywhere(store, 7, "movie", "A", false, { }) { } },
                load = { loads++ },
                publishOn = EmptyCoroutineContext,
                stillCurrent = { true }
            ) { publishes++ }
        }
        assertEquals(0, loads)
        assertEquals(0, publishes)
        assertEquals(listOf("B"), store.getContinueWatching().map { it.title })
    }

    @Test fun aSwitchMidRemovalLeavesTheNewProfilesRowAlone() = withStore { store ->
        seedProfileB(store)
        var generation = 0
        var screen = store.getContinueWatching()
        runBlocking {
            publishContinueWatchingRemoval(
                remove = { removeFromContinueWatchingEverywhere(store, 7, "movie", "A", false, { }) { } },
                load = {
                    val stale = store.getContinueWatching()
                    store.setActiveProfileId("B")
                    generation++
                    screen = store.getContinueWatching() // what the switch puts on screen
                    stale
                },
                publishOn = EmptyCoroutineContext,
                stillCurrent = { generation == 0 }
            ) { screen = it }
        }
        assertEquals(listOf("B"), screen.map { it.title })
        assertEquals(listOf("B"), store.getContinueWatching().map { it.title })
    }

    @Test fun theViewModelRemovesThroughTheGuardedPathWithTheKidsFlag() {
        val relative = "src/main/java/com/glassplayer/tv/hub/ui/HubViewModel.kt"
        val body = listOf(File(relative), File("app/$relative")).first { it.exists() }.readText()
            .substringAfter("fun removeContinueWatching(").substringBefore("\n    }\n")
        val beforeLaunch = body.substringBefore("scope.launch")
        assertTrue(beforeLaunch.contains("val isKids = _activeProfile.value.isKids"))
        assertTrue(body.contains("publishContinueWatchingRemoval("))
        assertTrue(body.contains("profileId, isKids,"))
        assertTrue(body.contains("stillCurrent = { profileGeneration.get() == gen }"))
    }

    @Test fun backExitsAtOnceWhilePaused() {
        assertTrue(backExitsNow(isPaused = true, armedAtMs = null, nowMs = 10_000L))
    }

    @Test fun whilePlayingBackArmsThenExitsWithinTheWindow() {
        assertEquals(3_500L, EXIT_CONFIRM_WINDOW_MS)
        assertFalse(backExitsNow(isPaused = false, armedAtMs = null, nowMs = 10_000L))
        assertTrue(backExitsNow(isPaused = false, armedAtMs = 10_000L, nowMs = 13_500L))
        assertFalse(backExitsNow(isPaused = false, armedAtMs = 10_000L, nowMs = 13_501L))
    }
}
