package com.glassplayer.tv.hub

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V710GoatTierTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/$relativePath"),
            File("app/src/main/$relativePath")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    // ── 2. Source-level v7.10.0 invariants ──────────────────────────────────

    @Test
    fun `SpatialCinemaStageHome wires 3-tier vertical D-pad focusProperties with activeDeckTabFocus`() {
        val src = readAppSource("java/com/glassplayer/tv/hub/ui/SpatialCinemaStageHome.kt")
        assertTrue(
            "SpatialCinemaStageHome must declare activeDeckTabFocus",
            src.contains("activeDeckTabFocus")
        )
        assertTrue(
            "SpatialCinemaStageHome must wire explicit focusProperties across tiers",
            src.contains(".focusProperties {")
        )
        assertTrue(
            "SpatialCinemaStageHome must route top capsule down to activeDeckTabFocus",
            src.contains("downFocusRequester")
        )
        assertTrue(
            "SpatialCinemaStageHome must hand activeDeckTabFocus to the stacked rows as their entry focus (D4 r3)",
            src.contains("entryFocus = activeDeckTabFocus")
        )
    }

    @Test
    fun `PosterGridScreen and HubLibraryScreen render VisionOS ambient glow and w1280 backdrop`() {
        val posterGrid = readAppSource("java/com/glassplayer/tv/hub/ui/PosterGridScreen.kt")
        val library = readAppSource("java/com/glassplayer/tv/hub/ui/HubLibraryScreen.kt")

        assertTrue(
            "PosterGridScreen must use resolveMovieAmbientGlow",
            posterGrid.contains("resolveMovieAmbientGlow")
        )
        assertTrue(
            "PosterGridScreen must load w1280 backdrop imagery",
            posterGrid.contains("w1280")
        )
        assertTrue(
            "HubLibraryScreen must use resolveMovieAmbientGlow",
            library.contains("resolveMovieAmbientGlow")
        )
        assertTrue(
            "HubLibraryScreen must load w1280 backdrop imagery",
            library.contains("w1280")
        )
    }

    @Test
    fun `HubTheme checks isCompact for low-RAM backdrop and poster scaling`() {
        val src = readAppSource("java/com/glassplayer/tv/hub/ui/HubTheme.kt")
        assertTrue(
            "HubTheme must query DisplayCapabilities.currentMemoryBudget(context).isCompact",
            src.contains("currentMemoryBudget(context).isCompact")
        )
        assertTrue(
            "HubTheme must scale compact-RAM backdrops to 960x540",
            src.contains("960") && src.contains("540")
        )
    }

    @Test
    fun `HubViewModelVoiceAndAi auto-fetches English srt when chapters are missing before scene jump`() {
        val src = readAppSource("java/com/glassplayer/tv/hub/ui/HubViewModelVoiceAndAi.kt")
        assertTrue(
            "HubViewModelVoiceAndAi must check SceneJumpResolver.filterNamedChapters(chapters).isEmpty()",
            src.contains("SceneJumpResolver.filterNamedChapters(chapters).isEmpty()")
        )
        assertTrue(
            "HubViewModelVoiceAndAi must auto-fetch English subtitle before scene jump",
            src.contains("autoFetchPreferredSubtitle(session, \"en\")")
        )
    }

    @Test
    fun `MinimalGlassOverlay and PlayerSheets de-clutter HUD to 5 core pills and move Chapters and Cast to Settings`() {
        val overlay = readAppSource("java/com/glassplayer/tv/MinimalGlassOverlay.kt")
        val sheets = readAppSource("java/com/glassplayer/tv/PlayerSheets.kt")
        val detailSections = readAppSource("java/com/glassplayer/tv/hub/ui/HubDetailSections.kt")
        val detailScreen = readAppSource("java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt")

        assertFalse(
            "MinimalGlassOverlay must remove REPLAY_10S from HudPill",
            overlay.contains("REPLAY_10S")
        )
        assertTrue(
            "MinimalGlassOverlay must gate Family Skip pill visibility on familySkipPillVisible",
            overlay.contains("familySkipPillVisible")
        )
        assertTrue(
            "PlayerSheets must expose SettingsSheetRow.Chapters and SettingsSheetRow.Cast",
            sheets.contains("data object Chapters : SettingsSheetRow") &&
                sheets.contains("data object Cast : SettingsSheetRow")
        )
        assertTrue(
            "HubDetailSections and HubDetailScreen must sort versions Instant-first",
            detailSections.contains("fun sortVersionsInstantFirst") &&
                detailScreen.contains("sortVersionsInstantFirst")
        )
        assertTrue(
            "HubDetailScreen must render In Theaters pill from the TheatricalWindow result",
            detailScreen.contains("state.details?.isInTheaters") &&
                detailScreen.contains("stringResource(R.string.detail_in_theaters)") &&
                readAppSource("res/values/strings_d6_detail.xml")
                    .contains("<string name=\"detail_in_theaters\">In Theaters</string>")
        )
    }
}
