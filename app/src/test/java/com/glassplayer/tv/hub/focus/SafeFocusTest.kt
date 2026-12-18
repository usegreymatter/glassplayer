package com.glassplayer.tv.hub.focus

import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.ResolutionTier
import com.glassplayer.tv.hub.versions.VersionDisplayCaps
import com.glassplayer.tv.hub.versions.VersionFilterState
import com.glassplayer.tv.hub.versions.VersionItem
import com.glassplayer.tv.hub.versions.VersionPicker
import com.glassplayer.tv.hub.versions.VersionTestFixtures.vi
import com.glassplayer.tv.hub.versions.VersionsChips
import com.glassplayer.tv.hub.versions.VersionsFocusPlan
import com.glassplayer.tv.hub.versions.VersionsRows
import com.glassplayer.tv.hub.versions.VersionsViewMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeFocusTest {

    @Test
    fun indexIsAlwaysClampedIntoTheList() {
        assertEquals(0, SafeFocus.clampIndex(5, 0))
        assertEquals(0, SafeFocus.clampIndex(-3, 4))
        assertEquals(3, SafeFocus.clampIndex(99, 4))
        assertEquals(2, SafeFocus.clampIndex(2, 4))
    }

    @Test
    fun focusIsRequestedOnlyOnceTheNodeIsAttached() = runBlocking {
        var frames = 0
        var calls = 0
        val ok = SafeFocus.requestWithRetry({ frames >= 2 }, { calls++ }, { frames++ })
        assertTrue(ok)
        assertEquals(1, calls)
        assertEquals(2, frames)
    }

    @Test
    fun aRequesterThatIsNotInitializedIsRetriedAndNeverThrows() = runBlocking {
        var calls = 0
        val ok = SafeFocus.requestWithRetry(
            { true }, { if (++calls == 1) throw IllegalStateException("FocusRequester is not initialized") }, {}
        )
        assertTrue(ok)
        assertEquals(2, calls)
    }

    @Test
    fun itGivesUpQuietlyWhenTheNodeNeverAppears() = runBlocking {
        var frames = 0
        val ok = SafeFocus.requestWithRetry({ false }, { error("must not be called") }, { frames++ }, attempts = 3)
        assertFalse(ok)
        assertEquals(3, frames)
    }

    @Test
    fun memorySurvivesTheFocusedNodeUnmounting() {
        val memory = FocusMemory()
        memory.onFocused("item:b")
        memory.onFocusLost("item:b", setOf("item:a", "item:c"))
        assertEquals("item:c", memory.restoreTarget(setOf("item:a", "item:c")) { "item:c" })
        // a fallback that is not on screen is refused, and a mounted key needs no restore
        assertNull(memory.restoreTarget(setOf("item:a")) { "item:zzz" })
        assertNull(memory.restoreTarget(setOf("item:b")) { "item:a" })
    }

    @Test
    fun memoryIsForgottenWhenTheViewerLeavesAMountedNode() {
        val memory = FocusMemory()
        memory.onFocused("item:a")
        memory.onFocusLost("item:a", setOf("item:a"))
        assertNull(memory.restoreTarget(emptySet()) { "item:a" })
    }

    // ---- restore plan of the versions panel ----

    private val caps = VersionDisplayCaps.UNLIMITED
    private val a = vi("a", gb = 4.0, score = 90)
    private val b = vi("b", gb = 8.0, score = 80)
    private val c = vi("c", gb = 16.0, score = 70)

    private fun rows(items: List<VersionItem>, mode: VersionsViewMode, filters: VersionFilterState = VersionFilterState.DEFAULT) =
        VersionsRows.build(items, VersionPicker.pick(items), mode, filters, emptySet())

    private fun chipKeys(filters: VersionFilterState = VersionFilterState.DEFAULT) =
        VersionsFocusPlan.chipFocusKeys(VersionsChips.build(filters, caps, LabelLang.EN))

    private val full = rows(listOf(a, b, c), VersionsViewMode.FULL)
    private val simple = rows(listOf(a, b, c), VersionsViewMode.SIMPLE)

    private fun resolve(last: String, newItems: List<VersionItem>) = VersionsFocusPlan.resolve(
        last, full, chipKeys(), rows(newItems, VersionsViewMode.FULL), chipKeys()
    )

    @Test
    fun aVanishedRowLandsOnItsSiblingThenItsHeader() {
        assertEquals("item:c", resolve("item:b", listOf(a, c)))
        assertEquals("hdr:FHD_ENCODE", resolve("item:c", listOf(a, b)))
    }

    @Test
    fun filteringEverythingOutLandsOnTheFirstChip() {
        val onlyHd = VersionFilterState(qualities = setOf(ResolutionTier.HD))
        val none = rows(listOf(a, b, c), VersionsViewMode.FULL, onlyHd)
        assertEquals("chip:sort", VersionsFocusPlan.resolve("item:b", full, chipKeys(), none, chipKeys(onlyHd)))
    }

    @Test
    fun seeAllSimpleViewAndResetEachHaveANamedDestination() {
        assertEquals("chip:sort", VersionsFocusPlan.resolve("seeall", simple, chipKeys(), full, chipKeys()))
        assertEquals(simple.first().key, VersionsFocusPlan.resolve("chip:simple", full, chipKeys(), simple, chipKeys()))
        val filtered = chipKeys(VersionFilterState(arabicOnly = true))
        assertEquals("chip:ar", VersionsFocusPlan.resolve("chip:reset", full, filtered, full, chipKeys()))
    }
}
