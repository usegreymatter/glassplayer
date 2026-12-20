package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VersionsBackAndDedupeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun state(store: VersionFilterStore? = null) =
        VersionsPanelState(store, "default", VersionDisplayCaps.UNLIMITED)

    private fun simple(items: List<VersionItem>, picks: VersionPicks) =
        VersionsRows.build(items, picks, VersionsViewMode.SIMPLE, VersionFilterState.DEFAULT, emptySet())

    // ---- Back closes the opened-up panel one level at a time ----

    @Test
    fun atRestThereIsNothingToCollapse() {
        val s = state()
        assertFalse(s.canCollapse)
        assertFalse(s.collapseOneStep())
        assertEquals(VersionsViewMode.SIMPLE, s.mode)
    }

    @Test
    fun backClosesDetailsThenGroupsThenTheFullViewWithoutSavingIt() {
        val dir: File = tmp.newFolder("modes")
        val store = VersionFilterStore(dir)
        val s = state(store)
        s.changeMode(VersionsViewMode.FULL)
        s.toggleGroup(GroupKey.FHD_ENCODE)
        s.toggleDetails("a")

        assertTrue(s.collapseOneStep())
        assertTrue(s.detailsOpen.isEmpty())
        assertEquals(setOf(GroupKey.FHD_ENCODE), s.expanded)
        assertEquals(VersionsViewMode.FULL, s.mode)

        assertTrue(s.collapseOneStep())
        assertTrue(s.expanded.isEmpty())
        assertEquals(VersionsViewMode.FULL, s.mode)

        assertTrue(s.canCollapse)
        assertTrue(s.collapseOneStep())
        assertEquals(VersionsViewMode.SIMPLE, s.mode)
        assertEquals(VersionsViewMode.FULL, store.loadMode("default"))

        assertFalse(s.canCollapse)
        assertFalse(s.collapseOneStep())
    }

    @Test
    fun openStateOfRowsThatLeftTheScreenIsForgotten() {
        val items = listOf(vi("a", gb = 4.0), vi("b", gb = 8.0))
        val s = state()
        s.toggleGroup(GroupKey.FHD_ENCODE)
        s.toggleDetails("a")
        s.retainVisible(simple(items, VersionPicker.pick(items)))
        assertFalse(s.canCollapse)
    }

    // ---- Back on the Detail page's Versions section ----

    @Test
    fun backOnAnOpenSimpleViewClosesItAndReturnsToThePill() {
        assertEquals(VersionsBack.CLOSE_AND_FOCUS_PILL, versionsBack(true, alwaysShown = false, canCollapse = false))
    }

    @Test
    fun backOnAnExpandedViewCollapsesFirst() {
        assertEquals(VersionsBack.COLLAPSE, versionsBack(true, alwaysShown = false, canCollapse = true))
        assertEquals(VersionsBack.COLLAPSE, versionsBack(false, alwaysShown = true, canCollapse = true))
    }

    @Test
    fun backIsNotHandledWhenThereIsNothingToClose() {
        assertEquals(VersionsBack.NOT_HANDLED, versionsBack(false, alwaysShown = false, canCollapse = false))
        assertEquals(VersionsBack.NOT_HANDLED, versionsBack(false, alwaysShown = false, canCollapse = true))
        // Without add-ons the section stays on screen: "closing" it would be a dead Back.
        assertEquals(VersionsBack.NOT_HANDLED, versionsBack(true, alwaysShown = true, canCollapse = false))
    }

    @Test
    fun detailHasOneBackOwnerForVersionsAndFocusesThePillBeforeClosing() {
        val relative = "src/main/java/com/glassplayer/tv/hub/ui/HubDetailScreen.kt"
        val detail = listOf(File(relative), File("app/$relative")).first { it.exists() }.readText()
        assertEquals(1, Regex("versionsPanel\\.collapseOnBack\\(\\)").findAll(detail).count())
        // The pill is focused through the screen's focus owner (an intent), and the panel only closes after that.
        val focus = detail.indexOf("focus(versionsPillFocus)")
        assertTrue(focus >= 0)
        assertTrue(detail.indexOf("showSources = false", focus) > focus)
        assertTrue(detail.contains("Modifier.focusRequester(versionsPillFocus)"))
    }

    // ---- Simple view shows each distinguishable copy once ----

    @Test
    fun picksThatLookTheSameAreOneOptionAndTheFirstKindWins() {
        val a = vi("a", gb = 10.0)
        val b = vi("b", gb = 10.02)
        val c = vi("c", gb = 10.0)
        val rows = simple(listOf(a, b, c), VersionPicks(bestPicture = a, quickStart = b, dataSaver = c))
        assertEquals(listOf("pick:BEST_PICTURE", "seeall"), rows.map { it.key })
        assertEquals(3, (rows.last() as VersionsRow.SeeAll).total)
    }

    @Test
    fun eachSignatureFieldKeepsPicksApart() {
        val base = vi("a", gb = 10.0)
        val others = listOf(
            vi("b", gb = 10.2),
            vi("b", res = ResolutionTier.UHD_4K),
            vi("b", hdr = HdrType.HDR10),
            vi("b", source = SourceType.REMUX),
            vi("b", audio = AudioClass.entries.first { it != base.audio }),
            vi("b", availability = Availability.NEEDS_DOWNLOAD),
            vi("b", gb = null)
        )
        for (other in others) {
            val rows = simple(listOf(base, other), VersionPicks(base, other, null))
            assertEquals(other.toString(), listOf("pick:BEST_PICTURE", "pick:QUICK_START"), rows.map { it.key })
        }
    }

    @Test
    fun seeAllIsHiddenWhenEveryCopyIsAlreadyShownAndKeptWhenThereAreMore() {
        val a = vi("a", gb = 4.0)
        val b = vi("b", gb = 8.0)
        val c = vi("c", gb = 16.0)
        val d = vi("d", gb = 32.0)
        val picks = VersionPicks(a, b, c)
        assertTrue(simple(listOf(a, b, c), picks).none { it is VersionsRow.SeeAll })
        assertEquals(4, (simple(listOf(a, b, c, d), picks).last() as VersionsRow.SeeAll).total)
        assertEquals(listOf("pick:BEST_PICTURE"), simple(listOf(a), VersionPicks(a, a, a)).map { it.key })
    }
}
