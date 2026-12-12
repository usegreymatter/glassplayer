package com.glassplayer.tv.hub

import com.glassplayer.tv.EngineHandoff
import com.glassplayer.tv.ExternalSubtitleSpec
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.findCreditsChapterStartSec
import com.glassplayer.tv.hub.data.AppUpdateChecker
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.ui.buildLanSubpageUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V52RedTeamInvariantTest {

    @Test
    fun buildLanSubpageUrl_preservesSessionTokenBeforeSubpath() {
        val url = buildLanSubpageUrl(
            baseUrl = "http://192.168.1.42:8765/?token=abcdef1234567890",
            subPath = "/order",
            extraParams = mapOf("title" to "Interstellar", "year" to "2014")
        )
        assertTrue("Path must come before query string: $url", url.startsWith("http://192.168.1.42:8765/order?"))
        assertTrue("Token must remain intact: $url", url.contains("token=abcdef1234567890"))
        assertTrue("Title must be appended: $url", url.contains("title=Interstellar"))
        assertFalse("Must never corrupt token with /order", url.contains("token=abcdef1234567890/order"))
    }

    @Test
    fun appUpdateChecker_rejectsPathTraversalInTagName() {
        assertEquals("", AppUpdateChecker.normalizeVersion("9.0.0/../../evil"))
        assertEquals("", AppUpdateChecker.normalizeVersion("../evil.apk"))
        assertFalse(AppUpdateChecker.isNewerVersion("9.0.0/../../evil", "5.1.1"))
        assertEquals("5.2.0", AppUpdateChecker.normalizeVersion("v5.2.0"))
        assertTrue(AppUpdateChecker.isNewerVersion("v5.2.0", "5.1.1"))
    }

    @Test
    fun engineHandoff_preservesAddedExternalSubtitles() {
        val sub = ExternalSubtitleSpec(
            uri = "file:///cache/sub_ar.srt",
            label = "Arabic (Online)",
            lang = "ar",
            selected = true
        )
        val handoff = EngineHandoff(
            positionMs = 90_000L,
            addedExternalSubtitles = listOf(sub)
        )
        assertEquals(1, handoff.addedExternalSubtitles.size)
        assertEquals(sub, handoff.addedExternalSubtitles.first())
    }

    @Test
    fun streamRanker_audioUpgradeExcludesBdmvAndForeignDubOnly() {
        val active = ScraperStream(
            infoHash = "active-hash",
            title = "Dune.2024.2160p.WEB-DL.AAC.2.0",
            audioTag = "AAC 2.0",
            sizeBytes = 15L * 1024 * 1024 * 1024
        )
        val bdmvDisc = ScraperStream(
            infoHash = "bdmv-hash",
            title = "Dune.2024.2160p.UHD.BDMV.TrueHD.Atmos",
            audioTag = "Atmos",
            sizeBytes = 75L * 1024 * 1024 * 1024
        )
        val russianOnly = ScraperStream(
            infoHash = "ru-hash",
            title = "Dune.2024.1080p.BluRay.RUS.TrueHD.Atmos",
            audioTag = "Atmos",
            sizeBytes = 8L * 1024 * 1024 * 1024
        )
        val cleanEnglishAtmos = ScraperStream(
            infoHash = "en-atmos-hash",
            title = "[RD+] Dune.2024.1080p.WEB-DL.ENG.DDP5.1.Atmos",
            audioTag = "Atmos",
            sizeBytes = 4L * 1024 * 1024 * 1024
        )

        val candidates = StreamRanker.findBestAudioUpgradeCandidates(
            activeStream = active,
            allStreams = listOf(active, bdmvDisc, russianOnly, cleanEnglishAtmos),
            limit = 5,
            preferredAudioLang = "en"
        )
        assertEquals(listOf("en-atmos-hash"), candidates.map { it.infoHash })
    }

    @Test
    fun findCreditsChapterStartSec_ignoresGenericEndingAndPostCredits() {
        val durationSec = 3000.0
        val genericEnding = listOf(
            MediaChapter(index = 0, title = "The Ending", timeSec = 2600.0)
        )
        assertNull(findCreditsChapterStartSec(genericEnding, durationSec))

        val midCreditsWithPostScene = listOf(
            MediaChapter(index = 0, title = "End Credits", timeSec = 2600.0),
            MediaChapter(index = 1, title = "Post-Credits Scene", timeSec = 2850.0)
        )
        assertNull(findCreditsChapterStartSec(midCreditsWithPostScene, durationSec))
    }

    @Test
    fun watchProgressStore_rejectsStaleOutOfOrderOverwrite() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "gp_resume_test_${System.nanoTime()}")
        dir.mkdirs()
        try {
            val store = com.glassplayer.tv.hub.data.WatchProgressStore(dir)
            val newer = com.glassplayer.tv.hub.data.WatchProgressEntry(
                tmdbId = 157336,
                mediaType = "movie",
                title = "Interstellar",
                positionMs = 2_700_000L, // 45:00
                durationMs = 10_140_000L,
                updatedAtMs = 2_000L
            )
            val staleTick = newer.copy(
                positionMs = 120_000L, // 02:00 stale tick
                updatedAtMs = 1_000L
            )
            store.upsertProgress(newer)
            store.upsertProgress(staleTick)
            val loaded = store.getEntry(157336, "movie")
            assertEquals(2_700_000L, loaded?.positionMs)
        } finally {
            dir.deleteRecursively()
        }
    }
}
