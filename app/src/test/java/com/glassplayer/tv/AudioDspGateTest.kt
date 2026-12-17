package com.glassplayer.tv

import com.glassplayer.tv.hub.data.PassthroughMode
import com.glassplayer.tv.hub.data.PassthroughResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioDspGateTest {
    private val sink = setOf("ac3", "eac3")
    private val none = emptySet<String>()

    private fun resolve(mode: PassthroughMode, s: Set<String>, ln: Boolean, db: Boolean = false) =
        PassthroughResolver.resolve(mode, s, ln, db, encodedSurroundOutput = 0)

    @Test fun passthroughActiveIsResolvedSetNonEmpty() {
        assertTrue(AudioDspGate.passthroughActive(sink))
        assertFalse(AudioDspGate.passthroughActive(none))
    }

    @Test fun autoIsNeverBlockedOnIsBlockedOnlyWhileBitstreaming() {
        assertFalse(AudioDspGate.dspBlocked(PassthroughMode.AUTO, sink))
        assertTrue(AudioDspGate.dspBlocked(PassthroughMode.ON, sink))
        // migrated ON on a PCM/BT sink: nothing bitstreams, so DSP must be allowed to work
        assertFalse(AudioDspGate.dspBlocked(PassthroughMode.ON, none))
        assertFalse(AudioDspGate.dspBlocked(PassthroughMode.OFF, none))
    }

    @Test fun lateNightOnAutoWithBitstreamRestartsToPcm() {
        val before = resolve(PassthroughMode.AUTO, sink, ln = false)
        val after = resolve(PassthroughMode.AUTO, sink, ln = true)
        assertTrue(AudioDspGate.lateNightNeedsRestart(false, PassthroughMode.AUTO, false, before, after))
        assertTrue(AudioDspGate.lateNightNeedsRestart(true, PassthroughMode.AUTO, false, before, after))
    }

    @Test fun lateNightOnOnWithBitstreamDoesNotRestart() {
        val r = resolve(PassthroughMode.ON, sink, ln = false)
        assertFalse(AudioDspGate.lateNightNeedsRestart(true, PassthroughMode.ON, false, r, r))
    }

    @Test fun lateNightOnOnWithPcmSinkRebuildsMedia3SoTheProcessorEnables() {
        // review MAJOR 5: previously skipped (mode == ON) leaving DialogueBoostAudioProcessor disabled
        assertTrue(AudioDspGate.lateNightNeedsRestart(true, PassthroughMode.ON, false, none, none))
    }

    @Test fun mpvOnPcmOnlySinkDoesNotRestartForLateNight() {
        val before = resolve(PassthroughMode.AUTO, none, ln = false)
        val after = resolve(PassthroughMode.AUTO, none, ln = true)
        assertFalse(AudioDspGate.lateNightNeedsRestart(false, PassthroughMode.AUTO, false, before, after))
    }

    @Test fun media3WithBoostAlreadyOnDoesNotRestartOnPcm() {
        assertFalse(AudioDspGate.lateNightNeedsRestart(true, PassthroughMode.AUTO, true, none, none))
    }
}
