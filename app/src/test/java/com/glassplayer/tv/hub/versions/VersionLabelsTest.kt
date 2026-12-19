package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps1080
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kDv
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kHdr10Plus
import com.glassplayer.tv.hub.versions.VersionTestFixtures.mapped
import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionLabelsTest {
    private val jargon = listOf(
        "remux", "web-dl", "webrip", "hdr10", "atmos", "truehd", "dts", "hevc", "x265", "x264", "h264",
        "5.1", "7.1", "dd+", "bluray", "2160p", "1080p", "720p", "mkv"
    )
    private val arabicChars = Regex("[\\u0600-\\u06FF]")

    private fun assertJargonFree(text: String) {
        val lower = text.lowercase()
        for (word in jargon) assertFalse("'$text' leaks jargon '$word'", lower.contains(word))
    }

    private val atmosRemux = mapped(
        "Dune.2021.2160p.UHD.BluRay.REMUX.DV.HDR10.HEVC.TrueHD.Atmos.7.1-GRP",
        "2160p", "HDR+DV", "TrueHD Atmos", 70.0, caps4kDv
    )

    @Test
    fun plainWordsForTheJargonInEnglish() {
        assertEquals(SourceType.REMUX, atmosRemux.source)
        assertEquals("Original disc quality", VersionLabels.sourceLabel(SourceType.REMUX, LabelLang.EN))
        assertEquals("Streaming quality", VersionLabels.sourceLabel(SourceType.WEB, LabelLang.EN))
        assertEquals("Dolby Vision", VersionLabels.hdrLabel(HdrType.DV, LabelLang.EN))
        assertEquals("Bright colour (HDR)", VersionLabels.hdrLabel(HdrType.HDR10, LabelLang.EN))
        assertEquals("Bright colour (HDR)", VersionLabels.hdrLabel(HdrType.HDR10_PLUS, LabelLang.EN))
        assertNull(VersionLabels.hdrLabel(HdrType.SDR, LabelLang.EN))
        assertEquals("Cinema surround", VersionLabels.audioLabel(AudioClass.CINEMA, LabelLang.EN))
        assertEquals("Surround", VersionLabels.audioLabel(AudioClass.SURROUND, LabelLang.EN))
        assertEquals("Stereo", VersionLabels.audioLabel(AudioClass.STEREO, LabelLang.EN))
        assertEquals("Picture 9/10 · Sound 8/10", VersionLabels.scoreLine(vi("x").copy(pictureScore = 9, soundScore = 8), LabelLang.EN))
        assertEquals("Ready to play", VersionLabels.availabilityLabel(Availability.READY, LabelLang.EN))
        assertEquals("Get this copy (ready in a few minutes)", VersionLabels.availabilityLabel(Availability.NEEDS_DOWNLOAD, LabelLang.EN))
        assertEquals("Not ready yet", VersionLabels.groupTitle(GroupKey.NOT_READY, LabelLang.EN))
    }

    @Test
    fun defaultLabelsAreJargonFreeInBothLanguages() {
        for (lang in LabelLang.entries) {
            assertJargonFree(VersionLabels.plainSummary(atmosRemux, lang))
            for (key in GroupKey.entries) assertJargonFree(VersionLabels.groupTitle(key, lang))
            for (a in Availability.entries) VersionLabels.availabilityLabel(a, lang)?.let { assertJargonFree(it) }
            for (k in PickKind.entries) assertJargonFree(VersionLabels.pickTitle(k, lang))
            for (s in VersionSort.entries) assertJargonFree(VersionLabels.sortLabel(s, lang))
            assertJargonFree(VersionLabels.scoreLine(atmosRemux, lang))
            VersionLabels.displayNote(atmosRemux, caps1080, lang)?.let { assertJargonFree(it) }
            val group = VersionGroup(GroupKey.UHD_REMUX, listOf(atmosRemux), listOf(atmosRemux), false)
            assertJargonFree(VersionLabels.groupHeader(group, lang))
        }
    }

    @Test
    fun arabicIsRealArabicWithLtrIsolatedNumbersAndBrands() {
        val ar = LabelLang.AR
        assertTrue(arabicChars.containsMatchIn(VersionLabels.sourceLabel(SourceType.REMUX, ar)))
        assertTrue(arabicChars.containsMatchIn(VersionLabels.availabilityLabel(Availability.NEEDS_DOWNLOAD, ar)!!))
        assertTrue(arabicChars.containsMatchIn(VersionLabels.groupTitle(GroupKey.NOT_READY, ar)))
        assertNull(VersionLabels.availabilityLabel(Availability.UNKNOWN, ar))
        val score = VersionLabels.scoreLine(vi("x").copy(pictureScore = 9, soundScore = 8), ar)
        assertTrue(arabicChars.containsMatchIn(score))
        assertTrue("numbers must sit in LTR isolates", score.contains("\u20669/10\u2069") && score.contains("\u20668/10\u2069"))
        assertEquals("نسخة واحدة", VersionLabels.copiesLabel(1, ar))
        assertEquals("نسختان", VersionLabels.copiesLabel(2, ar))
        assertTrue(VersionLabels.copiesLabel(7, ar).endsWith("نسخ"))
        assertTrue(VersionLabels.copiesLabel(14, ar).endsWith("نسخة"))
        assertEquals("1 copy", VersionLabels.copiesLabel(1, LabelLang.EN))
        assertEquals("6 copies", VersionLabels.copiesLabel(6, LabelLang.EN))
        assertEquals(LabelLang.AR, LabelLang.of("ar-SA"))
        assertEquals(LabelLang.EN, LabelLang.of("en-US"))
        assertEquals(LabelLang.EN, LabelLang.of(null))
    }

    @Test
    fun arabicHasNoLatinOutsideLtrIsolates() {
        val ar = LabelLang.AR
        val isolate = Regex("\u2066[^\u2069]*\u2069")
        val latin = Regex("[A-Za-z]")
        val texts = HdrType.entries.mapNotNull { VersionLabels.hdrLabel(it, ar) } +
            ResolutionTier.entries.mapNotNull { VersionLabels.resolutionLabel(it, ar) } +
            GroupKey.entries.map { VersionLabels.groupTitle(it, ar) } +
            VersionsChips.build(VersionFilterState(arabicOnly = true), caps4kDv, ar).map { it.label } +
            VersionsText.pickLine(atmosRemux, ar) +
            VersionsText.rowTitle(atmosRemux, ar)
        for (text in texts) assertFalse("'$text' has bare Latin text", latin.containsMatchIn(text.replace(isolate, "")))
        val lossless = vi("x").copy(rawFilename = "Movie", lossless = true)
        assertTrue(VersionLabels.details(lossless, LabelLang.EN).technical.contains("Lossless"))
        assertFalse(VersionLabels.details(lossless, ar).technical.contains("Lossless"))
    }

    @Test
    fun groupHeaderShowsCountAndSizeRange() {
        val a = vi("a", gb = 14.0)
        val b = vi("b", gb = 86.0).copy(similarCount = 2)
        val group = VersionGroup(GroupKey.UHD_REMUX, listOf(a, b), listOf(a, b), false)
        assertEquals("4K · Original disc quality · 4 copies · 14–86 GB", VersionLabels.groupHeader(group, LabelLang.EN))
        assertEquals("Show all 12", VersionLabels.showAllLabel(12, LabelLang.EN))
        assertEquals("+3 similar", VersionLabels.similarLabel(3, LabelLang.EN))
    }

    @Test
    fun detailsLineCarriesTheJargonAndTheDimFilenameSeparately() {
        val d = VersionLabels.details(atmosRemux, LabelLang.EN)
        assertTrue(d.technical.contains("REMUX"))
        assertTrue(d.technical.contains("Dolby Vision + HDR10"))
        assertTrue(d.technical.contains("Atmos"))
        assertTrue(d.technical.contains("7.1"))
        assertTrue(d.technical.contains("2160p"))
        assertTrue(d.technical.contains("GB"))
        assertTrue(d.filename.startsWith("Dune.2021.2160p"))
        // the plain summary stays free of it
        assertJargonFree(VersionLabels.plainSummary(atmosRemux, LabelLang.EN))
    }

    @Test
    fun displayNoteExplainsWhyACopyLooksDifferentOnThisTv() {
        val capped = mapped("Dune.2021.2160p.REMUX.HDR10.HEVC.TrueHD-GRP", "2160p", "HDR10", "TrueHD", 60.0, caps1080)
        assertEquals("Your TV shows this in Full HD", VersionLabels.displayNote(capped, caps1080, LabelLang.EN))
        assertNull(VersionLabels.displayNote(atmosRemux, caps4kDv, LabelLang.EN))
    }

    // ---- device badge ----

    private val hdr10PlusCopy = mapped(
        "Movie.2021.2160p.WEB-DL.HDR10+.HEVC.DDP5.1-GRP", "2160p", "HDR10+", "DDP5.1", 20.0, caps4kHdr10Plus
    )

    @Test
    fun deviceBadgeFollowsCapsOnly() {
        assertEquals("Best for this TV", VersionLabels.deviceBadge(hdr10PlusCopy, caps4kHdr10Plus, LabelLang.EN))
        assertEquals("Best for this TV", VersionLabels.deviceBadge(atmosRemux, caps4kDv, LabelLang.EN))
        // A display without that dynamic format gets no claim.
        val noPlus = mapped(
            "Movie.2021.2160p.WEB-DL.HDR10+.HEVC.DDP5.1-GRP", "2160p", "HDR10+", "DDP5.1", 20.0, caps4kDv
        )
        assertNull(VersionLabels.deviceBadge(noPlus, caps4kDv, LabelLang.EN))
    }

    @Test
    fun deviceBadgeNeedsTheFormatToReallyPlayThatWayOnThisDisplay() {
        val capsCapped = VersionDisplayCaps(1080, false, true, true)
        val cappedCopy = mapped(
            "Movie.2021.2160p.WEB-DL.HDR10+.HEVC.DDP5.1-GRP", "2160p", "HDR10+", "DDP5.1", 20.0, capsCapped
        )
        assertNull(VersionLabels.deviceBadge(cappedCopy, capsCapped, LabelLang.EN))
    }

    @Test
    fun deviceBadgeIsArabic() {
        val badge = VersionLabels.deviceBadge(hdr10PlusCopy, caps4kHdr10Plus, LabelLang.AR)
        assertNotNull(badge)
        assertTrue(arabicChars.containsMatchIn(badge!!))
    }
}
