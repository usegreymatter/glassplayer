package com.glassplayer.tv

import androidx.media3.exoplayer.SeekParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fake player. LIMITS: it models the CALL ORDER and the Media3 seek rule (SeekParameters are honoured only for a
 * seek issued after the playing period is prepared; a start position or a pre-prepare seek is exact), plus a
 * playWhenReady write log. It does not model real rendering, buffering or decoders.
 * [audibleAtZero] is the fake's stand-in for "a frame/audio could be produced at 0": playWhenReady=true was
 * written while a resume was expected and no seekTo had been issued yet.
 */
internal class FakeMedia3Player(
    private val keyframeEveryMs: Long = 10_000L,
    private val resumeExpected: Boolean = true
) : ResumeSeekPort {
    val calls = mutableListOf<String>()
    var prepared = false
    var position = 0L
    var playWhenReady = false
        private set
    var audibleAtZero = false
        private set
    private var seekIssued = false
    private var params = SeekParameters.EXACT

    override fun setMediaItem(startPositionMs: Long?) {
        calls += "setMediaItem(${startPositionMs ?: "none"})"
        position = startPositionMs ?: 0L // exact initial position
    }

    override fun prepare() {
        calls += "prepare"
    }

    override fun setSeekParameters(params: SeekParameters) {
        calls += when (params) {
            SeekParameters.PREVIOUS_SYNC -> "setSeekParameters(PREVIOUS_SYNC)"
            SeekParameters.EXACT -> "setSeekParameters(EXACT)"
            else -> "setSeekParameters(scrub)"
        }
        this.params = params
    }

    override fun seekTo(positionMs: Long) {
        calls += "seekTo($positionMs)"
        seekIssued = true
        position = if (prepared && params == SeekParameters.PREVIOUS_SYNC) {
            positionMs - positionMs % keyframeEveryMs
        } else {
            positionMs // before prepared: exact, parameters ignored
        }
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        calls += "setPlayWhenReady($playWhenReady)"
        this.playWhenReady = playWhenReady
        if (playWhenReady && resumeExpected && !seekIssued) audibleAtZero = true
    }
}

/** The pre-fix behaviour: the caller's intent goes straight to the player at start (before the deferred seek). */
private class NaiveDriver(private val port: ResumeSeekPort, private val intent: Boolean) {
    fun start() {
        port.setPlayWhenReady(intent)
        port.setMediaItem(null)
        port.prepare()
    }
}

class ResumeSeekDriverTest {
    private val scrub = SeekParameters(1_500_000L, 0L)
    private val duration = 7_200_000L
    private val resume = 754_500L // keyframe at/below: 750_000

    private fun driver(
        fake: FakeMedia3Player,
        resumeMs: Long,
        landed: MutableList<Pair<Long, Long>> = mutableListOf(),
        playWhenReady: Boolean = true
    ) = ResumeSeekDriver(fake, resumeMs, scrub, playWhenReady) { t, l -> landed += t to l }

    @Test
    fun resume_callOrder_isHold_mediaItemNoStart_prepare_timeline_previousSync_seekOnce_restore_thenScrub() {
        val fake = FakeMedia3Player()
        val landed = mutableListOf<Pair<Long, Long>>()
        val d = driver(fake, resume, landed)
        d.start()
        d.onTimeline(false) // placeholder timeline: nothing yet
        fake.prepared = true
        d.onTimeline(true)
        d.onTimeline(true) // duplicate timeline events must not re-seek
        d.onReady({ fake.position }, { duration })
        d.onReady({ fake.position }, { duration }) // only the first READY counts

        assertEquals(
            listOf(
                "setPlayWhenReady(false)", "setMediaItem(none)", "prepare",
                "setSeekParameters(PREVIOUS_SYNC)", "seekTo($resume)", "setPlayWhenReady(true)",
                "setSeekParameters(scrub)"
            ),
            fake.calls
        )
        assertEquals(1, fake.calls.count { it.startsWith("seekTo") })
        // (b) PREVIOUS_SYNC honoured: keyframe at/below the target
        assertEquals(750_000L, fake.position)
        assertEquals(listOf(resume to 750_000L), landed)
        assertFalse(fake.audibleAtZero)
    }

    @Test
    fun oldOrder_seekBeforePrepare_landsExactlyOnTarget() {
        val fake = FakeMedia3Player()
        fake.setMediaItem(null)
        fake.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
        fake.seekTo(resume)
        fake.prepare()
        fake.prepared = true
        assertEquals(resume, fake.position) // SeekParameters ignored: the bug the driver fixes
        assertTrue(fake.position != 750_000L)
    }

