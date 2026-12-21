package com.glassplayer.tv.hub.versions

import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.LayoutDirection
import com.glassplayer.tv.hub.data.ProfileStore
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.ui.rankedSourceId
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps1080
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kDv
import com.glassplayer.tv.hub.versions.VersionTestFixtures.caps4kHdr10Plus
import com.glassplayer.tv.hub.versions.VersionTestFixtures.mapped
import com.glassplayer.tv.hub.versions.VersionTestFixtures.stream
import com.glassplayer.tv.hub.versions.VersionTestFixtures.streams500
import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Regression tests for the D4 review findings (one block per finding). */
class VersionsFixRoundTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun source(relative: String): String =
        listOf(File("src/main/java/com/glassplayer/tv/$relative"), File("app/src/main/java/com/glassplayer/tv/$relative"))
            .firstOrNull { it.exists() }?.readText() ?: error("Could not locate $relative")

    // ---- B1: the in-player sheet owns the D-pad ----

    @Test
    fun openSourcesSheetReceivesTheDpadAndKeepsFocus() {
        val keys = listOf(
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND
        )
        for (k in keys) {
            assertTrue(SourcesSheetKeyPolicy.passesToSheet(true, k))
            assertFalse(SourcesSheetKeyPolicy.passesToSheet(false, k))
        }
        assertFalse(SourcesSheetKeyPolicy.passesToSheet(true, KeyEvent.KEYCODE_BACK))
        assertFalse(SourcesSheetKeyPolicy.passesToSheet(true, KeyEvent.KEYCODE_ESCAPE))
        assertFalse(SourcesSheetKeyPolicy.overlayReclaimsFocus(voiceOverlayVisible = false, sourcesSheetOpen = true))
        assertTrue(SourcesSheetKeyPolicy.overlayReclaimsFocus(voiceOverlayVisible = false, sourcesSheetOpen = false))
        val overlay = source("MinimalGlassOverlay.kt")
        assertTrue(overlay.contains("SourcesSheetKeyPolicy.passesToSheet(activeSheet == ActiveSheet.SOURCES"))
        assertTrue(overlay.contains("SourcesSheetKeyPolicy.overlayReclaimsFocus("))
    }

    // ---- M1: every listed source exists and can be switched to ----

    private fun ranked(): List<RankedStream> = streams500().mapIndexed { i, s -> RankedStream(s, score = 500 - i) }

    @Test
    fun fiveHundredRankedStreamsGiveFiveHundredSwitchableSources() {
        val all = ranked()
        val sources = SwitchableMapping.fromRankedList(all)
        assertEquals(500, sources.size)
        assertEquals(500, sources.map { VersionMapper.fromSwitchable(it, caps1080).id }.toSet().size)
        assertEquals(SwitchableMapping.MAX_SOURCES, SwitchableMapping.fromRankedList(all + all.take(100)).size)
    }

    @Test
    fun aSourceOutsideTheSessionsTopTenCanStillBeSwitchedTo() {
        val all = ranked()
        val top = all.take(10)
        for (src in SwitchableMapping.fromRankedList(all)) {
            val target = SwitchableMapping.rankedForSwitch(top, src)!!
            assertEquals(src.id, rankedSourceId(target))
        }
        val low = all[400]
        assertEquals(11, SwitchableMapping.withCandidate(top, low).size)
        assertEquals(10, SwitchableMapping.withCandidate(top, top[3]).size)
        assertTrue(source("hub/ui/HubViewModelPlayback.kt").contains("SwitchableMapping.rankedForSwitch("))
    }

    // ---- M2: filters and view mode per profile ----

    @Test
    fun theStoreFollowsTheActiveProfile() {
        val active = MutableStateFlow(UserProfile(id = "kids-1", name = "Kids"))
        try {
            VersionProfileScope.bind(active)
            assertEquals("kids-1", VersionProfileScope.activeId())
            active.value = UserProfile(id = "guest", name = "Guest")
            assertEquals("guest", VersionProfileScope.activeId())
        } finally {
            VersionProfileScope.unbind()
        }
        assertEquals(ProfileStore.DEFAULT_PROFILE_ID, VersionProfileScope.activeId())
        assertTrue(source("hub/ui/HubViewModel.kt").contains("VersionProfileScope.bind(activeProfile)"))
    }

    @Test
    fun thePlayerStartsInSimpleViewAndEachProfileRemembersItsOwnChoice() {
        val store = VersionFilterStore(tmp.newFolder("modes"))
        assertEquals(VersionsViewMode.SIMPLE, store.loadMode("default"))
        store.saveMode("kids-1", VersionsViewMode.FULL)
        assertEquals(VersionsViewMode.FULL, store.loadMode("kids-1"))
        assertEquals(VersionsViewMode.SIMPLE, store.loadMode("default"))
        store.saveMode("kids-1", VersionsViewMode.SIMPLE)
        assertEquals(VersionsViewMode.SIMPLE, store.loadMode("kids-1"))
        assertFalse(source("hub/versions/PlayerVersionsSheet.kt").contains("VersionsViewMode.FULL"))
    }

    // ---- M6: the header shortcut sits on the START key ----

    @Test
    fun rowKeysAreMirroredForRightToLeft() {
        fun act(key: Key, dir: LayoutDirection) = rowKeyAction(key, dir, hasGroupHeader = true, hasNextHeader = true)
        assertEquals(RowKeyAction.TO_GROUP_HEADER, act(Key.DirectionLeft, LayoutDirection.Ltr))
        assertEquals(RowKeyAction.PASS, act(Key.DirectionRight, LayoutDirection.Ltr))
        assertEquals(RowKeyAction.TO_GROUP_HEADER, act(Key.DirectionRight, LayoutDirection.Rtl))
        assertEquals(RowKeyAction.PASS, act(Key.DirectionLeft, LayoutDirection.Rtl))
        assertEquals(RowKeyAction.TO_NEXT_HEADER, act(Key.DirectionDown, LayoutDirection.Rtl))
        assertEquals(RowKeyAction.PASS, rowKeyAction(Key.DirectionLeft, LayoutDirection.Ltr, false, false))
    }

    // ---- Arabic completeness ----

    private val latinTerms = Regex("Dolby Vision|Full HD|HDR|HD|4K|GB")

    @Test
    fun everyPanelStringIsArabicApartFromTechnicalNames() {
        val ar = LabelLang.AR
        val many = (1..4).map { vi("v$it", gb = it * 4.0) }
        val groups = VersionGrouping.build(many) +
            VersionGrouping.build(many, expandedGroups = setOf(GroupKey.FHD_ENCODE))
        val filtered = VersionFilterState(arabicOnly = true)
        val capped = mapped("Movie.2160p.REMUX.HDR10-GRP", "2160p", "HDR10", "TrueHD", 60.0, caps1080)
        val texts = buildList {
            add(VersionsText.title(ar))
            add(VersionsText.headerSummary(many, ar))
            add(VersionsText.seeAllLabel(12, ar))
            add(VersionsText.backToSimpleLabel(ar))
            add(VersionsText.switchVersionTitle(ar))
            add(VersionsText.switchVersionSubtitle(ar))
            add(VersionsText.detailsLabel(true, ar))
            add(VersionsText.detailsLabel(false, ar))
            add(VersionsText.playingNowLabel(ar))
            add(VersionsText.noMatchLabel(ar))
            add(VersionsText.orderLabel(ar))
            addAll(groups.mapNotNull { VersionsText.headerAction(it, ar) })
            for (caps in listOf(caps4kDv, caps4kHdr10Plus)) addAll(VersionsChips.build(filtered, caps, ar).map { it.label })
            addAll(GroupKey.entries.map { VersionLabels.groupTitle(it, ar) })
            addAll(PickKind.entries.map { VersionLabels.pickTitle(it, ar) })
            addAll(VersionSort.entries.map { VersionLabels.sortLabel(it, ar) })
            add(VersionLabels.scoreLine(capped, ar))
            add(VersionLabels.displayNote(capped, caps1080, ar).orEmpty())
            add(VersionLabels.similarLabel(3, ar))
        }
        for (text in texts) {
            assertTrue("blank Arabic string", text.isNotBlank())
            assertFalse("English left in '$text'", Regex("[A-Za-z]").containsMatchIn(latinTerms.replace(text, "")))
        }
    }

    @Test
    fun arabicVersionCountUsesTheRightPluralForm() {
        fun summary(n: Int) = VersionsText.headerSummary((1..n).map { vi("v$it") }, LabelLang.AR)
        for (n in listOf(1, 2, 7, 12)) assertTrue(summary(n).startsWith(VersionLabels.copiesLabel(n, LabelLang.AR) + listSeparator(LabelLang.AR)))
    }

    // ---- runtime scoring ----

    @Test
    fun runtimeChangesTheScoreAndThePlayerScoresLikeTheDetailPage() {
        val r = RankedStream(
            stream("r", "Movie.2021.2160p.WEB-DL.HDR10.HEVC.DDP5.1-GRP", "2160p", "HDR10", "DDP5.1", 25.0), score = 7
        )
        val short = VersionMapper.fromRanked(r, caps4kDv, runtimeMin = 60)
        val long = VersionMapper.fromRanked(r, caps4kDv, runtimeMin = 240)
        assertNotEquals(short.combinedScore, long.combinedScore)
        assertTrue(long.combinedScore < short.combinedScore)
        assertEquals(long, VersionMapper.fromSwitchable(SwitchableMapping.fromRanked(r, 240), caps4kDv))
        assertTrue(source("hub/ui/HubDetailScreen.kt").contains("runtimeMin = meta.runtimeMin"))
        assertTrue(source("hub/ui/HubViewModelPlayback.kt").contains("fromRankedList(allRankedForSwitching, meta.runtimeMin)"))
    }

    // ---- hybrid Dolby Vision + HDR10+ ----

    @Test
    fun dolbyVisionWithHdr10PlusKeepsItsHdr10Base() {
        val title = "Movie.2021.2160p.REMUX.DV.HDR10+.HEVC.TrueHD-GRP"
        assertEquals(HdrType.DV to true, VersionMapper.hdrOf(null, title))
        assertEquals(HdrType.DV to true, VersionMapper.hdrOf("DV", title))
        val item = mapped(title, "2160p", "DV", "TrueHD", 60.0, caps4kHdr10Plus)
        assertFalse(item.fit.brokenColour)
        assertEquals(HdrType.HDR10, item.fit.effectiveHdr)
    }
}
