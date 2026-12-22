package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source guard: stored credentials reach the screen only through TraktLogin.overlay, and only TraktLogin writes tokens. */
class TraktOverlayWiringTest {
    private val mainRoot: File = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
        ?: error("Could not locate app/src/main/java from ${File(".").absolutePath}")

    private fun codeLines(file: File) = file.readLines().map { it.trim() }.filterNot { it.startsWith("//") || it.startsWith("*") }

    /** File name to its lines that put credentials into UI state. */
    private val sites: Map<String, List<String>> = File(mainRoot, "com/glassplayer/tv/hub/ui").walkTopDown()
        .filter { it.isFile && it.name.startsWith("HubViewModel") && it.extension == "kt" }
        .associate { file -> file.name to codeLines(file).filter { "credentials = " in it } }
        .filterValues { it.isNotEmpty() }

    @Test fun everyPublishOfCredentialsUsesTheOverlay() {
        // The optimistic settings edit changes what is already on screen; it reads nothing from disk.
        val optimistic = "credentials = transform(it.credentials)"
        val bare = sites.flatMap { (name, lines) ->
            lines.filterNot { "credentials = traktLogin.overlay(" in it || optimistic in it }.map { "$name: $it" }
        }
        assertTrue("credentials published without traktLogin.overlay: $bare", bare.isEmpty())
    }

    @Test fun theKnownPublishSitesAreAllSeen() {
        val overlaid = sites.mapValues { (_, lines) -> lines.count { "credentials = traktLogin.overlay(" in it } }
        val expected = mapOf(
            "HubViewModel.kt" to 6,
            "HubViewModelOnboarding.kt" to 2,
            "HubViewModelPlayback.kt" to 1,
            "HubViewModelSources.kt" to 2,
            "HubViewModelTrakt.kt" to 2
        )
        assertEquals(expected, overlaid)
    }

    @Test fun onlyTheTraktLoginFactoryTouchesStoredTokens() {
        val callers = mainRoot.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "SecureKeyStore.kt" }
            .filter { file -> codeLines(file).any { "saveTraktTokens(" in it || "clearTraktAuth(" in it } }
            .map { it.name }.toSet()
        assertEquals(setOf("HubViewModelTrakt.kt"), callers)
    }
}
