package com.glassplayer.tv.hub.versions

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Several screensaver sessions on one gate, as the host drives it. */
class ScreensaverWakeGateSessionTest {
    private val gate = ScreensaverWakeGate()

    private fun down(showing: Boolean, ok: Boolean = false) = gate.swallowsWakeKey(true, showing, ok)
    private fun up(showing: Boolean) = gate.swallowsWakeKey(false, showing, false)

    @Test fun wakeBySingleKey_thenSecondAndThirdSessionsSwallowAgain() {
        repeat(3) {
            gate.onScreensaverActive(true)
            assertTrue(down(showing = true))
            gate.onScreensaverActive(false)
            assertFalse(up(showing = false)) // only the KeyUp follows, no other KeyDown
        }
    }

    @Test fun wakeByOk_leavesTheNextSessionIntact() {
        gate.onScreensaverActive(true)
        assertFalse(down(showing = true, ok = true))
        assertTrue(down(showing = true)) // OK did not use up the swallow
        gate.onScreensaverActive(false)
        gate.onScreensaverActive(true)
        assertFalse(down(showing = true, ok = true))
        gate.onScreensaverActive(false)
        gate.onScreensaverActive(true)
        assertTrue(down(showing = true))
    }

    @Test fun keyUpNeverSwallowsOrResets() {
        gate.onScreensaverActive(true)
        assertFalse(up(showing = true))
        assertTrue(down(showing = true))
        assertFalse(up(showing = true))
        assertFalse(down(showing = true)) // still the same session
    }
}
