package com.glassplayer.tv.hub.focus

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val EFFECT_START = Regex("\\b(?:LaunchedEffect|DisposableEffect)\\s*\\(|\\bSideEffect\\s*\\{")

/** An intent submitted to the screen's FocusIntentOwner: `owner.request { ... }` is the one place a focus move may live. */
private val OWNER_BLOCK = Regex("\\.request\\s*\\{")

/** Anything that moves focus on its own: the raw SafeFocus calls, and the panel/intent helpers that must run in an intent. */
private val FOCUS_MOVE = Regex(
    "\\b(?:requestFocus|requestNow|requestWhenAttached|requestWithRetry|requestOrThrow)\\b|" +
        "\\b(?:focusEntry|focusKey|focusLast|launchFocus|focusEntryIn|focusRowIn|focusSources|enterRow)\\s*\\("
)

/** Blanks comments, string and char literals (keeping length and newlines) so brace matching sees code only. */
private fun stripNonCode(src: String): String {
    val out = StringBuilder(src)
    fun blank(from: Int, to: Int) {
        for (k in from until minOf(to, src.length)) if (src[k] != '\n') out.setCharAt(k, ' ')
    }
    var i = 0
    while (i < src.length) {
        val end = when {
            src.startsWith("//", i) -> src.indexOf('\n', i).let { if (it < 0) src.length else it }
            src.startsWith("/*", i) -> src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 }
            src.startsWith("\"\"\"", i) -> src.indexOf("\"\"\"", i + 3).let { if (it < 0) src.length else it + 3 }
            src[i] == '"' -> {
                var k = i + 1
                while (k < src.length && src[k] != '"' && src[k] != '\n') k += if (src[k] == '\\') 2 else 1
                k + 1
            }
            src[i] == '\'' && src.getOrNull(i + 1) == '\\' -> src.indexOf('\'', i + 3).let { if (it < 0) i + 1 else it + 1 }
            src[i] == '\'' && src.getOrNull(i + 2) == '\'' -> i + 3
            else -> -1
        }
        if (end < 0) i++ else { blank(i, end); i = maxOf(end, i + 1) }
    }
    return out.toString()
}

/** Index of the bracket closing the one at [open], or -1 when unbalanced. */
private fun matchClose(s: String, open: Int): Int {
    val o = s[open]
    val c = if (o == '(') ')' else '}'
    var depth = 0
    for (k in open until s.length) {
        if (s[k] == o) depth++ else if (s[k] == c && --depth == 0) return k
    }
    return -1
}

/** [code] with every `.request { ... }` block blanked (same length): calls inside an owner intent are the allowed ones. */
private fun withoutOwnerBlocks(code: String): String {
    val out = StringBuilder(code)
    OWNER_BLOCK.findAll(code).forEach { m ->
        val open = m.range.last
        val close = matchClose(code, open)
        if (close > open) for (k in open..close) if (code[k] != '\n') out.setCharAt(k, ' ')
    }
    return out.toString()
}

/** "label:line" for every focus-moving call inside a LaunchedEffect/DisposableEffect/SideEffect body, outside an owner intent. */
internal fun focusMovesInsideEffects(label: String, source: String): List<String> {
    val code = stripNonCode(source)
    val scan = withoutOwnerBlocks(code)
    val lines = sortedSetOf<Int>()
    EFFECT_START.findAll(code).forEach { start ->
        var brace = start.range.last
        if (code[brace] == '(') {
            val close = matchClose(code, brace)
            if (close < 0) return@forEach
            brace = close + 1
            while (brace < code.length && code[brace].isWhitespace()) brace++
        }
        if (brace >= code.length || code[brace] != '{') return@forEach
        val end = matchClose(code, brace)
        if (end < 0) return@forEach
        FOCUS_MOVE.findAll(scan.substring(brace, end)).forEach { m ->
            lines += code.substring(0, brace + m.range.first).count { it == '\n' } + 1
        }
    }
    return lines.map { "$label:$it" }
}

