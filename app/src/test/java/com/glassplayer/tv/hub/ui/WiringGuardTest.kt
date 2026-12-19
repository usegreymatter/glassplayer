package com.glassplayer.tv.hub.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Source-scan guards: they fail if the wiring they protect is reverted. */
class WiringGuardTest {
    private fun file(relative: String): File =
        listOf(File("src/main/$relative"), File("app/src/main/$relative")).firstOrNull { it.exists() }
            ?: error("Could not locate $relative from ${File(".").absolutePath}")

    private fun read(relative: String) = file(relative).readText()

    private val uiDir = "java/com/glassplayer/tv/hub/ui"

    /**
     * Files allowed to touch watchProgressStore: ViewModel files (HubViewModel*.kt) plus this explicit list.
     * Legacy, no growth: scan found no UI violations when written, so the list is empty. A NEW file referencing
     * the store must go through the ViewModel instead of being added here.
     */
    private val legacyStoreAllowlist: Set<String> = emptySet()

    @Test fun composables_neverTouchWatchProgressStoreDirectly() {
        val offenders = file(uiDir).listFiles { f -> f.extension == "kt" }!!
            .filterNot { it.name.startsWith("HubViewModel") }
            .filterNot { it.name in legacyStoreAllowlist }
            .filter { Regex("watchProgressStore", RegexOption.IGNORE_CASE).containsMatchIn(it.readText()) }
            .map { it.name }
        assertTrue("UI files must go through the ViewModel, not watchProgressStore: $offenders", offenders.isEmpty())
    }

    @Test fun legacyStoreAllowlist_doesNotGrow() {
        assertEquals("legacy, no growth", 0, legacyStoreAllowlist.size)
    }

    @Test fun recordPlaybackProgress_stillRefreshesDetailResumeLabel() {
        val src = read("$uiDir/HubViewModelPlayback.kt")
        val start = src.indexOf("fun HubViewModel.recordPlaybackProgress(")
        assertTrue("recordPlaybackProgress not found", start >= 0)
        val next = src.indexOf("\n}\n", start).let { if (it < 0) src.length else it } // top-level fun ends at column-0 brace
        assertTrue(
            "recordPlaybackProgress must call refreshDetailWatchlistAndProgress",
            src.substring(start, next).contains("refreshDetailWatchlistAndProgress()")
        )
    }

    @Test fun finishSetupButton_stillRoutesToPhoneSetup() {
        val nav = read("$uiDir/GlassHubNavHost.kt")
        assertTrue(nav.contains("onOpenSettings = { viewModel.openSettingsAtPhoneSetup() }"))
        val entry = read("$uiDir/SettingsEntry.kt")
        assertTrue(entry.contains("fun HubViewModel.openSettingsAtPhoneSetup()"))
        assertTrue(entry.contains("pendingSettingsCategory.request(SettingsCategory.SETUP_QR)"))
        assertTrue(read("$uiDir/DetailNoStreamsState.kt").contains("DetailFinishSetupPrompt(onFinishSetup = onOpenSettings)"))
    }

    @Test fun homeFinishTvSetup_usesTheSamePhoneSetupRouteAsDetail() {
        val nav = read("$uiDir/GlassHubNavHost.kt")
        assertTrue(nav.contains("onFinishSetup = { viewModel.openSettingsAtPhoneSetup() }"))
        // Gear/Update keep the plain Settings route; only the Finish-setup pill and card use the QR route.
        assertTrue(nav.contains("onNavigateSettings = { viewModel.navigateTo(HubRoute.Settings) }"))
        val stage = read("$uiDir/SpatialCinemaStageHome.kt")
        assertTrue(
            read("res/values/strings_d6_home.xml").contains("<string name=\"home_finish_setup\">Finish TV Setup</string>")
        )
        val pill = stage.indexOf("label = stringResource(R.string.home_finish_setup)")
        assertTrue("Finish TV Setup pill not found", pill >= 0)
        // Bounded by the pill's own call, so a neighbouring control can never satisfy the check.
        val call = stage.substring(stage.lastIndexOf("HubGlassPill(", pill), stage.indexOf("\n                )", pill))
        assertTrue(call, call.contains("onClick = onFinishSetup"))
        assertTrue(read("$uiDir/HubHomeScreen.kt").contains("onOpenSettings = onFinishSetup"))
    }

    @Test fun profileFocusGuard_stillPresent() {
        val t = File("src/test/java/com/glassplayer/tv/hub/ui/ProfileFocusNeverCrashesTest.kt")
        val alt = File("app/src/test/java/com/glassplayer/tv/hub/ui/ProfileFocusNeverCrashesTest.kt")
        assertTrue("ProfileFocusNeverCrashesTest was removed", t.exists() || alt.exists())
    }
}