    @Test
    fun noTimelineHook_firstReadyDoesTheSeekOnce() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        fake.prepared = true
        d.onReady({ fake.position }, { duration })
        assertEquals(1, fake.calls.count { it.startsWith("seekTo") })
        assertEquals(750_000L, fake.position)
        assertEquals("setSeekParameters(scrub)", fake.calls.last())
    }

    @Test
    fun noResume_noSeek_noPreviousSync_noHold_scrubAtReady() {
        val fake = FakeMedia3Player(resumeExpected = false)
        val landed = mutableListOf<Pair<Long, Long>>()
        val d = driver(fake, 0L, landed)
        d.start()
        fake.prepared = true
        d.onTimeline(true)
        d.onReady({ fake.position }, { duration })
        // resume=0: the intent is applied immediately, with no hold and no restore
        assertEquals(listOf("setPlayWhenReady(true)", "setMediaItem(0)", "prepare", "setSeekParameters(scrub)"), fake.calls)
        assertTrue(landed.isEmpty())
    }

    @Test
    fun readyToleranceSwitch_comesAfterTheResumeSeek() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        fake.prepared = true
        d.onTimeline(true)
        d.onReady({ fake.position }, { duration })
        assertTrue(fake.calls.indexOf("setSeekParameters(scrub)") > fake.calls.indexOf("seekTo($resume)"))
        assertEquals("setSeekParameters(scrub)", fake.calls.last())
    }

    @Test
    fun safetyNet_onlyFiresWhenStillNearZeroAfterTheSeek() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        fake.prepared = true
        d.onTimeline(true)
        d.onReady({ 1_000L }, { duration }) // stream ignored the seek
        assertEquals(2, fake.calls.count { it == "seekTo($resume)" })
        assertEquals("setSeekParameters(scrub)", fake.calls.last())
    }

    // ---- MAJOR 1: reported position while the deferred seek is pending ----

    @Test
    fun effectivePosition_isResumeWhilePending_playerPosAfterSeek() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        assertTrue(d.pending)
        // handoff()/getPositionMs()/ticker/initial state read the player (=0) before the timeline: must get resume
        assertEquals(0L, fake.position)
        assertEquals(resume, d.effectivePositionMs(fake.position))
        fake.prepared = true
        d.onTimeline(true)
        assertFalse(d.pending)
        assertEquals(750_000L, d.effectivePositionMs(fake.position))
    }

    @Test
    fun effectivePosition_noResume_isAlwaysPlayerPosition() {
        val fake = FakeMedia3Player(resumeExpected = false)
        val d = driver(fake, 0L)
        d.start()
        assertFalse(d.pending)
        assertEquals(0L, d.effectivePositionMs(0L))
        assertEquals(42_000L, d.effectivePositionMs(42_000L))
    }

    @Test
    fun effectivePosition_afterCancel_isPlayerPosition() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        d.cancelPending()
        assertEquals(5_000L, d.effectivePositionMs(5_000L))
    }

    // ---- MAJOR 2: nothing rendered/heard at 0 ----

    @Test
    fun beforeModel_naiveDriverIsFlaggedAudibleAtZero_fixedDriverIsNot() {
        val naive = FakeMedia3Player()
        NaiveDriver(naive, intent = true).start()
        assertTrue("the fake must detect the old behaviour", naive.audibleAtZero)

        val fixed = FakeMedia3Player()
        val d = driver(fixed, resume)
        d.start()
        fixed.prepared = true
        assertFalse(fixed.audibleAtZero)
        assertFalse(fixed.playWhenReady) // held until the seek
        d.onTimeline(true)
        assertTrue(fixed.playWhenReady)
        assertFalse(fixed.audibleAtZero)
    }

    @Test
    fun hold_isFalseFromBeforePrepareUntilAfterSeekTo_thenRestoredToIntent() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        val c = fake.calls
        assertTrue(c.indexOf("setPlayWhenReady(false)") < c.indexOf("prepare"))
        assertFalse(fake.playWhenReady)
        fake.prepared = true
        d.onTimeline(true)
        assertTrue(c.indexOf("seekTo($resume)") < c.lastIndexOf("setPlayWhenReady(true)"))
        assertEquals(0, c.count { it == "setPlayWhenReady(true)" && c.indexOf(it) < c.indexOf("seekTo($resume)") })
        assertTrue(fake.playWhenReady)
    }

    @Test
    fun userPausesWhilePending_staysPausedAfterSeek() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        d.setIntent(false)
        assertFalse(d.intent)
        fake.prepared = true
        d.onTimeline(true)
        assertFalse(fake.playWhenReady)
        assertEquals("setPlayWhenReady(false)", fake.calls[fake.calls.indexOf("seekTo($resume)") + 1])
    }

    @Test
    fun setIntentTrueWhilePending_doesNotReachThePortUntilTheSeek() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume, playWhenReady = false)
        d.start()
        val before = fake.calls.size
        d.setIntent(true)
        assertEquals(before, fake.calls.size) // nothing written
        assertFalse(fake.playWhenReady)
        fake.prepared = true
        d.onTimeline(true)
        assertTrue(fake.playWhenReady)
        assertFalse(fake.audibleAtZero)
        assertTrue(d.intent)
    }

    @Test
    fun pausedHandoffIntent_isHeldFalseAndRestoredFalse() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume, playWhenReady = false)
        d.start()
        fake.prepared = true
        d.onTimeline(true)
        assertFalse(fake.playWhenReady)
        assertFalse(d.intent)
    }

    @Test
    fun cancelPending_restoresIntent_withoutAResumeSeek() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        d.cancelPending()
        assertFalse(d.pending)
        assertTrue(fake.playWhenReady)
        fake.prepared = true
        d.onTimeline(true)
        d.onReady({ fake.position }, { duration })
        assertEquals(0, fake.calls.count { it.startsWith("seekTo") }) // the user's seek replaces it
        assertEquals("setSeekParameters(scrub)", fake.calls.last())
    }

    @Test
    fun cancelPending_withPausedIntent_keepsPlayerPaused() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        d.setIntent(false)
        d.cancelPending()
        assertFalse(fake.playWhenReady)
    }

    @Test
    fun setIntent_afterSeek_writesThrough() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        fake.prepared = true
        d.onTimeline(true)
        d.setIntent(false)
        assertFalse(fake.playWhenReady)
        d.setIntent(true)
        assertTrue(fake.playWhenReady)
    }

    @Test
    fun playerReportedPlayWhenReady_isIgnoredWhilePending_recordedAfter() {
        val fake = FakeMedia3Player()
        val d = driver(fake, resume)
        d.start()
        d.onPlayerPlayWhenReady(false) // our own hold echoing back
        assertTrue(d.intent)
        fake.prepared = true
        d.onTimeline(true)
        d.onPlayerPlayWhenReady(false) // e.g. audio focus loss
        assertFalse(d.intent)
    }
}
