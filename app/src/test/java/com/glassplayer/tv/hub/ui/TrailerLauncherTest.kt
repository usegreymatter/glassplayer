package com.glassplayer.tv.hub.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrailerLauncherTest {
    private val youtubeTv = "com.google.android.youtube.tv"
    private val youtube = "com.google.android.youtube"

    private fun picked(vararg installed: String) = trailerTarget("abc123", installed.toSet())?.packageName

    @Test
    fun `SmartTube wins over YouTube`() {
        assertEquals("com.teamsmart.videomanager.tv", picked(youtubeTv, "com.teamsmart.videomanager.tv"))
        assertEquals("org.smarttube.stable", picked(youtube, "org.smarttube.beta", "org.smarttube.stable"))
        assertEquals("org.smarttube.nightly", picked(youtubeTv, "org.smarttube.nightly"))
    }

    @Test
    fun `YouTube TV is preferred over phone YouTube`() {
        assertEquals(youtubeTv, picked(youtube, youtubeTv))
        assertEquals(youtube, picked(youtube))
    }

    @Test
    fun `no player or no key means no intent`() {
        assertNull(picked())
        assertNull(picked("com.android.chrome", "org.videolan.vlc"))
        assertNull(trailerTarget("", setOf(youtubeTv)))
    }

    @Test
    fun `the target carries the watch link`() {
        assertEquals("https://www.youtube.com/watch?v=abc123", trailerTarget("abc123", setOf(youtubeTv))?.url)
    }
}
