package com.glassplayer.tv.hub

import com.glassplayer.tv.PlayerPrefs
import com.glassplayer.tv.hub.data.FamilySkipEngine
import com.glassplayer.tv.hub.data.FamilySkipRange
import com.glassplayer.tv.hub.data.LanConfigHtmlPages
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.SkipAction
import com.glassplayer.tv.hub.data.SkipCategory
import com.glassplayer.tv.hub.data.WatchPartyClient
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.ui.HubViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.net.InetAddress
import java.nio.file.Files

class V731RedTeamRegressionTest {

    private fun readSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/java/$relativePath"),
            File("app/src/main/java/$relativePath")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun familySkipEngine_prioritizesSkipOverOverlappingMute() {
        val ranges = listOf(
            FamilySkipRange(
                startSec = 100.0,
                endSec = 120.0,
                category = SkipCategory.PROFANITY,
                action = SkipAction.MUTE,
                label = "Profanity"
            ),
            FamilySkipRange(
                startSec = 105.0,
                endSec = 115.0,
                category = SkipCategory.NUDITY,
                action = SkipAction.SKIP,
                label = "Nudity"
            )
        )
        val enabled = setOf(SkipCategory.PROFANITY, SkipCategory.NUDITY)

        // At 102s only MUTE is active
        val muteOnly = FamilySkipEngine.findActiveRange(102.0, ranges, enabled)
        assertNotNull(muteOnly)
        assertEquals(SkipAction.MUTE, muteOnly!!.action)

        // At 110s both MUTE and SKIP overlap -> SKIP must win even though MUTE came first
        val overlap = FamilySkipEngine.findActiveRange(110.0, ranges, enabled)
        assertNotNull(overlap)
        assertEquals(SkipAction.SKIP, overlap!!.action)
        assertEquals(115.0, overlap.endSec, 0.001)
    }

    @Test
    fun familySkipEngine_mergesContiguousAndOverlappingSkipRangesToPreventLoop() {
        val ranges = listOf(
            FamilySkipRange(10.0, 20.0, SkipCategory.NUDITY, SkipAction.SKIP, "Part 1"),
            FamilySkipRange(20.2, 35.0, SkipCategory.SEX, SkipAction.SKIP, "Part 2"),
            FamilySkipRange(32.0, 45.0, SkipCategory.GORE, SkipAction.SKIP, "Part 3"),
            FamilySkipRange(60.0, 70.0, SkipCategory.NUDITY, SkipAction.SKIP, "Separate")
        )
        val enabled = setOf(SkipCategory.NUDITY, SkipCategory.SEX, SkipCategory.GORE)

        val merged = FamilySkipEngine.mergeOverlappingSkipRanges(ranges)
        assertEquals(2, merged.size)
        assertEquals(10.0, merged[0].startSec, 0.001)
        assertEquals(45.0, merged[0].endSec, 0.001)
        assertEquals(60.0, merged[1].startSec, 0.001)
        assertEquals(70.0, merged[1].endSec, 0.001)

        // Finding active range at 15s returns the coalesced block ending at 45s
        val active = FamilySkipEngine.findActiveRange(15.0, ranges, enabled)
        assertNotNull(active)
        assertEquals(45.0, active!!.endSec, 0.001)

        // Jumping to active.endSec cleanly exits with no active range (no ping-pong loop)
        assertNull(FamilySkipEngine.findActiveRange(active.endSec, ranges, enabled))
    }

    @Test
    fun lanConfigHtmlPages_statusLabelEscapesHtmlMetacharacters() {
        val label = LanConfigHtmlPages.statusLabel("abcd<!--")
        assertTrue("Expected escaped '<' (&lt;) in: $label", label.contains("&lt;!--"))
        assertFalse("Raw '<' must never appear in statusLabel: $label", label.contains("<"))
    }

    @Test
    fun lanConfigServer_isPrivateOrReservedAddressBlocksPrivateAndAllowsPublic() {
        val blocked = listOf(
            "127.0.0.1",
            "192.168.1.1",
            "169.254.169.254",
            "10.0.0.1",
            "::1",
            "fc00::1"
        )
        for (ip in blocked) {
            val addr = InetAddress.getByName(ip)
            assertTrue(
                "Expected $ip to be blocked as private/reserved",
                LanConfigServer.isPrivateOrReservedAddress(addr)
            )
        }

        val publicAddr = InetAddress.getByName("8.8.8.8")
        assertFalse(
            "Expected 8.8.8.8 to be allowed as public",
            LanConfigServer.isPrivateOrReservedAddress(publicAddr)
        )
    }

