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
        "java/com/glassplayer/tv/PlayerHudStrings.kt",
        "java/com/glassplayer/tv/PlayerSettingsSheetState.kt",
        "java/com/glassplayer/tv/PlayerSettingsRowActions.kt",
        "java/com/glassplayer/tv/LanguageNames.kt",
        "java/com/glassplayer/tv/PlayerSettingsPanel.kt",
        "java/com/glassplayer/tv/PlayerSettingsSheetModel.kt",
        "java/com/glassplayer/tv/PlayerSettingValueLabels.kt",
        "java/com/glassplayer/tv/PlayerSheetFrame.kt",
        "java/com/glassplayer/tv/SettingsFocusPolicy.kt",
        "java/com/glassplayer/tv/hub/ui/DetailResumeLabel.kt",
        "java/com/glassplayer/tv/hub/ui/DetailPlayButtons.kt",
        "java/com/glassplayer/tv/hub/ui/DetailCastSection.kt",
        "java/com/glassplayer/tv/hub/ui/DetailNoStreamsState.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsPaneRows.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsRowValues.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsEverydayRows.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsLookRows.kt",
        "java/com/glassplayer/tv/hub/ui/SpatialHeroInfo.kt",
        "java/com/glassplayer/tv/hub/ui/ProfileTiles.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsSidebar.kt",
        "java/com/glassplayer/tv/hub/ui/DetailResumeActions.kt",
        "java/com/glassplayer/tv/hub/ui/DetailResumeState.kt",
        "java/com/glassplayer/tv/hub/ui/GlassHubNavHost.kt",
        "java/com/glassplayer/tv/hub/ui/ProfileInitialFocus.kt",
        "java/com/glassplayer/tv/hub/ui/SettingsEntry.kt",
        "java/com/glassplayer/tv/hub/ui/HubLongPressHint.kt"
    )

    // Counts of ALL guarded forms (text/title/subtitle/contentDescription, Capitalised label, Text("..."), Toast). May only shrink.
    private val legacyBaseline = mapOf(
        "java/com/glassplayer/tv/PlayerSheets.kt" to 52,
        "java/com/glassplayer/tv/MinimalGlassOverlay.kt" to 14,
        "java/com/glassplayer/tv/hub/ui/HubProfileScreen.kt" to 13,
        "java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt" to 14,
        "java/com/glassplayer/tv/hub/ui/HubDetailSections.kt" to 42,
        "java/com/glassplayer/tv/hub/ui/HubHomeScreen.kt" to 36,
        "java/com/glassplayer/tv/hub/ui/HubLibraryScreen.kt" to 18,
        "java/com/glassplayer/tv/hub/ui/HubSettingsScreen.kt" to 43,
        "java/com/glassplayer/tv/hub/ui/HubSettingsPlaybackPane.kt" to 43,
        "java/com/glassplayer/tv/hub/ui/HubTheme.kt" to 5,
        "java/com/glassplayer/tv/hub/ui/SpatialCinemaStageHome.kt" to 5
    )

    // Code-built English (when-branch / return string literals). Needs a Context signature change to localise, so it
    // stays honestly counted here instead of strict. May only shrink.
    private val legacyStringReturnBaseline = mapOf(
        "java/com/glassplayer/tv/FrameRateHud.kt" to 12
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
            val count = findLiteralLabels(readAppSource(path)).size
            if (count > max) "$path has $count literal labels (max $max); use stringResource" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun legacyFiles_literalStringReturnsDoNotGrow() {
        val failures = legacyStringReturnBaseline.mapNotNull { (path, max) ->
            val count = findLiteralStringReturns(readAppSource(path)).size
            if (count > max) "$path has $count literal string branches/returns (max $max); localise" else null
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun scan_flagsPlantedLabelAndToast() {
        assertEquals(1, findLiteralLabels("""HubGlassPill(label = "Close", onClick = x)""").size)
        assertEquals(1, findLiteralLabels("""Toast.makeText(ctx, "Saved", Toast.LENGTH_SHORT).show()""").size)
        assertTrue(findLiteralLabels("""animateFloatAsState(1f, label = "pill_focus_scale")""").isEmpty())
        assertTrue(findLiteralLabels("""Toast.makeText(ctx, R.string.saved, Toast.LENGTH_SHORT)""").isEmpty())
    }

    @Test
    fun scan_flagsPlantedStringReturns() {
        assertEquals(1, findLiteralStringReturns("    fmt == 1 -> \"(match off)\"").size)
        assertEquals(1, findLiteralStringReturns("    return \"Native 24p\"").size)
        assertEquals(1, findLiteralStringReturns("    else -> \"\${rate}\"").size)
        assertTrue(findLiteralStringReturns("    x -> \"\"").isEmpty())
        assertTrue(findLiteralStringReturns("    // a -> \"comment\"").isEmpty())
        assertTrue(findLiteralStringReturns("    x -> context.getString(R.string.a)").isEmpty())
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

    // One planted literal per guarded key, so no key can silently drop out of LABEL_KEYS.
    @Test
    fun scan_flagsPlantedLiteral_forEachKey() {
        assertEquals(setOf("text", "title", "subtitle", "contentDescription"), LABEL_KEYS)
        LABEL_KEYS.forEach { key ->
            assertEquals("key $key", 1, findLiteralLabels("""Thing($key = "Planted")""").size)
            assertEquals("key $key (only)", 1, findLiteralLabels("""Thing($key = "Planted")""", keys = setOf(key)).size)
        }
    }

    @Test
    fun speedSuffix_comesFromResources() {
        assertTrue(!readAppSource("java/com/glassplayer/tv/PlayerHudChrome.kt").contains("playbackSpeed}x"))
    }

    @Test
    fun scan_ignoresCleanCode() {
        assertTrue(findLiteralLabels("""Text(text = stringResource(R.string.settings_title))""").isEmpty())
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
    // `label = "Close"` is a visible slot (HubGlassPill); `label = "pill_focus_scale"` is an animation tag (lowercase start).
    val uppercaseLabel = Regex("""\blabel\s*=\s*"[A-Z]""")
    val toast = Regex("""Toast\.makeText\([^"]*"[^"]""")
    return source.lines().filter { line ->
        val t = line.trim()
        !isCommentLine(t) &&
            (keyPattern.containsMatchIn(t) || (keys.contains("text") && directText.containsMatchIn(t)) ||
                uppercaseLabel.containsMatchIn(t) || toast.containsMatchIn(t))
    }.map { it.trim() }
}

/** Code-built English: `-> "literal"` when-branches and `return "literal"`. Comment lines and empty strings ignored. */
internal fun findLiteralStringReturns(source: String): List<String> {
    val branch = Regex("""->\s*"[A-Za-z$(]""")
    val ret = Regex("""\breturn\s+"[A-Za-z$]""")
    return source.lines().map { it.trim() }.filter { t ->
        !isCommentLine(t) && (branch.containsMatchIn(t) || ret.containsMatchIn(t))
    }
}

private fun isCommentLine(t: String) = t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
