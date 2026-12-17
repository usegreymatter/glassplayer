package com.glassplayer.tv.hub

import com.glassplayer.tv.effectiveAutoSubtitleLang
import com.glassplayer.tv.hub.data.ShowTrackPreference
import com.glassplayer.tv.hub.data.SubtitleDownloadClient
import com.glassplayer.tv.hub.data.WatchProgressStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleZipAndTrackPrefTest {

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, body) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray())
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("sub_zip_test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private val body = "x".repeat(100)

    // --- Item 5: episode-aware extraction + real extension ---

    @Test
    fun parseEpisodeMarker_variants() {
        assertEquals(1 to 5, SubtitleDownloadClient.parseEpisodeMarker("Show.S01E05.1080p.srt"))
        assertEquals(2 to 10, SubtitleDownloadClient.parseEpisodeMarker("dir/Show 2x10.srt"))
        assertEquals(null to 7, SubtitleDownloadClient.parseEpisodeMarker("Show.E07.ass"))
        assertNull(SubtitleDownloadClient.parseEpisodeMarker("Interstellar.2014.srt"))
    }

    @Test
    fun pick_choosesRequestedEpisodeInMultiEpisodePack() {
        val names = listOf("Show.S01E01.srt", "Show.S01E02.srt", "Show.S01E03.srt")
        assertEquals(1, SubtitleDownloadClient.pickSubtitleEntryIndex(names, 1, 2))
        assertEquals(2, SubtitleDownloadClient.pickSubtitleEntryIndex(names, 1, 3))
    }

    @Test
    fun pick_rejectsPackWithoutRequestedEpisode() {
        val names = listOf("Show.S01E01.srt", "Show.S01E02.srt")
        assertNull(SubtitleDownloadClient.pickSubtitleEntryIndex(names, 1, 9))
        assertNull(SubtitleDownloadClient.pickSubtitleEntryIndex(names, 2, 1))
    }

    @Test
    fun pick_acceptsSingleUnmarkedFileButNotUnmarkedPack() {
        assertEquals(0, SubtitleDownloadClient.pickSubtitleEntryIndex(listOf("subtitle.srt"), 1, 4))
        assertNull(SubtitleDownloadClient.pickSubtitleEntryIndex(listOf("a.srt", "b.srt"), 1, 4))
    }

    @Test
    fun pick_noEpisodeRequestedPrefersSrtOverAssOverVtt() {
        val names = listOf("a.vtt", "b.ass", "c.srt")
        assertEquals(2, SubtitleDownloadClient.pickSubtitleEntryIndex(names, null, null))
        assertEquals(1, SubtitleDownloadClient.pickSubtitleEntryIndex(listOf("a.vtt", "b.ass"), null, null))
        assertNull(SubtitleDownloadClient.pickSubtitleEntryIndex(listOf("readme.txt"), null, null))
    }

    @Test
    fun extract_keepsAssExtensionAndContent() = withTempDir { dir ->
        val bytes = zip("notes.txt" to "hi", "Show.S01E01.ass" to "[Script Info]$body")
        val out = SubtitleDownloadClient.extractSubtitleFromZip(bytes, File(dir, "key_en.srt"), 1, 1)
        assertNotNull(out)
        assertEquals("key_en.ass", out!!.name)
        assertTrue(out.readText().startsWith("[Script Info]"))
        assertTrue(!File(dir, "key_en.srt").exists())
    }

    @Test
    fun extract_keepsVttExtension() = withTempDir { dir ->
        val out = SubtitleDownloadClient.extractSubtitleFromZip(
            zip("movie.vtt" to "WEBVTT\n$body"), File(dir, "m_en.srt"), null, null
        )
        assertEquals("m_en.vtt", out!!.name)
    }

    @Test
    fun extract_multiEpisodeArchivePicksRequestedEpisode() = withTempDir { dir ->
        val bytes = zip(
            "Show.S01E01.srt" to "ONE$body",
            "Show.S01E02.srt" to "TWO$body",
            "Show.S01E03.srt" to "THREE$body"
        )
        val out = SubtitleDownloadClient.extractSubtitleFromZip(bytes, File(dir, "k.srt"), 1, 2)
        assertNotNull(out)
        assertTrue(out!!.readText().startsWith("TWO"))
        assertEquals("k.srt", out.name)
        assertNull(SubtitleDownloadClient.extractSubtitleFromZip(bytes, File(dir, "z.srt"), 1, 8))
    }

    @Test
    fun findCachedSubtitle_findsAnySupportedExtension() = withTempDir { dir ->
        val base = File(dir, "key_en.srt")
        assertNull(SubtitleDownloadClient.findCachedSubtitle(base))
        File(dir, "key_en.ass").writeText(body)
        assertEquals("key_en.ass", SubtitleDownloadClient.findCachedSubtitle(base)!!.name)
    }

    // --- Item 6: media-type keyed prefs ---

    @Test
    fun trackPrefKey_separatesMovieAndShow() {
        assertNotEquals(
            WatchProgressStore.showTrackPrefKey(123, "movie"),
            WatchProgressStore.showTrackPrefKey(123, "tv")
        )
        assertEquals(
            WatchProgressStore.showTrackPrefKey(123, "tv"),
            WatchProgressStore.showTrackPrefKey(123, " TV ")
        )
        assertNotEquals(
            WatchProgressStore.showTrackPrefKey(123, ""),
            WatchProgressStore.showTrackPrefKey(123, "tv")
        )
    }

    @Test
    fun trackPrefJson_roundTripsMediaType() {
        val items = listOf(
            ShowTrackPreference(123, "ja", "en", false, "tv"),
            ShowTrackPreference(123, "en", null, true, "movie")
        )
        val decoded = WatchProgressStore.decodeShowTrackPrefsJson(
            WatchProgressStore.encodeShowTrackPrefsJson(items)
        )
        assertEquals(items, decoded)
    }

    @Test
    fun trackPrefJson_legacyRecordWithoutMediaTypeStillDecodes() {
        val legacy = """[{"tmdbId":42,"audioLang":"ja","subtitleLang":"ar","subtitlesOff":false}]"""
        val decoded = WatchProgressStore.decodeShowTrackPrefsJson(legacy)
        assertEquals(1, decoded.size)
        assertEquals("", decoded[0].mediaType)
        assertEquals("ar", decoded[0].subtitleLang)
        assertTrue(WatchProgressStore.decodeShowTrackPrefsJson("not json").isEmpty())
    }

    @Test
    fun effectiveAutoSubtitleLang_showLanguageWinsOverGlobal() {
        assertEquals("ar", effectiveAutoSubtitleLang("AR", "en"))
        assertEquals("en", effectiveAutoSubtitleLang(null, " EN "))
        assertEquals("en", effectiveAutoSubtitleLang("  ", "en"))
    }
}
