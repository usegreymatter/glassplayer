package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard for later localisation (Arabic): new user-visible labels must come from strings.xml, not `text = "..."`.
 * Baselines are the literal counts recorded when the plain-words pass landed; they may only go down. New files have baseline 0.
 */
class UiLiteralLabelGuardTest {
    private val baseline = mapOf(
        "java/com/glassplayer/tv/PlayerHudChrome.kt" to 0,
        "java/com/glassplayer/tv/PlayerSettingsPanel.kt" to 0,
        "java/com/glassplayer/tv/PlayerSettingsSheetModel.kt" to 0,
        "java/com/glassplayer/tv/FrameRateHud.kt" to 0,
        "java/com/glassplayer/tv/PlayerSheets.kt" to 18,
        "java/com/glassplayer/tv/MinimalGlassOverlay.kt" to 9,
        "java/com/glassplayer/tv/hub/ui/HubProfileScreen.kt" to 7,
        "java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt" to 6,
        "java/com/glassplayer/tv/hub/ui/HubDetailSections.kt" to 24,
        "java/com/glassplayer/tv/hub/ui/HubDetailHeroParts.kt" to 0,
        "java/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt" to 26,
        "java/com/glassplayer/tv/hub/ui/HubSettingsPlaybackPane.kt" to 10,
        "java/com/glassplayer/tv/hub/ui/SettingsPlaybackParts.kt" to 0,
        "java/com/glassplayer/tv/hub/ui/SpatialCinemaStageHome.kt" to 1,
        "java/com/glassplayer/tv/hub/ui/SpatialHeroInfo.kt" to 0,
        "java/com/glassplayer/tv/hub/ui/ProfileTiles.kt" to 1,
        "java/com/glassplayer/tv/hub/ui/SettingsSidebar.kt" to 0,
        "java/com/glassplayer/tv/hub/ui/DetailResumeActions.kt" to 0,
        "java/com/glassplayer/tv/hub/ui/HubLongPressHint.kt" to 0
    )

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(File("src/main/$relativePath"), File("app/src/main/$relativePath"))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun literalTextLabelsDoNotGrow() {
        val failures = baseline.mapNotNull { (path, max) ->
            val count = readAppSource(path).split("text = \"").size - 1
            if (count > max) "$path has $count literal text = \"...\" labels (max $max); use stringResource" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