/**
 * Source guard: screens move focus through the per-screen FocusIntentOwner, never from an effect on their own.
 * Root cause it pins: several independent LaunchedEffects/retry loops each requested focus on the same screen with no
 * single owner or ordering, so a late request stole focus (D18 Versions ping-pong, R1 Home rows, R2 Detail Play/Versions).
 */
class FocusOwnerSourceGuardTest {
    private val root = listOf(File("src/main/java/com/glassplayer/tv"), File("app/src/main/java/com/glassplayer/tv"))
        .firstOrNull { it.isDirectory } ?: error("Could not locate sources from ${File(".").absolutePath}")

    private val guarded = listOf(
        "hub/ui/HubHomeScreen.kt",
        "hub/ui/SpatialCinemaStageHome.kt",
        "hub/ui/StackedHomeRows.kt",
        "hub/ui/HubDetailScreen.kt",
        "hub/versions/VersionsPanel.kt",
        "hub/versions/PlayerVersionsSheet.kt"
    )

    @Test
    fun noGuardedScreenMovesFocusInsideAnEffect() {
        val offenders = guarded.flatMap { path ->
            val file = File(root, path)
            assertTrue("guarded file is missing: ${file.path}", file.isFile)
            focusMovesInsideEffects(path, file.readText())
        }
        assertEquals(
            "focus-moving calls inside LaunchedEffect/SideEffect/DisposableEffect (use FocusIntentOwner.request):\n" +
                offenders.joinToString("\n"),
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun everyGuardedScreenOwnsOneFocusIntentOwner() {
        // Home owner is created once in HubHomeScreen and handed down; Detail owns its own and shares it with the panel.
        val owners = mapOf(
            "hub/ui/HubHomeScreen.kt" to "rememberFocusIntentOwner()",
            "hub/ui/HubDetailScreen.kt" to "rememberFocusIntentOwner()"
        )
        owners.forEach { (path, creation) ->
            val src = File(root, path).readText()
            assertEquals("$path must create exactly one owner", 1, src.split(creation).size - 1)
        }
        assertTrue(File(root, "hub/ui/HubDetailScreen.kt").readText().contains("focusOwner = focusOwner"))
        listOf("hub/ui/SpatialCinemaStageHome.kt", "hub/ui/StackedHomeRows.kt").forEach { path ->
            val src = File(root, path).readText()
            assertTrue("$path must take the screen's owner, not create one", !src.contains("rememberFocusIntentOwner("))
            assertTrue("$path must take the screen's owner", src.contains("focusOwner: FocusIntentOwner"))
        }
    }

    @Test
    fun scannerFlagsFocusCallInsideLaunchedEffect() {
        val src = """
            @Composable fun S() {
                LaunchedEffect(key, other) {
                    delay(10)
                    SafeFocus.requestWhenAttached(x)
                }
                SideEffect { target.requester.requestFocus() }
                DisposableEffect(Unit) {
                    focusEntry(3)
                    onDispose { }
                }
                LaunchedEffect(Unit) { owner.request { SafeFocus.requestOrThrow(x) }; SafeFocus.requestOrThrow(y) }
            }
        """.trimIndent()
        assertEquals(listOf("T.kt:4", "T.kt:6", "T.kt:8", "T.kt:11"), focusMovesInsideEffects("T.kt", src))
    }

    @Test
    fun scannerAllowsCallsInsideAnOwnerIntentAndOutsideEffectsAndCommentsAndStrings() {
        val src = """
            @Composable fun S() {
                BackHandler { SafeFocus.requestNow(r) }
                scope.launch { SafeFocus.requestWhenAttached(x) }
                // LaunchedEffect(Unit) { requestFocus() }
                /* SideEffect { requestFocus() } */
                val s = "LaunchedEffect(Unit) { requestFocus() }"
                LaunchedEffect(k) {
                    val t = "requestWhenAttached(x) } {"
                    // requestFocus()
                    focus.request { focus(target); enterRow(a, b, c, d) }
                    owner.request(target)
                    owner.request { panel.focusEntryIn(this) }
                    owner.cancel()
                }
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), focusMovesInsideEffects("T.kt", src))
    }
}
