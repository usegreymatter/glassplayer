package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * File-size ratchet: no .kt file under app/src may grow past its recorded line count,
 * and no new .kt file may exceed [MAX_NEW_FILE_LINES]. Shrink freely; never grow.
 * Line counting matches `wc -l` (number of '\n' bytes).
 */
class FileSizeRatchetTest {

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "app/src").isDirectory) return dir
            dir = dir.parentFile
        }
        error("repo root (directory containing app/src) not found from user.dir")
    }

    private fun wcL(f: File): Int = f.readBytes().count { it == '\n'.code.toByte() }

    @Test
    fun `no file grows past its baseline and no new file exceeds the cap`() {
        val root = repoRoot()
        val offenders = mutableListOf<String>()
        File(root, "app/src").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { f ->
                val rel = f.relativeTo(root).invariantSeparatorsPath
                val lines = wcL(f)
                val base = BASELINE[rel]
                if (base != null) {
                    if (lines > base) offenders += "$rel: $lines > baseline $base"
                } else if (lines > MAX_NEW_FILE_LINES) {
                    offenders += "$rel: $lines > $MAX_NEW_FILE_LINES (new file)"
                }
            }
        assertTrue("File-size ratchet violated:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }

    private companion object {
        const val MAX_NEW_FILE_LINES = 500
        private const val M = "app/src/main/java/com/glassplayer/tv/"
        private const val T = "app/src/test/java/com/glassplayer/tv/"

        val BASELINE: Map<String, Int> = mapOf(
            M + "MinimalGlassOverlay.kt" to 3185,
            M + "hub/ui/HubViewModel.kt" to 2938,
            M + "hub/ui/HubViewModelPlayback.kt" to 2161,
            M + "PlayerSheets.kt" to 2129,
            M + "MainActivity.kt" to 2065,
            M + "hub/data/TmdbClient.kt" to 1941,
            M + "hub/ui/HubSettingsScreen.kt" to 1923,
            M + "hub/ui/HubHomeScreen.kt" to 1878,
            M + "hub/ui/HubSearchScreen.kt" to 1704,
            M + "hub/voice/OpenAiVoiceClient.kt" to 1663,
            M + "hub/data/LanConfigServer.kt" to 1567,
            M + "hub/ui/HubDetailSections.kt" to 1434,
            M + "Media3Engine.kt" to 1424,
            M + "hub/ui/SpatialCinemaStageHome.kt" to 1397,
            M + "hub/ui/HubViewModelVoiceAndAi.kt" to 1345,
            M + "hub/ui/HubTheme.kt" to 1338,
            M + "hub/ui/HubViewModelSocialAndOps.kt" to 1316,
            M + "MpvEngine.kt" to 1313,
            T + "HubE2eIntegrationTest.kt" to 1252,
            M + "hub/data/LanConfigHtmlPages.kt" to 1190,
            M + "hub/data/RealDebridClient.kt" to 1157,
            M + "hub/ui/GlassHubNavHost.kt" to 1156,
            M + "hub/data/WatchProgressStore.kt" to 1141,
            M + "hub/ui/HubLibraryScreen.kt" to 1041,
            M + "hub/ui/HubDetailScreen.kt" to 1005,
            M + "hub/voice/VoiceSessionController.kt" to 1003,
            M + "hub/ui/HubProfileScreen.kt" to 950,
            M + "hub/ui/HubSettingsPlaybackPane.kt" to 902,
            T + "HubV34FeatureTest.kt" to 878,
            T + "StressTestSuite.kt" to 824,
            M + "hub/ui/VoiceOverlay.kt" to 757,
            M + "hub/data/SubtitleDownloadClient.kt" to 754,
            M + "hub/ui/PosterGridScreen.kt" to 746,
            M + "PlayerRuntimeEffects.kt" to 741,
            T + "HubV32BackendTest.kt" to 731,
            T + "VoiceSceneTest.kt" to 727,
            M + "hub/data/SecureKeyStore.kt" to 724,
            M + "hub/data/StreamRanker.kt" to 691,
            M + "hub/voice/SceneJumpResolver.kt" to 684,
            M + "hub/data/AllDebridClient.kt" to 664,
            T + "HubV35SuperpowersTest.kt" to 661,
            T + "WireByteBenchmarkTest.kt" to 646,
            M + "PlayerEngine.kt" to 645,
            M + "hub/data/PremiumizeClient.kt" to 631,
            M + "hub/data/TorBoxClient.kt" to 628,
            M + "hub/ui/RdCloudScreen.kt" to 602,
            T + "HubV33FeatureTest.kt" to 571,
            T + "HubV31BackendTest.kt" to 526,
            T + "hub/V80MultiDebridAndElfHostedTest.kt" to 525,
            M + "hub/data/StreamScraperClient.kt" to 520,
            T + "PlayerEngineTest.kt" to 514,
        )
    }
}
