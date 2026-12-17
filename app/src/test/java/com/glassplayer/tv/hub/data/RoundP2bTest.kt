package com.glassplayer.tv.hub.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoundP2bTest {

    // --- R2-4 Premiumize URL decoding ---

    @Test
    fun premiumizeFilenameIsPercentDecodedBeforeMatching() {
        val name = PremiumizeClient.filenameFromUrl("https://cdn.example/dl/Show%20S01E01.mkv?token=abc#x")
        assertEquals("Show S01E01.mkv", name)
        assertFalse(EpisodeFileMatcher.matchesSingleFile(name, 1, 5))
        assertTrue(EpisodeFileMatcher.matchesSingleFile(name, 1, 1))
    }

    @Test
    fun premiumizeFilenameDecodingIsSafe() {
        assertEquals("a+b.mkv", PremiumizeClient.filenameFromUrl("https://h/a+b.mkv"))
        assertEquals("bad%zz.mkv", PremiumizeClient.filenameFromUrl("https://h/bad%zz.mkv"))
        assertEquals("Café S01E02.mkv", PremiumizeClient.filenameFromUrl("https://h/Caf%C3%A9%20S01E02.mkv"))
    }

    // --- R2-6 cloud fallback link selection ---

    private val packFiles = listOf(
        RdTorrentFile(1, "/Show.S01/Show.S01E01.mkv", 100, selected = true),
        RdTorrentFile(2, "/Show.S01/Show.S01E02.mkv", 100, selected = true),
        RdTorrentFile(3, "/Show.S01/Show.S01E03.mkv", 100, selected = true)
    )
    private val packLinks = listOf("l1", "l2", "l3")

    @Test
    fun cloudEpisodeRequestPicksLinkOfMatchingFileNotFirst() {
        assertEquals("l2", selectCloudLinkForRequest(packFiles, packLinks, 1, 2))
        assertEquals("l3", selectCloudLinkForRequest(packFiles, packLinks, 1, 3))
    }

    @Test
    fun cloudEpisodeRequestWithoutVerifiableEpisodeReturnsNull() {
        assertNull(selectCloudLinkForRequest(packFiles, packLinks, 1, 9))
        assertNull(selectCloudLinkForRequest(packFiles, packLinks, 2, 1))
        assertNull(selectCloudLinkForRequest(emptyList(), packLinks, 1, 1))
        // links cannot be mapped to the selected files
        assertNull(selectCloudLinkForRequest(packFiles, listOf("l1", "l2"), 1, 2))
    }

    @Test
    fun cloudEpisodeRequestHonoursLinkIndexAndMovieKeepsFirstLink() {
        val files = packFiles.mapIndexed { i, f -> f.copy(linkIndex = 2 - i) }
        assertEquals("l3", selectCloudLinkForRequest(files, packLinks, 1, 1))
        assertEquals("l1", selectCloudLinkForRequest(emptyList(), packLinks, null, null))
    }

    // --- TorBox: never delete on missing metadata ---

    @Test
    fun torBoxDeletesOnlyWhenFilesWereListed() {
        assertFalse(TorBoxClient.shouldDeleteTorrentAfterNoMatch(0))
        assertTrue(TorBoxClient.shouldDeleteTorrentAfterNoMatch(5))
    }

    // --- LAN page subtitle language options ---

    @Test
    fun lanSubtitleSelectOffersOffAndPreservesIt() {
        val html = LanConfigHtmlPages.subtitleLangOptionsHtml("off")
        assertTrue(html.contains("""<option value="off" selected>"""))
        assertFalse(html.contains("""<option value="en" selected>"""))
    }

    @Test
    fun lanSubtitleSelectKeepsUnlistedStoredLanguage() {
        val html = LanConfigHtmlPages.subtitleLangOptionsHtml("sv")
        assertTrue(html.contains("""<option value="sv" selected>"""))
        assertTrue(html.contains("""<option value="off">"""))
        assertTrue(LanConfigHtmlPages.subtitleLangOptionsHtml("ar").contains("""<option value="ar" selected>"""))
    }
}
