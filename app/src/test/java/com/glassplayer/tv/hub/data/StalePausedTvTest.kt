package com.glassplayer.tv.hub.data

import com.glassplayer.tv.ScrobbleAction
import com.glassplayer.tv.ScrobbleSender
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A TV left paused must not overwrite the place he reached on the phone, on Trakt or on the TV itself. */
class StalePausedTvTest {

    private val film = 6_000_000L
    private val sender = ScrobbleSender()
    private val posted = mutableListOf<String>()
    private var online = true

    private fun send(action: ScrobbleAction, positionMs: Long): Boolean = runBlocking {
        sender.send(action, positionMs, film) {
            posted += "${action.wire} ${positionMs / 1000}"
            online
        }
    }

    private fun entry(positionMs: Long, at: Long, durationMs: Long = film, percentOnly: Boolean? = false) = WatchProgressEntry(
        tmdbId = 1, mediaType = "movie", title = "t", positionMs = positionMs, durationMs = durationMs,
        updatedAtMs = at, percentOnly = percentOnly
    )

    private fun body(name: String): String {
        val rel = "java/com/glassplayer/tv/hub/ui/HubViewModelPlayback.kt"
        return listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.isFile }.readText()
            .substringAfter("fun HubViewModel.$name(").substringBefore("\n}\n")
    }

    @Test fun closingALongPausedTitleSendsNothing() {
        send(ScrobbleAction.START, 0L)
        send(ScrobbleAction.PAUSE, 2_400_000L)
        assertTrue("nothing left to send is a success", send(ScrobbleAction.STOP, 2_400_300L))
        assertEquals(listOf("start 0", "pause 2400"), posted)
    }

    @Test fun watchingOnAfterAPauseIsSent() {
        send(ScrobbleAction.START, 0L)
        send(ScrobbleAction.PAUSE, 2_400_000L)
        send(ScrobbleAction.START, 2_400_000L)
        send(ScrobbleAction.STOP, 2_400_500L)
        assertEquals(listOf("start 0", "pause 2400", "start 2400", "stop 2400"), posted)
    }

    @Test fun aFinishedTitlePausedInTheCreditsStillCounts() {
        send(ScrobbleAction.START, 0L)
        send(ScrobbleAction.PAUSE, 5_700_000L)
        send(ScrobbleAction.STOP, 5_700_000L)
        assertEquals(listOf("start 0", "pause 5700", "stop 5700"), posted)
    }

    @Test fun aPauseThatNeverArrivedIsSentOnExit() {
        send(ScrobbleAction.START, 0L)
        online = false
        assertFalse(send(ScrobbleAction.PAUSE, 2_400_000L))
        online = true
        assertTrue(send(ScrobbleAction.STOP, 2_400_000L))
        assertEquals(listOf("start 0", "pause 2400", "stop 2400"), posted)
    }

    @Test fun savingTheSamePlaceKeepsItsOldTimeSoThePhoneWins() {
        val pausedOnTv = entry(2_400_000L, at = 1_000L)
        val onExit = keepTimeIfUnmoved(pausedOnTv, entry(2_400_300L, at = 9_000L))
        assertEquals(1_000L, onExit.updatedAtMs)
        assertEquals(2_400_300L, onExit.positionMs)
        val fromPhone = entry(70_000L, at = 5_000L, durationMs = TRAKT_PERCENT_ONLY_DURATION_MS, percentOnly = true)
        assertTrue(shouldAcceptTraktEntry(onExit, fromPhone))
    }

    @Test fun realWatchingAlwaysGetsTheNewTime() {
        val stored = entry(2_400_000L, at = 1_000L)
        assertEquals("nothing stored", 9_000L, keepTimeIfUnmoved(null, entry(2_400_000L, at = 9_000L)).updatedAtMs)
        assertEquals("forward", 9_000L, keepTimeIfUnmoved(stored, entry(2_402_000L, at = 9_000L)).updatedAtMs)
        assertEquals("back", 9_000L, keepTimeIfUnmoved(stored, entry(60_000L, at = 9_000L)).updatedAtMs)
        assertEquals("another cut", 9_000L, keepTimeIfUnmoved(stored, entry(2_400_000L, 9_000L, film + 60_000L)).updatedAtMs)
        val percent = entry(2_400_000L, at = 1_000L, percentOnly = true)
        assertEquals("stored from Trakt", 9_000L, keepTimeIfUnmoved(percent, entry(2_400_000L, at = 9_000L)).updatedAtMs)
        val done = entry(film, at = 1_000L)
        assertEquals("finished again", 9_000L, keepTimeIfUnmoved(done, entry(film, at = 9_000L)).updatedAtMs)
    }

    @Test fun thePlayerUsesBothRules() {
        val save = body("recordPlaybackProgress")
        assertTrue(save, "keepTimeIfUnmoved(stored, entry)" in save)
        val scrobble = body("scrobbleLifecycle")
        assertTrue(scrobble, "scrobbleSender.send(action, pos, dur)" in scrobble)
    }
}
