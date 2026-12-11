package com.glassplayer.tv.hub

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.glassplayer.tv.Media3Engine
import com.glassplayer.tv.hub.data.CinemaClarity
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.HdrMode
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.MediaTrack
import com.glassplayer.tv.formatFriendlyAudioTrack
import com.glassplayer.tv.formatPlainAudioSync
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.ui.HubHomeLayout
import com.glassplayer.tv.hub.ui.HubThemeMode
import com.glassplayer.tv.hub.ui.adaptiveGridColumns
import com.glassplayer.tv.hub.ui.hubThemePalette
import com.glassplayer.tv.hub.ui.resolveEffectiveHomeLayout
import com.glassplayer.tv.hub.ui.resolveEffectiveThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Exhaustive universal device & ICM architecture stress tests for GlassPlayer v4.3.0:
 * 1. Display HDR capability detection & 4x4 user-override truth table
 * 2. CinemaClarity parsing & monotonic sharpening bounds
 * 3. 2 GB low-RAM TV stick OOM memory budget stress sweep
 * 4. 24-hour + out-of-range Auto Day/Night theme sweep
 * 5. Responsive multi-device grid column breakpoints (phone, tablet, foldable, TV, ultrawide)
 * 6. WCAG AA (>= 4.5:1) contrast verification across all 4 HubThemeMode palettes + universal HDR stream ranking
 */
class UniversalDeviceStressTest {

    // =========================================================================
    // Suite 1: HDR Capability Matrix & 4x4 Resolution Truth Table
    // =========================================================================

    @Test
    fun hdrMode_fromKey_handlesCanonicalAliasesCaseWhitespaceAndInvalidInputs() {
        assertEquals(HdrMode.AUTO, HdrMode.fromKey(null))
        assertEquals(HdrMode.AUTO, HdrMode.fromKey(""))
        assertEquals(HdrMode.AUTO, HdrMode.fromKey("   "))
        assertEquals(HdrMode.AUTO, HdrMode.fromKey("auto"))
        assertEquals(HdrMode.AUTO, HdrMode.fromKey("AUTO"))
        assertEquals(HdrMode.AUTO, HdrMode.fromKey("unknown_garbage"))

        assertEquals(HdrMode.HDR10_PLUS, HdrMode.fromKey("hdr10"))
        assertEquals(HdrMode.HDR10_PLUS, HdrMode.fromKey("HDR10_PLUS"))
        assertEquals(HdrMode.HDR10_PLUS, HdrMode.fromKey("  hdr10+  "))
        assertEquals(HdrMode.HDR10_PLUS, HdrMode.fromKey("hdr10plus"))
        assertEquals(HdrMode.HDR10_PLUS, HdrMode.fromKey("hdr"))

        assertEquals(HdrMode.DOLBY_VISION, HdrMode.fromKey("dv"))
        assertEquals(HdrMode.DOLBY_VISION, HdrMode.fromKey("DOLBY_VISION"))
        assertEquals(HdrMode.DOLBY_VISION, HdrMode.fromKey("dolby vision"))
        assertEquals(HdrMode.DOLBY_VISION, HdrMode.fromKey("DolbyVision"))

        assertEquals(HdrMode.SDR, HdrMode.fromKey("sdr"))
        assertEquals(HdrMode.SDR, HdrMode.fromKey("SDR"))
    }

