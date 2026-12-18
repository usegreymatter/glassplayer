package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guard for later localisation (Arabic): user-visible labels must come from strings.xml, not `text = "..."`.
 * Two lists:
 *  - [strictFiles]: every main file the D1/D1b UI work created or cleaned. Zero literal labels allowed, in any of the
 *    forms [findLiteralLabels] knows (text/title/subtitle/contentDescription = "..." and Text("...")).
 *  - [legacyBaseline]: older big files that still hold pre-existing `text = "..."` literals. Counts may only go down.
 */
class UiLiteralLabelGuardTest {
    private val strictFiles = listOf(
        "java/com/glassplayer/tv/PlayerHudChrome.kt",
        "java/com/glassplayer/tv/PlayerHudText.kt",
        "java/com/glassplayer/tv/PlayerOverlayState.kt",
        "java/com/glassplayer/tv/PlayerSettingsPanel.kt",
        "java/com/glassplayer/tv/PlayerSettingsSheetModel.kt",
        "java/com/glassplayer/tv/PlayerSettingValueLabels.kt",
        "java/com/glassplayer/tv/PlayerSheetFrame.kt",
        "java/com/glassplayer/tv/FrameRateHud.kt",
        "java/com/glassplayer/tv/hub/ui/HubDetailHeroParts.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsPlaybackParts.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsRowValues.kt",
        "java/com/glassplayer/tv/hub/ui/SpatialHeroInfo.kt",
        "java/com/glassplayer/tv/hub/ui/ProfileTiles.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsSidebar.kt",
        "java/com/glassplayer/tv/hub/ui/DetailResumeActions.kt",
        "java/com/glassplayer/tv/hub/ui/HubLongPressHint.kt"
    )

    // Baselines = counts at or below cca950f.
    private val legacyBaseline = mapOf(
        "java/com/glassplayer/tv/PlayerSheets.kt" to 18,
        "java/com/glassplayer/tv/MinimalGlassOverlay.kt" to 10,
        "java/com/glassplayer/tv/hub/ui/HubProfileScreen.kt" to 7,
        "java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt" to 6,
        "java/com/glassplayer/tv/hub/ui/HubDetailSections.kt" to 24,
        "java/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt" to 28,
        "java/com/glassplayer/tv/hub/ui/HubSettingsPlaybackPane.kt" to 10,
        "java/com/glassplayer/tv/hub/ui/SpatialCinemaStageHome.kt" to 1
    )

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(File("src/main/$relativePath"), File("app/src/main/$relativePath"))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun strictFiles_haveNoLiteralLabels() {
        val failures = strictFiles.mapNotNull { path ->
            val hits = findLiteralLabels(readAppSource(path))
            if (hits.isNotEmpty()) "$path has literal labels (use stringResource): $hits" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun legacyFiles_literalTextLabelsDoNotGrow() {
        val failures = legacyBaseline.mapNotNull { (path, max) ->
            val count = findLiteralLabels(readAppSource(path), keys = setOf("text")).size
            if (count > max) "$path has $count literal text = \"...\" labels (max $max); use stringResource" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    // Self-test: the scan must actually fail on a planted literal, and stay quiet on resource-backed code.
    @Test
    fun scan_flagsPlantedLiterals() {
        assertEquals(1, findLiteralLabels("""Text(text = "Hello", color = Color.White)""").size)
        assertEquals(1, findLiteralLabels("""Text("Hello")""").size)
        assertEquals(1, findLiteralLabels("""Icon(imageVector = x, contentDescription = "Add Profile")""").size)
        assertEquals(1, findLiteralLabels("""Row(title = "Theme")""").size)
        assertEquals(2, findLiteralLabels("Text(text = \"A\")\nText(text = \"B\")").size)
    }

    @Test
    fun scan_ignoresCleanCode() {
        assertTrue(findLiteralLabels("""Text(text = stringResource(R.string.sheet_title))""").isEmpty())
        assertTrue(findLiteralLabels("""Text(text = value, color = Color.White)""").isEmpty())
        assertTrue(findLiteralLabels("""Icon(imageVector = x, contentDescription = null)""").isEmpty())
        assertTrue(findLiteralLabels("""animateFloatAsState(1f, label = "hubFocusScale")""").isEmpty())
        assertTrue(findLiteralLabels("""Text(text = "")""").isEmpty())
        assertTrue(findLiteralLabels("""// Text(text = "Hello") in a comment""").isEmpty())
        assertTrue(findLiteralLabels(""" * Shows text = "Hello" in KDoc""").isEmpty())
    }
}

private val LABEL_KEYS = setOf("text", "title", "subtitle", "contentDescription")

/**
 * Returns one entry per source line that passes a user-visible literal to a label slot: `key = "..."` for the keys in
 * [keys] (default text/title/subtitle/contentDescription) or a direct `Text("...")`. Empty strings, comment lines and
 * non-label slots such as animation `label = "..."` are ignored.
 */
internal fun findLiteralLabels(source: String, keys: Set<String> = LABEL_KEYS): List<String> {
    val keyPattern = Regex("""\b(${keys.joinToString("|")})\s*=\s*"[^"]""")
    val directText = Regex("""\bText\(\s*"[^"]""")
    return source.lines().filter { line ->
        val t = line.trim()
        !(t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) &&
            (keyPattern.containsMatchIn(t) || (keys.contains("text") && directText.containsMatchIn(t)))
    }.map { it.trim() }
}
