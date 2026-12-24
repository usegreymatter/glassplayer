package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KidsNeutralLabelsTest {

    private val release = "Some.Movie.2024.2160p.WEB-DL-GRP.mkv"

    @Test
    fun `kids online subtitle is numbered with its language`() {
        assertEquals("Subtitle 1 · Arabic", kidsSubtitleLabel(true, release, "Subtitle 1", "Arabic", " · "))
        assertEquals("Subtitle 2", kidsSubtitleLabel(true, release, "Subtitle 2", "", " · "))
        assertEquals(release, kidsSubtitleLabel(false, release, "Subtitle 1", "Arabic", " · "))
    }

    @Test
    fun `audio source and skip labels are neutral for kids only`() {
        assertEquals("Audio 2", kidsAudioLabel(true, release, "Audio 2"))
        assertEquals("another version", kidsSourceName(true, release, "another version"))
        assertEquals("", kidsSkipTitle(true, release))
        assertEquals(release, kidsAudioLabel(false, release, "Audio 2"))
        assertEquals(release, kidsSourceName(false, release, "another version"))
        assertEquals(release, kidsSkipTitle(false, release))
    }

    @Test
    fun `the file name line is not drawn for kids`() {
        assertNull(shownFileName(true, release))
        assertEquals(release, shownFileName(false, release))
    }
}