    @Test
    fun detectHdrSupport_classifiesAllDisplayCapabilityCombinations() {
        assertEquals(HdrMode.SDR, DisplayCapabilities.detectHdrSupport(null))
        assertEquals(HdrMode.SDR, DisplayCapabilities.detectHdrSupport(intArrayOf()))
        assertEquals(HdrMode.SDR, DisplayCapabilities.detectHdrSupport(intArrayOf(99, -1, 0)))

        assertEquals(
            HdrMode.HDR10_PLUS,
            DisplayCapabilities.detectHdrSupport(intArrayOf(DisplayCapabilities.HDR_TYPE_HDR10))
        )
        assertEquals(
            HdrMode.HDR10_PLUS,
            DisplayCapabilities.detectHdrSupport(intArrayOf(DisplayCapabilities.HDR_TYPE_HLG))
        )
        assertEquals(
            HdrMode.HDR10_PLUS,
            DisplayCapabilities.detectHdrSupport(intArrayOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS))
        )
        assertEquals(
            HdrMode.HDR10_PLUS,
            DisplayCapabilities.detectHdrSupport(
                intArrayOf(
                    DisplayCapabilities.HDR_TYPE_HDR10,
                    DisplayCapabilities.HDR_TYPE_HLG,
                    DisplayCapabilities.HDR_TYPE_HDR10_PLUS
                )
            )
        )
        assertEquals(
            HdrMode.DOLBY_VISION,
            DisplayCapabilities.detectHdrSupport(intArrayOf(DisplayCapabilities.HDR_TYPE_DOLBY_VISION))
        )
        assertEquals(
            HdrMode.DOLBY_VISION,
            DisplayCapabilities.detectHdrSupport(
                intArrayOf(
                    DisplayCapabilities.HDR_TYPE_HDR10_PLUS,
                    DisplayCapabilities.HDR_TYPE_HDR10,
                    DisplayCapabilities.HDR_TYPE_DOLBY_VISION
                )
            )
        )
    }

    @Test
    fun resolveDolbyVisionSupport_exhaustiveFourByFourMatrix() {
        for (detected in HdrMode.entries) {
            assertTrue(
                "Explicit DOLBY_VISION user override must enable DV when detected=$detected",
                DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.DOLBY_VISION, detected)
            )
            assertFalse(
                "Explicit HDR10_PLUS user override must disable DV when detected=$detected",
                DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.HDR10_PLUS, detected)
            )
            assertFalse(
                "Explicit SDR user override must disable DV when detected=$detected",
                DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.SDR, detected)
            )
            assertEquals(
                "AUTO must enable DV iff detected == DOLBY_VISION (detected=$detected)",
                detected == HdrMode.DOLBY_VISION,
                DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.AUTO, detected)
            )
        }
    }

    // =========================================================================
    // Suite 2: CinemaClarity Parsing & Sharpen Bounds
    // =========================================================================

    @Test
    fun cinemaClarity_parsesKeysSafelyAndMaintainsMonotonicSharpenBounds() {
        assertEquals(CinemaClarity.SUBTLE, CinemaClarity.fromKey(null))
        assertEquals(CinemaClarity.SUBTLE, CinemaClarity.fromKey(""))
        assertEquals(CinemaClarity.SUBTLE, CinemaClarity.fromKey("invalid"))
        assertEquals(CinemaClarity.OFF, CinemaClarity.fromKey("off"))
        assertEquals(CinemaClarity.OFF, CinemaClarity.fromKey("  OFF "))
        assertEquals(CinemaClarity.SUBTLE, CinemaClarity.fromKey("subtle"))
        assertEquals(CinemaClarity.CRISP, CinemaClarity.fromKey("crisp"))
        assertEquals(CinemaClarity.CRISP, CinemaClarity.fromKey("CRISP"))

        assertEquals(0.0, CinemaClarity.OFF.sharpenValue, 1e-6)
        assertTrue(CinemaClarity.OFF.sharpenValue < CinemaClarity.SUBTLE.sharpenValue)
        assertTrue(CinemaClarity.SUBTLE.sharpenValue < CinemaClarity.CRISP.sharpenValue)
        assertTrue(CinemaClarity.CRISP.sharpenValue <= 1.0)

        // HubCredentials universal defaults
        val defaults = HubCredentials()
        assertEquals("auto", defaults.hdrMode)
        assertEquals("subtle", defaults.cinemaClarity)
        assertFalse(defaults.autoDayNightTheme)
    }

    // =========================================================================
    // Suite 3: 2 GB Low-RAM TV Stick OOM Memory Budget Stress Sweep
    // =========================================================================

    @Test
    fun computeMemoryBudget_protectsLowRamSticksAndScalesMonotonically() {
        val mib = 1024L * 1024L

        // Any low-RAM device (even if largeHeap reports 512 MB) MUST stay in Compact tier
        for (reportedHeapMb in listOf(-64, 0, 64, 128, 192, 256, 384, 512, 1024)) {
            val lowRamBudget = DisplayCapabilities.computeMemoryBudget(
                maxHeapMb = reportedHeapMb,
                isLowRamDevice = true
            )
            assertEquals("Compact", lowRamBudget.tierLabel)
            assertEquals(24L * mib, lowRamBudget.coilMemBytes)
            assertEquals(96, lowRamBudget.mpvDemuxerMiB)
            val totalMiB = (lowRamBudget.coilMemBytes / mib) + lowRamBudget.mpvDemuxerMiB
            assertTrue(
                "2 GB low-RAM stick combined cache ($totalMiB MiB) must stay <= 128 MiB",
                totalMiB <= 128L
            )
        }

        // Exact tier boundaries on non-low-RAM devices
        val compact = DisplayCapabilities.computeMemoryBudget(maxHeapMb = 192, isLowRamDevice = false)
        val standardLow = DisplayCapabilities.computeMemoryBudget(maxHeapMb = 193, isLowRamDevice = false)
        val standardHigh = DisplayCapabilities.computeMemoryBudget(maxHeapMb = 384, isLowRamDevice = false)
        val high = DisplayCapabilities.computeMemoryBudget(maxHeapMb = 385, isLowRamDevice = false)

        assertEquals("Compact", compact.tierLabel)
        assertEquals("Standard", standardLow.tierLabel)
        assertEquals("Standard", standardHigh.tierLabel)
        assertEquals("High", high.tierLabel)

        assertTrue(compact.coilMemBytes < standardLow.coilMemBytes)
        assertTrue(standardHigh.coilMemBytes < high.coilMemBytes)
        assertTrue(compact.mpvDemuxerMiB < standardLow.mpvDemuxerMiB)
        assertTrue(standardHigh.mpvDemuxerMiB < high.mpvDemuxerMiB)

        // Monotonic stress sweep across 0..2048 MB
        var prevCoil = 0L
        var prevDemux = 0
        for (heapMb in 0..2048 step 16) {
            val budget = DisplayCapabilities.computeMemoryBudget(heapMb, isLowRamDevice = false)
            assertTrue("Coil cache must be non-decreasing at $heapMb MB", budget.coilMemBytes >= prevCoil)
            assertTrue("MPV demuxer must be non-decreasing at $heapMb MB", budget.mpvDemuxerMiB >= prevDemux)
            assertTrue("Coil cache must stay <= 64 MiB at $heapMb MB", budget.coilMemBytes <= 64L * mib)
            assertTrue("MPV demuxer must stay <= 320 MiB at $heapMb MB", budget.mpvDemuxerMiB <= 320)
            prevCoil = budget.coilMemBytes
            prevDemux = budget.mpvDemuxerMiB
        }
    }

    // =========================================================================
    // Suite 4: 24-Hour + Out-of-Range Auto Day/Night Theme Sweep
    // =========================================================================

    @Test
    fun resolveEffectiveThemeMode_exhaustive24HourAndOutOfRangeSweep() {
        for (selected in HubThemeMode.entries) {
            // When autoDayNight is disabled, selected theme is always preserved verbatim
            for (hour in -25..48) {
                assertEquals(
                    selected,
                    resolveEffectiveThemeMode(selected = selected, autoDayNight = false, hourOfDay = hour)
                )
            }

            // When autoDayNight is enabled:
            // - Hours 7..17 -> DAYLIGHT_PAPER
            // - Hours 0..6 and 18..23 -> PURE_OLED if selected was DAYLIGHT_PAPER, else selected dark theme
            val expectedNight = if (selected == HubThemeMode.DAYLIGHT_PAPER) HubThemeMode.PURE_OLED else selected
            for (hour in 0..23) {
                val expected = if (hour in 7..17) HubThemeMode.DAYLIGHT_PAPER else expectedNight
                assertEquals(
                    "Mismatch for selected=$selected at hour=$hour",
                    expected,
                    resolveEffectiveThemeMode(selected = selected, autoDayNight = true, hourOfDay = hour)
                )
            }

            // Out-of-range hour wraparound safety (never crashes, normalizes mod 24)
            assertEquals(expectedNight, resolveEffectiveThemeMode(selected, autoDayNight = true, hourOfDay = -1)) // 23
            assertEquals(HubThemeMode.DAYLIGHT_PAPER, resolveEffectiveThemeMode(selected, autoDayNight = true, hourOfDay = 31)) // 7
            assertEquals(expectedNight, resolveEffectiveThemeMode(selected, autoDayNight = true, hourOfDay = 24)) // 0
            assertEquals(expectedNight, resolveEffectiveThemeMode(selected, autoDayNight = true, hourOfDay = -18)) // 6
        }
    }

    // =========================================================================
    // Suite 5: Responsive Multi-Device Grid Breakpoints
    // =========================================================================

    @Test
    fun adaptiveGridColumns_respectsBreakpointsAndIsMonotonicAcrossAllDeviceWidths() {
        // Phone / compact portrait & landscape (< 600dp)
        assertEquals(3, adaptiveGridColumns(-100))
        assertEquals(3, adaptiveGridColumns(0))
        assertEquals(3, adaptiveGridColumns(320))
        assertEquals(3, adaptiveGridColumns(360))
        assertEquals(3, adaptiveGridColumns(412))
        assertEquals(3, adaptiveGridColumns(599))

        // Tablet / foldable unfolded (600..899dp)
        assertEquals(4, adaptiveGridColumns(600))
        assertEquals(4, adaptiveGridColumns(720))
        assertEquals(4, adaptiveGridColumns(840))
        assertEquals(4, adaptiveGridColumns(899))

        // TV / Desktop / Ultrawide (>= 900dp)
        assertEquals(5, adaptiveGridColumns(900))
        assertEquals(5, adaptiveGridColumns(960))
        assertEquals(5, adaptiveGridColumns(1280))
        assertEquals(5, adaptiveGridColumns(1920))
        assertEquals(5, adaptiveGridColumns(3840))

        // Monotonicity sweep across 0..2000dp
        var prevCols = 3
        for (widthDp in 0..2000) {
            val cols = adaptiveGridColumns(widthDp)
            assertTrue("Columns must be in 3..5 at ${widthDp}dp", cols in 3..5)
            assertTrue("Columns must be monotonic non-decreasing at ${widthDp}dp", cols >= prevCols)
            prevCols = cols
        }
    }

    @Test
    fun resolveEffectiveHomeLayout_adaptsCompactPhonesToTopBarAndRespectsTvTabletChoice() {
        // Portrait phones & narrow split-screen (< 600dp) always use Top Bar so nav never crowds posters
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.LEFT_RAIL, 360))
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.LEFT_RAIL, 412))
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.TOP_BAR, 412))

        // Tablets, foldables unfolded, landscape phones, and TVs (>= 600dp) honor user choice
        assertEquals(HubHomeLayout.LEFT_RAIL, resolveEffectiveHomeLayout(HubHomeLayout.LEFT_RAIL, 600))
        assertEquals(HubHomeLayout.LEFT_RAIL, resolveEffectiveHomeLayout(HubHomeLayout.LEFT_RAIL, 960))
        assertEquals(HubHomeLayout.TOP_BAR, resolveEffectiveHomeLayout(HubHomeLayout.TOP_BAR, 1920))
    }

    @Test
    fun formatFriendlyAudioTrack_translatesTechnicalCodecsToPlainEnglish() {
        val atmos = formatFriendlyAudioTrack(MediaTrack(id = 1, type = "audio", lang = "eng", title = "TrueHD Atmos", codec = "truehd", channels = 8, selected = true))
        assertEquals("English · Cinema Surround (Dolby Atmos)", atmos.first)
        assertTrue(atmos.second.contains("Best Quality"))

        val surround = formatFriendlyAudioTrack(MediaTrack(id = 2, type = "audio", lang = "en", title = "", codec = "eac3", channels = 6, selected = false))
        assertEquals("English · Home Theater Surround (5.1)", surround.first)

        val stereo = formatFriendlyAudioTrack(MediaTrack(id = 3, type = "audio", lang = "ara", title = "", codec = "aac", channels = 2, selected = false))
        assertEquals("Arabic · Clear Stereo (2.0)", stereo.first)

        // 2-channel Dolby/EAC3 must display as Clear Stereo (2.0), never Home Theater Surround
        val dolbyStereo = formatFriendlyAudioTrack(MediaTrack(id = 4, type = "audio", lang = "en", title = "", codec = "eac3", channels = 2, selected = false))
        assertEquals("English · Clear Stereo (2.0)", dolbyStereo.first)
    }

    @Test
    fun formatPlainAudioSync_explainsDirectionWithoutPlusMinusConfusion() {
        assertEquals("In Sync (0 ms)", formatPlainAudioSync(0.0))
        assertEquals("Shifted 150ms later (fixes early sound)", formatPlainAudioSync(0.15))
        assertEquals("Shifted 100ms earlier (fixes late sound)", formatPlainAudioSync(-0.10))
    }

    @Test
    fun streamRanker_prefersBalanced4kSurroundOver4kStereoOr1080pAtmos() {
        val balanced4k = ScraperStream(
            title = "Movie.2024.2160p.WEB-DL.HDR10.DDP5.1.Atmos.ENG",
            infoHash = "1111111111111111111111111111111111111111",
            resolution = "2160p",
            hdrTag = "HDR10",
            audioTag = "Atmos",
            sizeBytes = 12_000_000_000L
        )
        val stereo4k = ScraperStream(
            title = "Movie.2024.2160p.WEB-DL.HDR10.AAC2.0.Stereo.ENG",
            infoHash = "2222222222222222222222222222222222222222",
            resolution = "2160p",
            hdrTag = "HDR10",
            audioTag = "AAC",
            sizeBytes = 12_000_000_000L
        )
        val atmos1080p = ScraperStream(
            title = "Movie.2024.1080p.BluRay.TrueHD.Atmos.ENG",
            infoHash = "3333333333333333333333333333333333333333",
            resolution = "1080p",
            hdrTag = null,
            audioTag = "Atmos",
            sizeBytes = 14_000_000_000L
        )
        val ranked = StreamRanker.rank(listOf(stereo4k, atmos1080p, balanced4k))
        assertEquals(balanced4k.infoHash, ranked.first().stream.infoHash)
        assertTrue(ranked.first().score > StreamRanker.scoreStream(stereo4k).score + 15)
    }

    // =========================================================================
    // Suite 6: WCAG AA (>= 4.5:1) Contrast & Universal HDR Ranking Regression
    // =========================================================================

    @Test
    fun allThemePalettes_meetWcagAaContrastOnCanvasSurfaceAndFocus() {
        for (mode in HubThemeMode.entries) {
            val p = hubThemePalette(mode)

            val primaryOnCanvas = wcagContrastRatio(p.textPrimary, p.canvas)
            val primaryOnSurface = wcagContrastRatio(p.textPrimary, p.surface)
            val secondaryOnCanvas = wcagContrastRatio(p.textSecondary, p.canvas)
            val secondaryOnSurface = wcagContrastRatio(p.textSecondary, p.surface)
            val mutedOnCanvas = wcagContrastRatio(p.textMuted, p.canvas)
            val mutedOnSurface = wcagContrastRatio(p.textMuted, p.surface)
            val focusContrast = wcagContrastRatio(p.focusText, p.focusFill)

            assertTrue("$mode textPrimary on canvas contrast=$primaryOnCanvas < 4.5", primaryOnCanvas >= 4.5)
            assertTrue("$mode textPrimary on surface contrast=$primaryOnSurface < 4.5", primaryOnSurface >= 4.5)
            assertTrue("$mode textSecondary on canvas contrast=$secondaryOnCanvas < 4.5", secondaryOnCanvas >= 4.5)
            assertTrue("$mode textSecondary on surface contrast=$secondaryOnSurface < 4.5", secondaryOnSurface >= 4.5)
            assertTrue("$mode textMuted on canvas contrast=$mutedOnCanvas < 4.5", mutedOnCanvas >= 4.5)
            assertTrue("$mode textMuted on surface contrast=$mutedOnSurface < 4.5", mutedOnSurface >= 4.5)
            assertTrue("$mode focusText on focusFill contrast=$focusContrast < 4.5", focusContrast >= 4.5)
        }
    }

    @Test
    fun streamRanker_respectsResolvedDolbyVisionCapabilityFromDisplayCapabilities() {
        val dvOnly = ScraperStream(
            source = "Torrentio",
            title = "Dune.2021.2160p.WEB-DL.DV.DDP5.1.Atmos.ENG",
            infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            resolution = "2160p",
            hdrTag = "DV",
            audioTag = "Atmos",
            sizeBytes = 25_000_000_000L
        )
        val hdr10Plus = ScraperStream(
            source = "Torrentio",
            title = "Dune.2021.2160p.WEB-DL.HDR10+.DDP5.1.Atmos.ENG",
            infoHash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            resolution = "2160p",
            hdrTag = "HDR10+",
            audioTag = "Atmos",
            sizeBytes = 25_000_000_000L
        )

        // HDR10+-only display in AUTO mode -> DV-only penalized below HDR10+
        val hdr10Display = DisplayCapabilities.detectHdrSupport(intArrayOf(DisplayCapabilities.HDR_TYPE_HDR10_PLUS))
        val dvEnabledOnHdr10 = DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.AUTO, hdr10Display)
        assertFalse(dvEnabledOnHdr10)
        val rankedHdr10 = StreamRanker.rank(listOf(dvOnly, hdr10Plus), tvSupportsDolbyVision = dvEnabledOnHdr10)
        assertEquals(hdr10Plus.infoHash, rankedHdr10.first().stream.infoHash)
        assertTrue(rankedHdr10.last().score < rankedHdr10.first().score - 100)

        // Dolby Vision display in AUTO mode -> DV-only receives positive HDR bonus (not -100 penalty)
        val dvDisplay = DisplayCapabilities.detectHdrSupport(intArrayOf(DisplayCapabilities.HDR_TYPE_DOLBY_VISION))
        val dvEnabledOnDv = DisplayCapabilities.resolveDolbyVisionSupport(HdrMode.AUTO, dvDisplay)
        assertTrue(dvEnabledOnDv)
        val scoredDv = StreamRanker.scoreStream(dvOnly, tvSupportsDolbyVision = dvEnabledOnDv)
        assertTrue("DV stream on DV display must not receive DV-only penalty (score=${scoredDv.score})", scoredDv.score > 80)
    }

    // =========================================================================
    // WCAG 2.1 Relative Luminance & Contrast Helpers
    // =========================================================================

    private fun wcagContrastRatio(foreground: Color, background: Color): Double {
        val opaqueBg = if (background.alpha < 1f) background.compositeOver(Color.Black) else background
        val compositedFg = if (foreground.alpha < 1f) foreground.compositeOver(opaqueBg) else foreground
        val l1 = relativeLuminance(compositedFg)
        val l2 = relativeLuminance(opaqueBg)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble().coerceIn(0.0, 1.0)
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }
}
