package com.glassplayer.tv

import androidx.media3.exoplayer.SeekParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T7 item 3: T5 review4 MINORs (cancel ordering, release must not un-hold, unknown-duration streams, paused intent). */
class ResumeSeekDriverT7Test {
    private val scrub = SeekParameters(1_500_000L, 0L)
    private val resume = 754_500L
    private val timeUnset = Long.MIN_VALUE + 1 // what ExoPlayer.getDuration() reports for C.TIME_UNSET

    private fun driver(fake: FakeMedia3Player, playWhenReady: Boolean = true) =
        ResumeSeekDriver(fake, resume, scrub, playWhenReady)

    @Test
    fun userSeekWhilePending_playerSeeksBeforeTheHoldIsReleased_notAudibleAtZero() {
        // Fixed order (Media3Engine.seekAbsolute): player.seekTo(user) THEN cancelPending()
        val fixed = FakeMedia3Player()
        val d = driver(fixed)
        d.start()
        fixed.seekTo(30_000L)
        d.cancelPending()
        assertFalse(fixed.audibleAtZero)
        assertTrue(fixed.calls.indexOf("seekTo(30000)") < fixed.calls.lastIndexOf("setPlayWhenReady(true)"))

        // Old order (cancelPending first) un-held the player while it still sat at 0
        val old = FakeMedia3Player()
        val od = driver(old)
        od.start()
        od.cancelPending()
        old.seekTo(30_000L)
        assertTrue("the fake must flag the old order", old.audibleAtZero)
    }

    @Test
    fun cancelPending_onRelease_doesNotRestorePlayWhenReady() {
        val fake = FakeMedia3Player()
        val d = driver(fake)
        d.start()
        val before = fake.calls.size
        d.cancelPending(restoreIntent = false)
        assertFalse(d.pending)
        assertEquals(before, fake.calls.size)
        assertFalse(fake.playWhenReady) // still held: a released engine never starts playing
    }

    @Test
    fun cancelPending_default_stillRestoresIntent() {
        val fake = FakeMedia3Player()
        val d = driver(fake)
        d.start()
        d.cancelPending()
        assertTrue(fake.playWhenReady)
    }

    @Test
    fun isTimelinePrepared_unknownDurationRealTimeline_isPrepared() {
        assertFalse(isTimelinePrepared(isEmpty = true, isPlaceholder = false))
        assertFalse(isTimelinePrepared(isEmpty = false, isPlaceholder = true))
        assertTrue(isTimelinePrepared(isEmpty = false, isPlaceholder = false)) // live / unknown-length: duration is TIME_UNSET
    }

    @Test
    fun unknownDuration_realTimeline_seeksOnTimeline_notOnlyAtReady() {
        val fake = FakeMedia3Player()
        val d = driver(fake)
        d.start()
        fake.prepared = true
        d.onTimeline(isTimelinePrepared(isEmpty = false, isPlaceholder = false))
        assertEquals(1, fake.calls.count { it.startsWith("seekTo") })
        assertTrue(fake.playWhenReady)
    }

    @Test
    fun unknownDuration_atReady_stillIssuesTheDeferredSeek_andSafetyNetWorks() {
        val fake = FakeMedia3Player()
        val d = driver(fake)
        d.start()
        fake.prepared = true
        d.onReady({ 1_000L }, { timeUnset }) // no timeline hook fired, duration unknown, stream stuck near 0
        assertEquals(2, fake.calls.count { it == "seekTo($resume)" })
        assertEquals("setSeekParameters(scrub)", fake.calls.last())
    }

    @Test
    fun pausedWhilePending_intentIsFalse_forTheUiState() {
        val fake = FakeMedia3Player()
        val d = driver(fake)
        d.start()
        d.setIntent(!d.intent) // togglePlayPause()
        assertFalse(d.intent) // Media3Engine.syncPausedFromIntent() publishes isPaused = !intent
        assertFalse(fake.playWhenReady)
    }
}
