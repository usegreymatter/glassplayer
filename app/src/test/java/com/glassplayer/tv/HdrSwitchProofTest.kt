package com.glassplayer.tv

import com.glassplayer.tv.ContentHdrEvidence.PQ_HDR10PLUS_PRESENT
import com.glassplayer.tv.ContentHdrEvidence.PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE
import com.glassplayer.tv.FrameRatePolicy.ALWAYS
import com.glassplayer.tv.FrameRatePolicy.SEAMLESS_ONLY
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.TvProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v8.9.11: proven-display unlock of ALWAYS for PQ on an HDR10+ display, its learning tracker, owner tri-state and HUD. */
class HdrSwitchProofTest {

    private val movie = 150L * 60_000L
    private val display = TvProfile.UNKNOWN.copy(
        known = true,
        hdrTypes = setOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS),
        refreshRatesHz = listOf(23.976f, 24f, 60f)
    )

    private fun decide(
        ev: ContentHdrEvidence,
        proven: Boolean,
        tag: ContentHdrTag = ContentHdrTag.UNKNOWN,
        override: TitleFrameRateOverride = TitleFrameRateOverride.AUTO
    ) = frameRateDecision(FrameRateContent(23.976f, ev, movie, tag), display, MatchFrameRateMode.MOVIES, override, proven)

    // ---- policy -------------------------------------------------------------------------------------------

    @Test
    fun pqOnHdr10PlusDisplayIsSteadyUnprovenAndAlwaysProven() {
        assertEquals(SEAMLESS_ONLY, decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, proven = false).policy)
        val d = decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, proven = true)
        assertEquals(ALWAYS, d.policy)
        assertTrue(d.provenUnlock)
        assertFalse(d.manual)
    }

    @Test
    fun provenNeverLiftsHdr10PlusTagPresentEvidenceDvOrUnknown() {
        assertEquals(SEAMLESS_ONLY, decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, proven = true, tag = ContentHdrTag.HDR10_PLUS).policy)
        assertEquals(SEAMLESS_ONLY, decide(PQ_HDR10PLUS_PRESENT, proven = true).policy)
        assertEquals(SEAMLESS_ONLY, decide(ContentHdrEvidence.DV, proven = true).policy)
        assertEquals(SEAMLESS_ONLY, decide(ContentHdrEvidence.UNKNOWN, proven = true).policy)
    }

    // ---- tracker ----------------------------------------------------------------------------------------------

    private class Fake : SwitchScheduler {
        var now = 0L
        var proven = 0
        var key = ""
        private var task: (() -> Unit)? = null
        private var due = 0L
        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            this.task = task; due = now + delayMs
            return { this.task = null }
        }
        fun advanceMin(min: Long) {
            now += min * 60_000L
            if (now >= due) task?.invoke()
        }
    }

    private fun tracker(f: Fake) = HdrSwitchProofTracker(SwitchClock { f.now }, f) { key -> f.proven++; f.key = key }
    private val switched = SwitchOutcome.Switched(900)
    private val on = TitleFrameRateOverride.ON

    @Test
    fun provesAfterTenMinutesButNotNine() {
        val nine = Fake(); val t9 = tracker(nine); t9.setPlaying(true)
        t9.onOutcome(switched, true, on); nine.advanceMin(9); t9.check()
        assertEquals(0, nine.proven)
        val ten = Fake(); val t10 = tracker(ten); t10.setPlaying(true)
        t10.onOutcome(switched, true, on, "d1"); ten.advanceMin(10)
        assertEquals(1, ten.proven)
        assertEquals("display key bound at switch time", "d1", ten.key)
    }

    @Test
    fun onlyPlayingTimeCountsAndPauseResumeSums() {
        val f = Fake(); val t = tracker(f); t.setPlaying(true)
        t.onOutcome(switched, true, on)
        f.advanceMin(1); t.setPlaying(false)
        f.advanceMin(9); t.check()          // 10 min wall, 1 min played
        assertEquals(0, f.proven)
        t.setPlaying(true); f.advanceMin(8); t.check()   // 9 min total
        assertEquals(0, f.proven)
        f.advanceMin(1)                      // 10 min total -> timer fires
        assertEquals(1, f.proven)
    }

    @Test
    fun notPlayingAtSwitchCountsFromFirstPlay() {
        val f = Fake(); val t = tracker(f)
        t.onOutcome(switched, true, on); f.advanceMin(30); t.check()
        assertEquals(0, f.proven)
        t.setPlaying(true); f.advanceMin(10)
        assertEquals(1, f.proven)
    }

    @Test
    fun offOrAutoBeforeTenMinutesCancels() {
        for (next in listOf(TitleFrameRateOverride.OFF, TitleFrameRateOverride.AUTO)) {
            val f = Fake(); val t = tracker(f); t.setPlaying(true)
            t.onOutcome(switched, true, on); f.advanceMin(5)
            t.onOverrideChanged(next); f.advanceMin(20); t.check()
            assertEquals("$next", 0, f.proven)
        }
    }

    @Test
    fun releaseCancelsAndNonSwitchedOrNonPqOrNonOnNeverStart() {
        val f = Fake(); val t = tracker(f); t.setPlaying(true)
        t.onOutcome(switched, true, on); f.advanceMin(3); t.cancel(); f.advanceMin(30); t.check()
        assertEquals(0, f.proven)
        for ((o, pq, ov) in listOf(
            Triple(SwitchOutcome.Skipped, true, on),
            Triple(SwitchOutcome.TimedOut(3000), true, on),
            Triple(switched, false, on),
            Triple(switched, true, TitleFrameRateOverride.AUTO)
        )) {
            val g = Fake(); val tt = tracker(g); tt.setPlaying(true)
            tt.onOutcome(o, pq, ov); g.advanceMin(30); tt.check()
            assertEquals("$o $pq $ov", 0, g.proven)
        }
    }

    // ---- prefs: owner tri-state, per display ----------------------------------------------------------------------

    private class MapKv : SimpleKv {
        val m = HashMap<String, Any>()
        override fun getString(key: String) = m[key] as? String
        override fun putString(key: String, value: String) { m[key] = value }
        override fun getLong(key: String) = m[key] as? Long
        override fun putLong(key: String, value: Long) { m[key] = value }
        override fun getBoolean(key: String) = m[key] as? Boolean
    }

    @Test
    fun ownerOnSetsProofOffClearsAndBlocksLearningLearnedKeepsIt() {
        val kv = MapKv(); val p = FrameRatePrefs(kv)
        val d = "0_TV"
        assertEquals(HdrSwitchOwner.LEARNED, p.getHdrSwitchOwner(d))
        assertFalse(p.isHdrSwitchProven(d))
        p.setHdrSwitchOwner(d, HdrSwitchOwner.ON)
        assertTrue(p.isHdrSwitchProven(d))
        p.setHdrSwitchOwner(d, HdrSwitchOwner.LEARNED)
        assertTrue("Learned keeps the proof", p.isHdrSwitchProven(d))
        p.setHdrSwitchOwner(d, HdrSwitchOwner.OFF)
        assertFalse(p.isHdrSwitchProven(d))
        assertFalse("learning is disabled while Off", p.learnHdrSwitchProven(d))
        p.setHdrSwitchOwner(d, HdrSwitchOwner.LEARNED)
        assertFalse("Off -> Learned stays cleared", p.isHdrSwitchProven(d))
        assertTrue(p.learnHdrSwitchProven(d))
        assertTrue(p.isHdrSwitchProven(d))
        assertFalse("other displays are independent", p.isHdrSwitchProven("1_Other"))
    }

    @Test
    fun offTitleOverrideClearsNothingElse() {
        val p = FrameRatePrefs(MapKv()); val d = "0_TV"
        p.learnHdrSwitchProven(d)
        p.putSwitchMs(d, 800L)
        val f = Fake(); val t = tracker(f)
        t.onOutcome(switched, true, on); t.onOverrideChanged(TitleFrameRateOverride.OFF)
        assertTrue(p.isHdrSwitchProven(d))
        assertEquals(800L, p.getSwitchMs(d))
        assertEquals(MatchFrameRateMode.DEFAULT, p.mode)
    }

    // ---- HUD --------------------------------------------------------------------------------------------------------

    @Test
    fun hudStringsAreShortAndHonest() {
        val kept = decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, proven = false)
        val keptLine = frameRateHudLine(23.976f, 60f, kept)
        assertEquals("TV 60 Hz (HDR — kept steady)", keptLine)
        assertFalse("no instruction text on the HUD", keptLine.contains("set Match frame rate"))
        assertTrue(keptLine.length <= 60)
        val proven = frameRateHudLine(24f, 24f, decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, proven = true).copy())
        assertEquals("24 · TV 24 Hz", proven)
        assertFalse(proven.contains("manual"))
        assertEquals("TV 60 Hz (HDR10+ — kept steady)", frameRateHudLine(23.976f, 60f, decide(PQ_HDR10PLUS_PRESENT, proven = true)))
        assertEquals("TV 60 Hz (HDR10+ — kept steady)", frameRateHudLine(23.976f, 60f, decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, true, ContentHdrTag.HDR10_PLUS)))
        assertFalse(keptLine.contains("not ruled out"))
    }

    @Test
    fun hudHidesLearnHintWhenOwnerOff() {
        val off = decide(PQ_NO_HDR10PLUS_EVIDENCE_POSSIBLE, proven = false).copy(learningEnabled = false)
        val line = frameRateHudLine(23.976f, 60f, off)
        assertFalse("no dead-end hint while learning is Off", line.contains("set Match frame rate On once"))
        assertEquals("TV 60 Hz (HDR — kept steady)", line)
    }
}
