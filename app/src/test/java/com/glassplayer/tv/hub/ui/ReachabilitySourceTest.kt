package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source guard for the screen matrix: every screen it can launch lists required "reach:" ids, and each id is produced
 * by a control in the files that draw that screen. Whether a D-pad reaches it is proven on a device, not here.
 */
class ReachabilitySourceTest {
    private fun source(rel: String): String =
        listOf(File("src/$rel"), File("app/src/$rel")).first { it.isFile }.readText()

    private fun tv(rel: String) = source("main/java/com/glassplayer/tv/$rel")

    private val matrix = source("debug/java/com/glassplayer/tv/debug/ScreenMatrixActivity.kt")

    private val home = listOf("hub/ui/SpatialCinemaStageHome.kt")
    private val settings = listOf("hub/ui/HubSettingsScreen.kt", "hub/ui/SettingsPhoneHeader.kt", "hub/ui/SettingsPhoneLink.kt")
    private val versions = listOf("hub/versions/VersionsRowViews.kt")

    private val screenFiles = mapOf(
        "home" to home,
        "kids" to home,
        "detail" to listOf("hub/ui/HubDetailScreen.kt"),
        "versions_simple" to versions,
        "versions_full" to versions,
        "player" to listOf("MinimalGlassOverlay.kt"),
        "settings" to settings,
        "profiles" to listOf("hub/ui/HubProfileScreen.kt"),
        "qr" to settings,
        "qr_modal" to listOf("hub/ui/HubTheme.kt"),
        "screensaver" to listOf("hub/ui/AmbientScreensaverOverlay.kt")
    )

    private fun requiredTags(): Map<String, List<String>> {
        val block = matrix.substringAfter("REQUIRED_TAGS: Map<String, List<String>> = mapOf(").substringBefore("const val LAN")
        return Regex(""""(\w+)" to listOf\(([^)]*)\)""").findAll(block).associate { entry ->
            entry.groupValues[1] to Regex(""""(\w+)"""").findAll(entry.groupValues[2]).map { it.groupValues[1] }.toList()
        }
    }

    /** Each `.reach(...)` argument as a pattern: literal text stays, `$x` / `${…}` / `+ expr` match one name part. */
    private fun patterns(files: List<String>): List<Regex> = files.flatMap { file ->
        val src = tv(file)
        val literal = Regex("""\breach\("((?:\$\{[^}]*\}|[^"])*)"(\s*\+)?""").findAll(src).map { m ->
            val parts = m.groupValues[1].split(Regex("""\$\{[^}]*\}|\$\w+"""))
            val tail = if (m.groupValues[2].isNotEmpty()) "\\w+" else ""
            Regex(parts.joinToString("\\w+") { Regex.escape(it) } + tail)
        }
        val either = Regex("""\breach\(if \([^)]*\) "(\w+)" else "(\w+)"\)""").findAll(src)
            .flatMap { sequenceOf(Regex(it.groupValues[1]), Regex(it.groupValues[2])) }
        (literal + either).toList()
    }

    @Test
    fun everyMatrixScreenListsRequiredTags() {
        val launchable = Regex("""name = ([\w|]+)\.""").find(matrix)!!.groupValues[1].split("|").toSet()
        assertEquals(launchable, requiredTags().keys)
        assertEquals(launchable, screenFiles.keys)
        assertTrue(requiredTags().values.none { it.isEmpty() })
    }

    @Test
    fun everyRequiredTagIsOnAControlOfThatScreen() {
        val missing = requiredTags().flatMap { (screen, names) ->
            val found = patterns(screenFiles.getValue(screen))
            names.filterNot { name -> found.any { it.matches(name) } }.map { "$screen:$it" }
        }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun matrixNamesTheScreenAndExposesTagsAsResourceIds() {
        assertTrue(matrix.contains("LocalReachScreen provides screen"))
        assertTrue(matrix.contains("testTagsAsResourceId = true"))
    }

    @Test
    fun kidsNeverGetsTheAdultHeroBackdropOnTheClassicHome() {
        val call = tv("hub/ui/HubHomeScreen.kt").lines().single { it.trim().endsWith("HeroBackdropLayer(") && "fun " !in it }
        assertTrue(call, call.contains("!= EmptyHome.KIDS"))
    }
}
