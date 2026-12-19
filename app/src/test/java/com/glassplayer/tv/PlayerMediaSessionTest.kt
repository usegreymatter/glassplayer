package com.glassplayer.tv

import android.media.session.PlaybackState
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMediaSessionTest {

    @Test
    fun `every transport command maps to one player action`() {
        assertEquals(TransportAction.SetPaused(false), transportAction(TransportCommand.PLAY))
        assertEquals(TransportAction.SetPaused(true), transportAction(TransportCommand.PAUSE))
        assertEquals(TransportAction.Exit, transportAction(TransportCommand.STOP))
        assertEquals(TransportAction.SeekBy(10.0), transportAction(TransportCommand.FAST_FORWARD))
        assertEquals(TransportAction.SeekBy(-10.0), transportAction(TransportCommand.REWIND))
    }

    @Test
    fun `the activity key handler claims only media stop`() {
        assertEquals(TransportCommand.STOP, activityKeyCommand(KeyEvent.KEYCODE_MEDIA_STOP))
        assertNull(activityKeyCommand(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertNull(activityKeyCommand(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        assertNull(activityKeyCommand(KeyEvent.KEYCODE_BACK))
    }

    private fun TransportGate.send(
        command: TransportCommand,
        foreground: Boolean = true,
        switching: Boolean = false
    ) = admit(command, foreground, switching)

    @Test
    fun `stop exits once and nothing follows it`() {
        val gate = TransportGate()
        assertTrue(gate.send(TransportCommand.STOP))
        assertFalse(gate.send(TransportCommand.STOP))
        assertFalse(gate.send(TransportCommand.PLAY))
    }

    @Test
    fun `stop waits out an engine switch`() {
        val gate = TransportGate()
        assertFalse(gate.send(TransportCommand.STOP, switching = true))
        assertTrue(gate.send(TransportCommand.STOP))
    }

    @Test
    fun `play does nothing without a started activity`() {
        val gate = TransportGate()
        assertFalse(gate.send(TransportCommand.PLAY, foreground = false))
        assertTrue(gate.send(TransportCommand.PAUSE, foreground = false))
        assertTrue(gate.send(TransportCommand.PLAY))
    }

    @Test
    fun `published state follows the engine`() {
        assertEquals(PlaybackState.STATE_PLAYING, transportStateOf(isPaused = false, isBuffering = false, hasEnded = false))
        assertEquals(PlaybackState.STATE_PAUSED, transportStateOf(isPaused = true, isBuffering = true, hasEnded = false))
        assertEquals(PlaybackState.STATE_BUFFERING, transportStateOf(isPaused = false, isBuffering = true, hasEnded = false))
        assertEquals(PlaybackState.STATE_STOPPED, transportStateOf(isPaused = true, isBuffering = false, hasEnded = true))
    }
}
