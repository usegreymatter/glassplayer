package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Corner radii, border widths and focus scales live in HubDesignTokens.kt only.
 * Scans hub/ui, hub/versions and the player overlay files for raw literals.
 */
class HubDesignTokenGateTest {
    private val playerFiles = listOf(
        "PlayerSheets.kt",
        "MinimalGlassOverlay.kt",
        "PlayerSheetFrame.kt",
        "StillWatchingCard.kt",
        "PlayerSettingsPanel.kt",
        "PlayerHudChrome.kt",
        "MainActivity.kt"
    )

    private val WAIVERS = mapOf(
        "PlayerSheets.kt" to "4dp stream badge tag: far smaller than any shape token.",
        "hub/ui/HubProfileScreen.kt" to "3dp ring marks the chosen color swatch; no token is that wide.",
        "hub/ui/VoiceOverlay.kt" to "2.5dp voice card focus ring is wider than HubFocus.OutlineWidth."
    )

    /** A waiver covers only this one literal in its file, not the whole file. */
    private val waivedLiterals = mapOf(
        "PlayerSheets.kt" to "RoundedCornerShape(4.dp)",
        "hub/ui/HubProfileScreen.kt" to "border(width = if (focused || selected) 3.dp else HubStroke.Hairline)",
        "hub/ui/VoiceOverlay.kt" to "border(width = if (focused) 2.5.dp else HubStroke.Hairline)"
    )

    private val shapeCall = Regex("""\bRoundedCornerShape\s*\(""")
    private val borderCall = Regex("""\bborder\s*\(""")
    private val widthName = Regex("""^width\s*=""")
    private val dpLiteral = Regex("""\b\d+(\.\d+)?\.dp\b""")
    private val scaleLiteral = Regex("""\b1\.0[0-9]f""")
    private val whitespace = Regex("""\s+""")

    /** One "path:line literal" entry per raw design literal. */
    private fun scan(files: Map<String, String>): List<String> = files.flatMap { (path, text) ->
        fun at(index: Int, literal: String) = "$path:${text.substring(0, index).count { it == '\n' } + 1} $literal"

        val shapes = shapeCall.findAll(text).mapNotNull { call ->
            val args = arguments(text, call.range.last + 1).joinToString(", ")
            if (dpLiteral.containsMatchIn(args)) at(call.range.first, "RoundedCornerShape($args)") else null
        }
        val borders = borderCall.findAll(text).mapNotNull { call ->
            val args = arguments(text, call.range.last + 1)
            val width = args.firstOrNull { widthName.containsMatchIn(it) } ?: args.firstOrNull().orEmpty()
            if (dpLiteral.containsMatchIn(width)) at(call.range.first, "border($width)") else null
        }
        val scales = scaleLiteral.findAll(text).map { at(it.range.first, it.value) }
        (shapes + borders + scales).toList()
    }

    /** Top-level arguments of the call whose opening parenthesis ends just before [start]. */
    private fun arguments(text: String, start: Int): List<String> {
        val args = mutableListOf<String>()
        var depth = 0
        var begin = start
        var i = start
        while (i < text.length) {
            val c = text[i]
            if (c == '(' || c == '[' || c == '{') {
                depth++
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) break
                depth--
            } else if (c == ',' && depth == 0) {
                args.add(text.substring(begin, i))
                begin = i + 1
            }
            i++
        }
        args.add(text.substring(begin, i))
        return args.map { it.replace(whitespace, " ").trim() }.filter { it.isNotEmpty() }
    }

    private fun sources(): Map<String, String> {
        val candidates = listOf(File("src/main/java/com/glassplayer/tv"), File("app/src/main/java/com/glassplayer/tv"))
        val root = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate the main sources from ${File(".").absolutePath}")
        val hub = listOf("hub/ui", "hub/versions").flatMap { dir ->
            val found = File(root, dir).walkTopDown()
                .filter { it.isFile && it.extension == "kt" && it.name != "HubDesignTokens.kt" }
                .toList()
            assertTrue("no sources under $dir", found.isNotEmpty())
            found
        }
        return (hub + playerFiles.map { File(root, it) })
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
    }

    @Test
    fun plantedLiteralIsCaught() {
        val planted = """
            val shape = RoundedCornerShape(12.dp)
            Modifier.border(1.5.dp, color, shape)
            val scale = if (focused) 1.04f else 1.0f
        """.trimIndent()
        assertEquals(
            listOf("A.kt:1 RoundedCornerShape(12.dp)", "A.kt:2 border(1.5.dp)", "A.kt:3 1.04f"),
            scan(mapOf("A.kt" to planted))
        )
    }

    @Test
    fun namedMultiLineAndIfFormsAreCaught() {
        val planted = """
            RoundedCornerShape(if (compact) 18.dp else 999.dp)
            RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp)
            Modifier.border(
                width = if (focused) 2.dp else 1.dp,
                color = color,
                shape = shape
            )
            Modifier.border(color = color, width = 1.dp, shape = shape)
            Modifier.border(
                1.dp,
                color,
                shape
            )
        """.trimIndent()
        assertEquals(5, scan(mapOf("A.kt" to planted)).size)
    }

    @Test
    fun cleanTokenCodeIsAccepted() {
        val clean = """
            val shape = if (compact) HubShape.Card else HubShape.Pill
            Modifier.border(if (focused) HubFocus.OutlineWidth else HubStroke.Hairline, color, shape)
            Modifier.border(width = HubStroke.Hairline, color = color, shape = RoundedCornerShape(percent))
            Modifier.clip(shape).padding(12.dp)
            val scale = if (focused) HubFocus.Scale else 1.0f
        """.trimIndent()
        assertEquals(emptyList<String>(), scan(mapOf("A.kt" to clean)))
    }

    @Test
    fun waiversAreFewAndExplained() {
        assertTrue("at most 5 waivers", WAIVERS.size <= 5)
        assertTrue("every waiver needs a reason", WAIVERS.values.all { it.isNotBlank() })
        assertEquals(WAIVERS.keys, waivedLiterals.keys)
    }

    /** A border applied only while focused is the focus signal, so it can't be a resting hairline. */
    @Test
    fun focusOnlyBordersAreNotHairlines() {
        val focusedHairline =
            Regex("""if\s*\(\w*[Ff]ocused\)\s*\{\s*Modifier\.border\(\s*(width\s*=\s*)?HubStroke\.Hairline""")
        assertEquals(emptySet<String>(), sources().filterValues { focusedHairline.containsMatchIn(it) }.keys)
    }

    @Test
    fun noRawDesignLiteralsOutsideTokens() {
        val violations = scan(sources())
        val waived = waivedLiterals.flatMap { (path, literal) ->
            val hits = violations.filter { it.startsWith("$path:") && it.endsWith(" $literal") }
            assertEquals("waiver for $path must match exactly one literal", 1, hits.size)
            hits
        }
        val offenders = violations - waived.toSet()
        assertTrue("Use HubDesignTokens for:\n" + offenders.joinToString("\n"), offenders.isEmpty())
    }
}
