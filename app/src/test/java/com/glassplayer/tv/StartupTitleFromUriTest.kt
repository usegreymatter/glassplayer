package com.glassplayer.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupTitleFromUriTest {
    @Test
    fun localClips_yieldTheFileName() {
        assertEquals("clip.mp4", startupTitleFromUri("file:///sdcard/Movies/clip.mp4"))
        assertEquals("clip.mkv", startupTitleFromUri("/storage/emulated/0/Movies/clip.mkv"))
        assertEquals("1234", startupTitleFromUri("content://media/external/video/media/1234"))
    }

    @Test
    fun hostQueryKeyIp_neverAppear() {
        val inputs = listOf(
            "https://cdn.example-host.net:8443/dl/clip.mp4?apikey=SECRETKEY123&token=abc#frag",
            "http://user:pass@192.168.4.99:8080/stream/clip.mp4?key=XYZ",
            "https://10.0.0.5/clip.mp4"
        )
        for (u in inputs) {
            val t = startupTitleFromUri(u)
            assertEquals("clip.mp4", t)
            for (bad in listOf("example", "192.168", "10.0.0", "SECRET", "token", "apikey", "pass", "8443", "http")) {
                assertFalse("$u leaked $bad", t.contains(bad, ignoreCase = true))
            }
        }
    }

    @Test
    fun hostOnly_noSegment_isEmpty() {
        assertEquals("", startupTitleFromUri("https://192.168.4.99:8080"))
        assertEquals("", startupTitleFromUri("https://secret-host.example.com"))
        assertEquals("", startupTitleFromUri("https://host.tv/"))
        assertEquals("", startupTitleFromUri(null))
        assertEquals("", startupTitleFromUri("   "))
    }

    @Test
    fun keyLikeOrLinkLikeSegment_isDropped() {
        assertEquals("", startupTitleFromUri("https://h.tld/d/abcdefghijklmnopqrstuvwxyz0123456789"))
        assertEquals("", startupTitleFromUri("https://h.tld/d/www.site.com"))
        assertEquals("", startupTitleFromUri("https://h.tld/d/a@b"))
    }

    @Test
    fun resultThroughTheTimelineLine_carriesNoUrlParts() {
        val lines = mutableListOf<String>()
        val tl = StartupTimeline({ 0L }, { lines += it })
        tl.begin("intent", startupTitleFromUri("https://203.0.113.7/v/clip.mp4?token=abc123"), 0L)
        assertTrue(lines[0].contains("src=intent") && lines[0].contains("title=clip.mp4"))
        assertFalse(lines[0].contains("203.0.113.7") || lines[0].contains("token") || lines[0].contains("https"))
    }
}