    @Test
    fun hubViewModel_isMetaHiddenMatchesWatchProgressStoreHideItemColonKey() {
        val tempDir = Files.createTempDirectory("gp-v731-hidden-test").toFile()
        try {
            val store = WatchProgressStore(tempDir)
            val hiddenMovie = MediaItemMeta(tmdbId = 603, mediaType = "movie", title = "The Matrix")
            val hiddenShow = MediaItemMeta(tmdbId = 1396, mediaType = "tv", title = "Breaking Bad")
            val visibleMovie = MediaItemMeta(tmdbId = 157336, mediaType = "movie", title = "Interstellar")

            store.hideItem(603, "movie")
            store.hideItem(1396, "TV")
            val hiddenKeys = store.getHiddenKeys()

            assertTrue("Expected colon key movie:603 in $hiddenKeys", "movie:603" in hiddenKeys)
            assertTrue("Expected colon key tv:1396 in $hiddenKeys", "tv:1396" in hiddenKeys)
            assertTrue(HubViewModel.isMetaHidden(hiddenMovie, hiddenKeys))
            assertTrue(HubViewModel.isMetaHidden(hiddenShow, hiddenKeys))
            assertFalse(HubViewModel.isMetaHidden(visibleMovie, hiddenKeys))

            store.unhideItem(603, "movie")
            assertFalse(HubViewModel.isMetaHidden(hiddenMovie, store.getHiddenKeys()))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun playerPrefs_audioLanguageCodesIncludeGermanJapaneseKorean() {
        assertTrue("de" in PlayerPrefs.AUDIO_LANGUAGE_CODES)
        assertTrue("ja" in PlayerPrefs.AUDIO_LANGUAGE_CODES)
        assertTrue("ko" in PlayerPrefs.AUDIO_LANGUAGE_CODES)
    }

    @Test
    fun watchPartyClient_readBoundedLineEnforcesHardCharCap() {
        val normalReader = StringReader("{\"event\":\"message\"}\nsecond\n")
        assertEquals("{\"event\":\"message\"}", WatchPartyClient.readBoundedLine(normalReader, 64))
        assertEquals("second", WatchPartyClient.readBoundedLine(normalReader, 64))
        assertNull(WatchPartyClient.readBoundedLine(normalReader, 64))

        val oversized = StringReader("x".repeat(200) + "\n")
        try {
            WatchPartyClient.readBoundedLine(oversized, 64)
            fail("Expected IOException for oversized WatchParty NDJSON line")
        } catch (_: IOException) {
            // Expected
        }
    }

    @Test
    fun sourceInvariants_v731HardeningGuardsPresent() {
        val overlaySrc = readSource("com/glassplayer/tv/MinimalGlassOverlay.kt")
        assertTrue(
            "MinimalGlassOverlay.kt must use awaitFirstDown(requireUnconsumed = true)",
            overlaySrc.contains("awaitFirstDown(requireUnconsumed = true)")
        )

        val lanServerSrc = readSource("com/glassplayer/tv/hub/data/LanConfigServer.kt")
        assertTrue(
            "LanConfigServer.kt must use bounded ArrayBlockingQueue for client executor",
            lanServerSrc.contains("ArrayBlockingQueue")
        )

        val runtimeEffectsSrc = readSource("com/glassplayer/tv/PlayerRuntimeEffects.kt")
        assertTrue(
            "PlayerRuntimeEffects.kt must disable HTTP redirects on skip-list fetches",
            runtimeEffectsSrc.contains("followRedirects(false)")
        )
        assertTrue(
            "PlayerRuntimeEffects.kt must enforce bounded skip-list body read",
            runtimeEffectsSrc.contains("FAMILY_SKIP_MAX_BODY_BYTES") &&
                runtimeEffectsSrc.contains("readBoundedUtf8")
        )
    }
}
