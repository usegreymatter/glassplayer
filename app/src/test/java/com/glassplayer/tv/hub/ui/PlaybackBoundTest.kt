package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Needs the PlaybackBound.kt seam. */
class PlaybackBoundTest {

    private fun session(url: String) = HubPlaybackSession(request = MediaRequest(url = url, title = url))

    @Test fun aValueIsReadOnlyByItsOwnPlayback() {
        val generation = PlaybackGeneration()
        val a = generation.bind(null, session("https://cdn.example/a.mkv"))
        val stored = ForPlayback(a.playbackId, "a.srt")
        val b = generation.bind(a, session("https://cdn.example/b.mkv"))
        assertEquals("a.srt", stored.valueFor(a.playbackId))
        assertNull(stored.valueFor(b.playbackId))
        assertNull(stored.valueFor(null))
    }

    @Test fun aValueMadeOutsideThePlayerStaysOutside() {
        val outside = ForPlayback<String>(null, "detail page")
        assertEquals("detail page", outside.valueFor(null))
        assertNull(outside.valueFor(1L))
        assertNull((null as ForPlayback<String>?).valueFor(null))
    }
}
