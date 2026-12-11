package com.glassplayer.tv.hub

import android.media.AudioDeviceInfo
import com.glassplayer.tv.AudioOutputType
import com.glassplayer.tv.AudioSyncHelper
import com.glassplayer.tv.EngineHandoff
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for v4.8.0 Dual-Stream Audio Merge & Smart Per-Output Audio Auto-Sync.
 */
class DualStreamAndAudioSyncTest {

    // ---- AudioSyncHelper.computeTapSyncDeltaMs ----

    @Test
    fun computeTapSyncDeltaMs_lateSoundProducesNegativeShift() {
        // User saw lips at 1000ms, heard sound at 1150ms -> sound is 150ms late -> shift -150ms
        assertEquals(-150, AudioSyncHelper.computeTapSyncDeltaMs(visualTapMs = 1000L, audioTapMs = 1150L))
    }

    @Test
    fun computeTapSyncDeltaMs_earlySoundProducesPositiveShift() {
        // User heard sound at 1000ms, saw lips at 1200ms -> sound is 200ms early -> shift +200ms
        assertEquals(200, AudioSyncHelper.computeTapSyncDeltaMs(visualTapMs = 1200L, audioTapMs = 1000L))
    }

    @Test
    fun computeTapSyncDeltaMs_roundsToNearest25ms() {
        assertEquals(0, AudioSyncHelper.computeTapSyncDeltaMs(1000L, 1000L))
        assertEquals(-150, AudioSyncHelper.computeTapSyncDeltaMs(1000L, 1138L))
        assertEquals(-100, AudioSyncHelper.computeTapSyncDeltaMs(1000L, 1112L))
        assertEquals(150, AudioSyncHelper.computeTapSyncDeltaMs(1138L, 1000L))
        assertEquals(100, AudioSyncHelper.computeTapSyncDeltaMs(1112L, 1000L))
        assertEquals(0, AudioSyncHelper.computeTapSyncDeltaMs(1010L, 1000L))
    }

    @Test
    fun computeTapSyncDeltaMs_clampsToPlusMinus5000ms() {
        assertEquals(-5000, AudioSyncHelper.computeTapSyncDeltaMs(visualTapMs = 1000L, audioTapMs = 15000L))
        assertEquals(5000, AudioSyncHelper.computeTapSyncDeltaMs(visualTapMs = 20000L, audioTapMs = 1000L))
    }

    // ---- AudioSyncHelper.formatAutoSyncBadge ----

    @Test
    fun formatAutoSyncBadge_zeroDelayShowsInSync() {
        assertEquals(
            "TV Speakers · In Sync",
            AudioSyncHelper.formatAutoSyncBadge(AudioOutputType.TV_SPEAKERS, 0)
        )
        assertEquals(
            "Bluetooth · In Sync",
            AudioSyncHelper.formatAutoSyncBadge(AudioOutputType.BLUETOOTH, 0)
        )
    }

    @Test
    fun formatAutoSyncBadge_nonZeroDelayShowsDirectionAndOutput() {
        assertEquals(
            "Auto-saved for Bluetooth (150ms earlier)",
            AudioSyncHelper.formatAutoSyncBadge(AudioOutputType.BLUETOOTH, -150)
        )
        assertEquals(
            "Auto-saved for Soundbar / HDMI (80ms later)",
            AudioSyncHelper.formatAutoSyncBadge(AudioOutputType.HDMI_AVR, 80)
        )
    }

