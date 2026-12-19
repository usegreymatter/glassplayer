package com.glassplayer.tv

import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.hub.data.TvProfile
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolvedFormatLabelTest {
    private val dv = DisplayCapabilities.HDR_TYPE_DOLBY_VISION
    private val hdr10 = DisplayCapabilities.HDR_TYPE_HDR10
    private val plus = DisplayCapabilities.HDR_TYPE_HDR10_PLUS
    private val hlg = DisplayCapabilities.HDR_TYPE_HLG
    private val dvTv = setOf(dv, hdr10, hlg)

    private fun source(rel: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/$rel"), File("app/src/main/java/com/glassplayer/tv/$rel"))
            .first { it.isFile }.readText()

    @Test
    fun `a Dolby Vision file is Dolby Vision in badge, loading copy and settings`() {
        val planned = ResolvedFormatLabel.planned(HdrMode.AUTO, dvTv, dvDecoder = true)
        assertEquals("Dolby Vision", hdrChipOf(ContentHdrEvidence.DV, hdrTypes = dvTv))
        assertEquals("4K Dolby Vision", planned.loadingQuality)
        assertEquals("Dolby Vision", planned.label)
    }

    @Test
    fun `a DV display without a DV decoder never claims Dolby Vision`() {
        assertEquals(ResolvedFormat.HDR10, ResolvedFormatLabel.planned(HdrMode.AUTO, dvTv, dvDecoder = false))
        assertEquals(ResolvedFormat.HDR10, ResolvedFormatLabel.planned(HdrMode.DOLBY_VISION, dvTv, dvDecoder = false))
    }

    @Test
    fun `an HDR10-only TV is never told HDR10+`() {
        assertEquals("4K HDR10", ResolvedFormatLabel.planned(HdrMode.AUTO, setOf(hdr10), false).loadingQuality)
        assertEquals("HDR10", hdrChipOf(ContentHdrEvidence.PQ_HDR10PLUS_PRESENT, hdrTypes = setOf(hdr10)))
        assertEquals(
            "HDR10+",
            hdrChipOf(ContentHdrEvidence.PQ_HDR10PLUS_PRESENT, hdrTypes = setOf(hdr10, plus))
        )
    }

    @Test
    fun `forced modes and SDR`() {
        assertEquals(ResolvedFormat.HDR10, ResolvedFormatLabel.planned(HdrMode.HDR10_PLUS, dvTv, true))
        assertEquals("4K", ResolvedFormatLabel.planned(HdrMode.SDR, dvTv, true).loadingQuality)
        val none = ResolvedFormatLabel.planned(HdrMode.AUTO, emptySet(), false)
        assertEquals("SDR", none.label)
        assertEquals("", none.badge)
    }

    @Test
    fun `a display known to have no HDR caps every verdict to SDR`() {
        for (evidence in ContentHdrEvidence.values()) {
            assertEquals(
                evidence.name,
                ResolvedFormat.SDR,
                ResolvedFormatLabel.ofPlayback(evidence, ContentHdrTag.HDR10_PLUS, emptySet())
            )
        }
    }

    @Test
    fun `an unreadable display leaves the evidence uncapped`() {
        assertNull(TvProfile.UNKNOWN.knownHdrTypes)
        assertEquals(emptySet<Int>(), TvProfile.UNKNOWN.copy(known = true).knownHdrTypes)
        assertEquals("HDR10+", hdrChipOf(ContentHdrEvidence.PQ_HDR10PLUS_PRESENT, hdrTypes = null))
    }

    @Test
    fun `any DV profile counts as a decoder`() {
        assertTrue(ResolvedFormatLabel.hasDvDecoder { _, profile, _ -> profile == 8 })
        assertFalse(ResolvedFormatLabel.hasDvDecoder { _, _, _ -> false })
    }

    @Test
    fun `all three surfaces go through the resolver`() {
        assertTrue(source("DvHdrBadge.kt").contains("ResolvedFormatLabel.ofPlayback("))
        assertTrue(source("hub/ui/HubViewModelPlayback.kt").contains("ResolvedFormatLabel.planned("))
        assertTrue(source("hub/ui/GlassHubNavHost.kt").contains("ResolvedFormatLabel.planned("))
        assertFalse(source("hub/ui/HubViewModelPlayback.kt").contains("4K HDR"))
    }
}
