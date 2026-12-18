package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LastGoodStreamTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val secretUrl = "https://addon.example/realdebrid/SECRETKEY123/playback/abc?token=SECRETTOKEN"

    private fun stream(
        hash: String = "ABCDEF0123456789ABCDEF0123456789ABCDEF01",
        fileIdx: Int? = 2,
        size: Long? = 40_000_000_000L,
        source: String = "Torrentio",
        title: String = "Dune.Part.Two.2024.2160p.REMUX",
        direct: String? = secretUrl
    ) = ScraperStream(
        infoHash = hash,
        fileIdx = fileIdx,
        title = title,
        filename = "$title.mkv",
        sizeBytes = size,
        source = source,
        directUrl = direct
    )

    private fun ranked(s: ScraperStream, score: Int = 10) = RankedStream(stream = s, score = score)

    @Test
    fun identity_neverContainsTheDirectUrlOrToken() {
        val id = LastGoodStreams.identityOf(stream(), "Real-Debrid", 1_000L)
        val text = LastGoodStreams.encode(mapOf("movie:1:0:0" to id))
        assertFalse(text.contains("SECRET"))
        assertFalse(text.contains("http"))
        assertFalse(text.contains("://"))
        assertEquals("abcdef0123456789abcdef0123456789abcdef01", id.infoHash)
    }

    @Test
    fun identity_dropsLinkLikeLabels() {
        val id = LastGoodStreams.identityOf(stream(source = "https://leak.example/?key=1"), "https://p.example/x", 1L)
        assertEquals("", id.sourceId)
        assertEquals("", id.provider)
    }

    @Test
    fun storeRoundTrip_writesNoUrl_andReloads() {
        val dir = tmp.newFolder("profile")
        val store = LastGoodStreamStore(dirProvider = { dir })
        val key = LastGoodStreams.key("movie", 693134, null, null)
        store.put(key, LastGoodStreams.identityOf(stream(), "Real-Debrid", 5_000L))

        val onDisk = File(dir, LastGoodStreamStore.FILE_NAME).readText()
        assertFalse(onDisk.contains("SECRET"))
        assertFalse(onDisk.contains("http"))

        val reloaded = LastGoodStreamStore(dirProvider = { dir }).get(key)
        assertNotNull(reloaded)
        assertEquals(2, reloaded!!.fileIdx)
        assertEquals(40_000_000_000L, reloaded.sizeBytes)
        assertEquals("Real-Debrid", reloaded.provider)
        assertEquals("Torrentio", reloaded.sourceId)
        assertEquals(5_000L, reloaded.savedAtMs)
    }

    @Test
    fun profilesDoNotShareAnIdentity() {
        val a = tmp.newFolder("a")
        val b = tmp.newFolder("b")
        var current = a
        val store = LastGoodStreamStore(dirProvider = { current })
        val key = LastGoodStreams.key("movie", 1, null, null)
        store.put(key, LastGoodStreams.identityOf(stream(), "RD", 1L))
        assertNotNull(store.get(key))
        current = b
        assertNull(store.get(key))
        current = a
        assertNotNull(store.get(key))
    }

    @Test
    fun rematch_promotesTheSameHashAndFile_keepingTheRestInOrder() {
        val good = stream(hash = "aaaa", fileIdx = 1)
        val other1 = stream(hash = "bbbb", fileIdx = 1)
        val other2 = stream(hash = "cccc", fileIdx = 1)
        val id = LastGoodStreams.identityOf(good, "RD", 1_000L)
        // The fresh scrape re-ranked it to last place, with a new addon URL
        val fresh = listOf(ranked(other1), ranked(other2), ranked(good.copy(directUrl = "https://new.example/x")))

        val out = LastGoodStreams.promote(fresh, id, nowMs = 2_000L)

        assertEquals(listOf("aaaa", "bbbb", "cccc"), out.map { it.stream.infoHash })
    }

    @Test
    fun rematch_requiresTheSameFileIndex() {
        val id = LastGoodStreams.identityOf(stream(hash = "aaaa", fileIdx = 1), "RD", 1L)
        val fresh = listOf(ranked(stream(hash = "bbbb", fileIdx = 1)), ranked(stream(hash = "aaaa", fileIdx = 7)))
        assertSame(fresh, LastGoodStreams.promote(fresh, id, nowMs = 2L))
    }

    @Test
    fun noMatch_orNoIdentity_orStaleIdentity_leavesTodaysOrder() {
        val fresh = listOf(ranked(stream(hash = "bbbb")), ranked(stream(hash = "cccc")))
        val id = LastGoodStreams.identityOf(stream(hash = "aaaa"), "RD", 0L)
        assertSame(fresh, LastGoodStreams.promote(fresh, id, nowMs = 10L))
        assertSame(fresh, LastGoodStreams.promote(fresh, null, nowMs = 10L))
        val matching = listOf(ranked(stream(hash = "bbbb")), ranked(stream(hash = "aaaa")))
        assertSame(matching, LastGoodStreams.promote(matching, id, nowMs = LastGoodStreams.MAX_AGE_MS + 1L))
    }

    @Test
    fun hashlessAddonStream_matchesBySourceSizeAndName() {
        val direct = stream(hash = "", fileIdx = null, source = "Comet", size = 30_000_000_000L, title = "Movie.2160p", direct = secretUrl)
        val id = LastGoodStreams.identityOf(direct, "AllDebrid", 1L)
        assertEquals("", id.infoHash)
        assertTrue(LastGoodStreams.matches(id, direct.copy(directUrl = "https://rotated.example/y")))
        assertFalse(LastGoodStreams.matches(id, direct.copy(sizeBytes = 31_000_000_000L)))
        assertFalse(LastGoodStreams.matches(id, direct.copy(source = "Other")))
        assertFalse(LastGoodStreams.matches(id, direct.copy(title = "Other.2160p", filename = "Other.2160p.mkv")))
    }

    @Test
    fun key_isPerTitleAndEpisode() {
        assertEquals("movie:5:0:0", LastGoodStreams.key("movie", 5, null, null))
        assertEquals("tv:5:2:3", LastGoodStreams.key("tv", 5, 2, 3))
    }

    @Test
    fun decode_ignoresCorruptLinesAndWrongHeader() {
        assertTrue(LastGoodStreams.decode("garbage").isEmpty())
        val ok = LastGoodStreams.encode(mapOf("movie:1:0:0" to LastGoodStreams.identityOf(stream(), "RD", 9L)))
        val decoded = LastGoodStreams.decode(ok + "broken\tline\n")
        assertEquals(1, decoded.size)
    }
}