    @Test
    fun classifyOutputDeviceTypes_respectsPriorityOrder() {
        assertEquals(
            AudioOutputType.BLUETOOTH,
            AudioSyncHelper.classifyOutputDeviceTypes(
                listOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            )
        )
        assertEquals(
            AudioOutputType.HDMI_AVR,
            AudioSyncHelper.classifyOutputDeviceTypes(
                listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_HDMI_ARC)
            )
        )
        assertEquals(
            AudioOutputType.TV_SPEAKERS,
            AudioSyncHelper.classifyOutputDeviceTypes(emptyList())
        )
    }

    // ---- StreamRanker.isEditionMismatch ----

    @Test
    fun isEditionMismatch_detectsDirectorsCutVsTheatrical() {
        assertTrue(
            StreamRanker.isEditionMismatch(
                "Kingdom.of.Heaven.2005.Directors.Cut.2160p.BluRay.Atmos",
                "Kingdom.of.Heaven.2005.Theatrical.2160p.BluRay.DDP5.1"
            )
        )
        assertTrue(
            StreamRanker.isEditionMismatch(
                "Lord.of.the.Rings.2001.Extended.2160p.REMUX",
                "Lord.of.the.Rings.2001.2160p.WEB-DL"
            )
        )
    }

    @Test
    fun isEditionMismatch_sameCutReturnsFalse() {
        assertFalse(
            StreamRanker.isEditionMismatch(
                "Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1",
                "Dune.Part.Two.2024.1080p.BluRay.TrueHD.Atmos"
            )
        )
        assertFalse(
            StreamRanker.isEditionMismatch(
                "Blade.Runner.1982.Director's.Cut.2160p.DV",
                "Blade.Runner.1982.Directors.Cut.1080p.Atmos"
            )
        )
    }

    // ---- StreamRanker.findBestAudioUpgradeCandidates ----

    @Test
    fun findBestAudioUpgradeCandidates_prefersSameCutAtmosAnd51OverStereoAndExcludesActive() {
        val active = ScraperStream(
            infoHash = "hash-active",
            title = "Interstellar.2014.2160p.WEB-DL.AAC.2.0",
            audioTag = "AAC 2.0",
            sizeBytes = 12_000_000_000L
        )
        val sameCutAtmos = ScraperStream(
            infoHash = "hash-atmos",
            title = "[RD+] Interstellar.2014.1080p.BluRay.TrueHD.Atmos",
            audioTag = "Atmos",
            sizeBytes = 8_000_000_000L
        )
        val sameCutDdp51 = ScraperStream(
            infoHash = "hash-ddp51",
            title = "[RD+] Interstellar.2014.1080p.WEB-DL.DDP5.1",
            audioTag = "DDP5.1",
            sizeBytes = 4_000_000_000L
        )
        val differentCutAtmos = ScraperStream(
            infoHash = "hash-imax-atmos",
            title = "[RD+] Interstellar.2014.IMAX.2160p.BluRay.Atmos",
            audioTag = "Atmos",
            sizeBytes = 20_000_000_000L
        )
        val stereoOnly = ScraperStream(
            infoHash = "hash-stereo",
            title = "Interstellar.2014.1080p.WEB-DL.AAC.2.0",
            audioTag = "Stereo",
            sizeBytes = 2_000_000_000L
        )
        val camRip = ScraperStream(
            infoHash = "hash-cam",
            title = "Interstellar.2014.HDCAM.Atmos",
            audioTag = "Atmos",
            sizeBytes = 1_500_000_000L
        )

        val candidates = StreamRanker.findBestAudioUpgradeCandidates(
            activeStream = active,
            allStreams = listOf(active, stereoOnly, differentCutAtmos, sameCutDdp51, camRip, sameCutAtmos),
            limit = 5
        )

        // Active stream, equal-tier stereo, and CAM must be excluded
        assertTrue(candidates.none { it.infoHash == active.infoHash })
        assertTrue(candidates.none { it.infoHash == stereoOnly.infoHash })
        assertTrue(candidates.none { it.infoHash == camRip.infoHash })

        // Ordering: same-cut Atmos first, then same-cut DDP5.1, then different-cut IMAX Atmos
        assertEquals(
            listOf("hash-atmos", "hash-ddp51", "hash-imax-atmos"),
            candidates.map { it.infoHash }
        )

        assertEquals(
            "Cinema Surround (Dolby Atmos) · Same cut",
            StreamRanker.formatAudioUpgradeLabel(sameCutAtmos, active.title)
        )
        assertTrue(
            StreamRanker.formatAudioUpgradeLabel(differentCutAtmos, active.title)
                .contains("Different cut (may need sync)")
        )
    }

    // ---- MediaRequest & EngineHandoff externalAudioUrl / externalAudioLabel ----

    @Test
    fun mediaRequestAndEngineHandoff_externalAudioDefaultsAndPropagation() {
        val defaultReq = MediaRequest(url = "https://example.com/video.mkv", title = "Movie")
        assertNull(defaultReq.externalAudioUrl)
        assertNull(defaultReq.externalAudioLabel)

        val upgradedReq = defaultReq.copy(
            externalAudioUrl = "https://example.com/audio.mkv",
            externalAudioLabel = "Cinema Surround (Dolby Atmos) · Same cut"
        )
        assertEquals("https://example.com/audio.mkv", upgradedReq.externalAudioUrl)
        assertEquals("Cinema Surround (Dolby Atmos) · Same cut", upgradedReq.externalAudioLabel)

        val defaultHandoff = EngineHandoff()
        assertNull(defaultHandoff.externalAudioUrl)
        assertNull(defaultHandoff.externalAudioLabel)

        val propagatedHandoff = defaultHandoff.copy(
            positionMs = 42_000L,
            audioDelaySec = -0.15,
            externalAudioUrl = upgradedReq.externalAudioUrl,
            externalAudioLabel = upgradedReq.externalAudioLabel
        )
        assertEquals(42_000L, propagatedHandoff.positionMs)
        assertEquals(-0.15, propagatedHandoff.audioDelaySec, 0.0001)
        assertEquals("https://example.com/audio.mkv", propagatedHandoff.externalAudioUrl)
        assertEquals("Cinema Surround (Dolby Atmos) · Same cut", propagatedHandoff.externalAudioLabel)
    }

    @Test
    fun findBestAudioUpgradeCandidates_prefersLightweightAudioDonorAtSameTier() {
        val active = ScraperStream(
            infoHash = "hash-active-4k",
            title = "Dune.Part.Two.2024.2160p.DV.HDR.AAC.2.0",
            audioTag = "AAC 2.0",
            sizeBytes = 24L * 1024 * 1024 * 1024
        )
        val giantRemuxAtmos = ScraperStream(
            infoHash = "hash-giant-remux",
            title = "Dune.Part.Two.2024.2160p.UHD.BluRay.REMUX.TrueHD.Atmos",
            audioTag = "Atmos",
            sizeBytes = 68L * 1024 * 1024 * 1024
        )
        val lightWebDlAtmos = ScraperStream(
            infoHash = "hash-light-webdl",
            title = "Dune.Part.Two.2024.1080p.WEB-DL.DDP5.1.Atmos",
            audioTag = "Atmos",
            sizeBytes = 4L * 1024 * 1024 * 1024
        )

        val candidates = StreamRanker.findBestAudioUpgradeCandidates(
            activeStream = active,
            allStreams = listOf(active, giantRemuxAtmos, lightWebDlAtmos),
            limit = 5
        )
        assertEquals(listOf("hash-light-webdl", "hash-giant-remux"), candidates.map { it.infoHash })
    }
}
