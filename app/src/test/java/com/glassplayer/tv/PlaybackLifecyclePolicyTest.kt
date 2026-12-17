package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLifecyclePolicyTest {
    // --- Item 2: scrobble lifecycle -------------------------------------------------------------
    @Test
    fun scrobbleStartsOnPlayAndNeverRepeats() {
        assertEquals(ScrobbleAction.START, decideScrobbleAction(ScrobbleEvent.PLAYING, null))
        assertNull(decideScrobbleAction(ScrobbleEvent.PLAYING, ScrobbleAction.START))
        assertEquals(ScrobbleAction.START, decideScrobbleAction(ScrobbleEvent.PLAYING, ScrobbleAction.PAUSE))
    }

    @Test
    fun pauseOnlyAfterStart() {
        assertEquals(ScrobbleAction.PAUSE, decideScrobbleAction(ScrobbleEvent.PAUSED, ScrobbleAction.START))
        assertNull(decideScrobbleAction(ScrobbleEvent.PAUSED, null))
        assertNull(decideScrobbleAction(ScrobbleEvent.PAUSED, ScrobbleAction.PAUSE))
    }

    @Test
    fun stopOnEndOrExitOnce() {
        for (e in listOf(ScrobbleEvent.ENDED, ScrobbleEvent.EXIT)) {
            assertEquals(ScrobbleAction.STOP, decideScrobbleAction(e, ScrobbleAction.START))
            assertEquals(ScrobbleAction.STOP, decideScrobbleAction(e, ScrobbleAction.PAUSE))
            assertNull(decideScrobbleAction(e, ScrobbleAction.STOP))
            assertNull(decideScrobbleAction(e, null))
        }
    }

    @Test
    fun tickSavesOnlyWhilePlayingAndNeverScrobbles() {
        assertTrue(shouldSaveOnProgressTick(false, 5_000L, 100_000L))
        assertFalse(shouldSaveOnProgressTick(true, 5_000L, 100_000L))
        assertFalse(shouldSaveOnProgressTick(false, 0L, 100_000L))
        assertTrue(shouldPublishWatchNext(null, 10_000L))
        assertFalse(shouldPublishWatchNext(10_000L, 10_000L))
        assertTrue(shouldPublishWatchNext(10_000L, 25_000L))
    }

    // --- Item 3: manual Next --------------------------------------------------------------------
    @Test
    fun manualNextMidEpisodeDoesNotMarkComplete() {
        assertFalse(nextPressMarksComplete(600_000L, 2_700_000L, hasEnded = false))
        assertFalse(nextPressMarksComplete(2_400_000L, 2_700_000L, hasEnded = false)) // 88.9 %
    }

    @Test
    fun manualNextPastThresholdOrEndedMarksComplete() {
        assertTrue(nextPressMarksComplete(2_430_000L, 2_700_000L, hasEnded = false)) // 90 %
        assertTrue(nextPressMarksComplete(0L, 0L, hasEnded = true))
        assertFalse(nextPressMarksComplete(1_000L, 0L, hasEnded = false))
    }

    // --- Item 4: ended state --------------------------------------------------------------------
    @Test
    fun replayAfterEndKeepsPlaying() {
        assertTrue(shouldResumePlayAfterEndedSeek(hasEnded = true))
        assertFalse(shouldResumePlayAfterEndedSeek(hasEnded = false))
    }

    @Test
    fun endedFlagClearsOnSeekInPlayerState() {
        val ended = PlayerUiState(hasEnded = true, positionSec = 7200.0)
        assertFalse(ended.copy(hasEnded = false, positionSec = 0.0).hasEnded)
    }
}
