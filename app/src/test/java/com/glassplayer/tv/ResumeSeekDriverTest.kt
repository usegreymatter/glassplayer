package com.glassplayer.tv

import androidx.media3.exoplayer.SeekParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fake player that models the Media3 rule: SeekParameters are honoured only for a seek issued after the
 * playing period is prepared; a start position or a seek before that is an exact initial position.
 */
internal class FakeMedia3Player(private val keyframeEveryMs: Long = 10_000L) : ResumeSeekPort {
    val calls = mutableListOf<String>()
    var prepared = false
    var position = 0L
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
        position = if (prepared && params == SeekParameters.PREVIOUS_SYNC) {
            positionMs - positionMs % keyframeEveryMs
        } else {
            positionMs // before prepared: exact, parameters ignored
        }
    }
}

class ResumeSeekDriverTest {
    private val scrub = SeekParameters(1_500_000L, 0L)
    private val duration = 7_200_000L
    private val resume = 754_500L // keyframe at/below: 750_000

    private fun driver(fake: FakeMedia3Player, resumeMs: Long, landed: MutableList<Pair<Long, Long>> = mutableListOf()) =
        ResumeSeekDriver(fake, resumeMs, scrub) { t, l -> landed += t to l }

    @Test
    fun resume_callOrder_isMediaItemNoStart_prepare_timeline_previousSync_seekOnce_thenScrub() {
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
                "setMediaItem(none)", "prepare",
                "setSeekParameters(PREVIOUS_SYNC)", "seekTo($resume)",
                "setSeekParameters(scrub)"
            ),
            fake.calls
        )
        assertEquals(1, fake.calls.count { it.startsWith("seekTo") })
        // (b) PREVIOUS_SYNC honoured: keyframe at/below the target
        assertEquals(750_000L, fake.position)
        assertEquals(listOf(resume to 750_000L), landed)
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
    fun noResume_noSeek_noPreviousSync_scrubAtReady() {
        val fake = FakeMedia3Player()
        val landed = mutableListOf<Pair<Long, Long>>()
        val d = driver(fake, 0L, landed)
        d.start()
        fake.prepared = true
        d.onTimeline(true)
        d.onReady({ fake.position }, { duration })
        assertEquals(listOf("setMediaItem(0)", "prepare", "setSeekParameters(scrub)"), fake.calls)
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
}
