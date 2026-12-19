package com.glassplayer.tv.hub.ui

import android.content.ActivityNotFoundException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerLauncherTest {
    private val youtubeTv = "com.google.android.youtube.tv"
    private val youtube = "com.google.android.youtube"

    private fun picked(vararg installed: String) =
        trailerTargets("abc123", installed.toSet()).firstOrNull()?.packageName

    @Test
    fun `SmartTube wins over YouTube`() {
        assertEquals("com.teamsmart.videomanager.tv", picked(youtubeTv, "com.teamsmart.videomanager.tv"))
        assertEquals("org.smarttube.stable", picked(youtube, "org.smarttube.beta", "org.smarttube.stable"))
    }

    @Test
    fun `look-alike SmartTube packages are never trusted`() {
        assertEquals(youtubeTv, picked(youtubeTv, "org.smarttube.nightly", "org.smarttubeevil"))
        assertNull(picked("org.smarttube.anything"))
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
        assertTrue(trailerTargets("", setOf(youtubeTv)).isEmpty())
    }

    @Test
    fun `the target carries the watch link`() {
        assertEquals("https://www.youtube.com/watch?v=abc123", trailerTargets("abc123", setOf(youtubeTv)).single().url)
    }

    @Test
    fun `a key that is not a YouTube id opens nothing`() {
        for (bad in listOf("abc12", "a".repeat(21), "abc123&list=x", "abc 123", "../abc123", "abc123\n")) {
            assertTrue(bad, trailerTargets(bad, setOf(youtubeTv)).isEmpty())
        }
    }

    @Test
    fun `a player that cannot open the link passes to the next, in order`() {
        val targets = trailerTargets("abc123", setOf(youtube, youtubeTv, "org.smarttube.stable"))
        val tried = mutableListOf<String>()
        val opened = startFirstTrailer(targets) {
            tried += it.packageName
            if (it.packageName != youtubeTv) throw SecurityException()
        }
        assertTrue(opened)
        assertEquals(listOf("org.smarttube.stable", youtubeTv), tried)
        assertFalse(startFirstTrailer(targets) { throw ActivityNotFoundException() })
    }
}
