package com.glassplayer.tv

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStateSplitTest {

    @Test
    fun positionTicksDoNotChangeChromeState() {
        val source = mutableStateOf(PlayerUiState(title = "Dune", durationSec = 100.0))
        val chrome = playbackChromeState(source)
        val position = playbackPositionState(source)
        val first = chrome.value

        source.value = source.value.copy(positionSec = 12.25, bufferedAheadSec = 3.0)
        Snapshot.sendApplyNotifications()

        // Same instance, so Compose sees nothing to recompose.
        assertSame(first, chrome.value)
        assertEquals(PlaybackPosition(12.25, 3.0), position.value)

        source.value = source.value.copy(isPaused = true)
        Snapshot.sendApplyNotifications()
        assertNotSame(first, chrome.value)
        assertTrue(chrome.value.isPaused)
        assertEquals(0.0, chrome.value.positionSec, 0.0)
    }

    @Test
    fun upNextWindow_coversFinalStretchAndCredits() {
        assertFalse(isInUpNextWindow(100.0, 1_000.0, null, 15.0))
        assertTrue(isInUpNextWindow(985.0, 1_000.0, null, 15.0))
        assertTrue(isInUpNextWindow(900.0, 1_000.0, 890.0, 15.0))
        assertFalse(isInUpNextWindow(880.0, 1_000.0, 890.0, 15.0))
        // Unknown or very short duration never counts as "ending".
        assertFalse(isInUpNextWindow(5.0, 0.0, null, 15.0))
        assertFalse(isInUpNextWindow(5.0, 10.0, null, 15.0))
    }
}
