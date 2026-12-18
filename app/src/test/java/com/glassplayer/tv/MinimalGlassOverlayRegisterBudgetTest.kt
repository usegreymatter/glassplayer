package com.glassplayer.tv

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-level guard for the D1 "VerifyError: Verifier rejected class MinimalGlassOverlayKt ... copy1 ... MutableState".
 *
 * MinimalGlassOverlay is one enormous composable; once its dex register count passes 256, ART rejects the class at
 * load time and the player crashes on launch. JVM unit tests cannot see dex register allocation (parsing the compiled
 * class's max_locals would not match dex registers, so that was deliberately not attempted), so this test freezes the
 * number of locals declared directly in the function body and keeps the D1 additions in PlayerOverlayD1Support.kt.
 * If this fails: move the new state/strings/funs into a holder class instead of raising the ceiling.
 */
class MinimalGlassOverlayRegisterBudgetTest {

    private val source = listOf(
        File("src/main/java/com/glassplayer/tv/MinimalGlassOverlay.kt"),
        File("app/src/main/java/com/glassplayer/tv/MinimalGlassOverlay.kt")
    ).first { it.exists() }.readText()

    private val body: String = run {
        val start = source.indexOf("\nfun MinimalGlassOverlay(")
        assertTrue("MinimalGlassOverlay not found", start >= 0)
        val end = source.indexOf("\n}\n", start)
        assertTrue("end of MinimalGlassOverlay not found", end > start)
        source.substring(start, end)
    }

    @Test
    fun d1AdditionsStayOutOfTheComposableBody() {
        val banned = listOf(
            "stringResource(",
            "var settingsMoreExpanded",
            "var engineConfirmIdx",
            "var engineConfirmAtMs",
            "val labelPlay",
            "val timeLeftHmTemplate"
        )
        assertEquals(emptyList<String>(), banned.filter { body.contains(it) })
        assertTrue(body.contains("rememberPlayerHudStrings()"))
        assertTrue(body.contains("rememberPlayerSettingsSheetState("))
    }

    @Test
    fun directLocalCountStaysUnderCeiling() {
        val direct = Regex("""(?m)^ {4}(val|var|fun) """).findAll(body).count()
        // Ceiling = the whole-file count when this fix landed (a strict upper bound of the body count). Do not raise.
        assertTrue("MinimalGlassOverlay declares $direct direct locals (ceiling $CEILING)", direct <= CEILING)
    }

    private companion object {
        const val CEILING = 148
    }
}
