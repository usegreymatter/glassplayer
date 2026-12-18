package com.glassplayer.tv.hub.data

import com.glassplayer.tv.hub.versions.HdrType
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.VersionDisplayCaps
import com.glassplayer.tv.hub.versions.VersionLabels
import com.glassplayer.tv.hub.versions.VersionMapper
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCapsTest {
    @Test
    fun configRefreshReplacesOnlyTheConfigurationFields() {
        val before = DeviceCaps(maxWidth = 3840, maxHeight = 2160, audioPassthrough = setOf("eac3"))
        val after = before.withConfig(density = 2f, smallestWidthDp = 540, fontScale = 1.3f, isRtl = true)
        assertEquals(
            before.copy(density = 2f, smallestWidthDp = 540, fontScale = 1.3f, isRtl = true),
            after
        )
    }

    private val sdr1080 = DeviceCaps(maxWidth = 1920, maxHeight = 1080)
    private val hdr4k = DeviceCaps(maxWidth = 3840, maxHeight = 2160, hdrTypes = setOf(DisplayCapabilities.HDR_TYPE_HDR10))
    private val dv4k = DeviceCaps(
        maxWidth = 3840, maxHeight = 2160,
        hdrTypes = setOf(
            DisplayCapabilities.HDR_TYPE_DOLBY_VISION,
            DisplayCapabilities.HDR_TYPE_HDR10,
            DisplayCapabilities.HDR_TYPE_HDR10_PLUS
        )
    )

    private fun stream(hash: String, res: String, hdr: String?) = ScraperStream(
        infoHash = hash, title = "Movie.$res.${hdr.orEmpty()}", resolution = res, hdrTag = hdr,
        sizeBytes = 20L * 1024 * 1024 * 1024, directUrl = "https://example.invalid/$hash.mkv"
    )

    private val streams = listOf(
        stream("sdr1080", "1080p", null),
        stream("hdr4k", "2160p", "HDR10"),
        stream("dv4k", "2160p", "DV"),
        stream("plus4k", "2160p", "HDR10+")
    )

    private fun rank(device: DeviceCaps) = StreamRanker.rank(
        streams,
        tvSupportsDolbyVision = device.supportsDolbyVision,
        tvSupportsHdr10Plus = device.supportsHdr10Plus,
        caps = device.displayCaps()
    ).map { it.stream.infoHash }

    @Test
    fun sdr1080RanksTheFittingSdrCopyFirst() {
        assertEquals("sdr1080", rank(sdr1080).first())
    }

    @Test
    fun hdr10DisplayRanksHdrFirstAndDvOnlyLast() {
        assertEquals("dv4k", rank(hdr4k).last())
        assertTrue(rank(hdr4k).first() in listOf("hdr4k", "plus4k"))
    }

    @Test
    fun dvProfileRankingEqualsTheD4DisplayProjection() {
        val d4 = StreamRanker.rank(
            streams, tvSupportsDolbyVision = true, tvSupportsHdr10Plus = true,
            caps = DisplayCaps.from(dv4k.hdrTypes, 3840, 2160)
        ).map { it.stream.infoHash }
        assertEquals(d4, rank(dv4k))
        assertEquals("plus4k", rank(dv4k).first())
    }

    @Test
    fun versionScoresAndBadgesPerProfile() {
        fun items(device: DeviceCaps): Map<HdrType, Pair<Int, String?>> {
            val caps = VersionDisplayCaps.from(device)
            return StreamRanker.rank(streams, caps = device.displayCaps())
                .filter { it.stream.resolution == "2160p" }
                .map { VersionMapper.fromRanked(it, caps) }
                .associate { it.hdr to (it.pictureScore to VersionLabels.deviceBadge(it, caps, LabelLang.EN)) }
        }
        val sdr = items(sdr1080)
        val hdr = items(hdr4k)
        val dv = items(dv4k)
        sdr.values.forEach { assertNull(it.second) }
        hdr.values.forEach { assertNull(it.second) }
        assertEquals("Best for this TV", dv.getValue(HdrType.DV).second)
        assertEquals("Best for this TV", dv.getValue(HdrType.HDR10_PLUS).second)
        assertTrue(dv.getValue(HdrType.DV).first > hdr.getValue(HdrType.DV).first)
        assertTrue(hdr.getValue(HdrType.HDR10).first > sdr.getValue(HdrType.HDR10).first)
    }

    @Test
    fun publishKeepsRankingCapsInStep() {
        val before = DeviceCaps.current
        val beforeDisplay = DisplayCaps.current
        try {
            DeviceCaps.publish(sdr1080)
            assertEquals(sdr1080.displayCaps(), DisplayCaps.current)
        } finally {
            DeviceCaps.publish(before)
            DisplayCaps.publish(beforeDisplay)
        }
    }

    /** The activity handles config changes itself (no recreate), so both readers must react to them. */
    @Test
    fun configChangesRefreshTheCachedCaps() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val app = File(root, "com/glassplayer/tv")
        val hook = File(app, "MainActivity.kt").readText().substringAfter("fun onConfigurationChanged(", "")
        assertTrue(hook.substringBefore("\n").contains("DeviceCaps.read(this)"))
        val env = File(app, "hub/versions/VersionsPanel.kt").readText().substringAfter("fun rememberVersionsEnv()")
        assertTrue(env.contains("remember(context, tag, config.fontScale, density, direction)"))
    }

    @Test
    fun onlyDeviceCapsMayAskWhoMadeTheTv() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val who = Regex("Build\\s*\\.\\s*(MANUFACTURER|BRAND)\\b")
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "DeviceCaps.kt" }
            .filter { who.containsMatchIn(it.readText()) }
            .map { it.name }
            .toList()
        assertEquals(emptyList<String>(), offenders)
    }
}
