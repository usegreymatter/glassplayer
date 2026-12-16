package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-level guard for the F1 crash (external link arriving while the Hub is on Home).
 *
 * A composable called behind a safe call on a non-state variable is skipped once that variable
 * turns null, which shifts the slot table and crashes the next `remember`. A real Compose test is
 * infeasible here (no compose-ui-test or Robolectric), so this scans the source instead;
 * emulator gate G11 proves the runtime behaviour.
 */
class ComposableSafeCallGuardTest {

    private val source = listOf(
        File("src/main/java/com/glassplayer/tv/MainActivity.kt"),
        File("app/src/main/java/com/glassplayer/tv/MainActivity.kt")
    ).first { it.exists() }.readText()

    @Test
    fun noComposableIsCalledThroughASafeCall() {
        val conditional = Regex("""\?\.\s*(collectAsState|remember)\w*""")
            .findAll(source)
            .map { match ->
                val line = source.take(match.range.first).count { it == '\n' } + 1
                "line $line: ${match.value}"
            }
            .toList()
        assertEquals(emptyList<String>(), conditional)
    }

    @Test
    fun hubFlowsHaveNonNullFallbacks() {
        assertTrue(source.contains("private val NoHubStreams"))
        assertTrue(source.contains("private val NoHubWatchParty"))
    }
}
