package com.glassplayer.tv.hub.versions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * R2 MAJOR VersionsPanel.kt:195 (asymmetric UP): DOWN x n then UP x n must walk the very same stops back to the start.
 * The walk applies exactly the decisions `VersionsPanel.onRowKey` makes: a step that [VersionsNav.orderBetween] flags is
 * left to the default focus search (which lands on the Order button), every other step goes to [VersionsNav.stepTarget].
 */
class VersionsUpSymmetryWalkTest {

    /** One D-pad stop: a row, or the Order button that sits under an orderable pick (not a row of its own). */
    private data class Stop(val row: Int, val order: Boolean = false)

    private fun item(id: String, availability: Availability) = VersionItem(
        id = id, resolution = ResolutionTier.FHD, source = SourceType.REMUX, hdr = HdrType.SDR,
        audio = AudioClass.SURROUND, sizeBytes = 8 * VersionItem.GB, availability = availability,
        rawFilename = "$id.mkv", combinedScore = 1
    )

    private val can = { i: VersionItem -> AvailabilityResolver.canOrder(i) }

    private val rows: List<VersionsRow> = listOf(
        VersionsRow.Pick(PickKind.BEST_PICTURE, item("a", Availability.NEEDS_DOWNLOAD)), // orderable
        VersionsRow.Pick(PickKind.QUICK_START, item("b", Availability.READY)),
        VersionsRow.Pick(PickKind.DATA_SAVER, item("c", Availability.NEEDS_DOWNLOAD)), // orderable
        VersionsRow.SeeAll(3)
    )

    /** DOWN from [at] as the panel does it; null = focus leaves the list. */
    private fun down(at: Stop): Stop? = when {
        at.order -> VersionsNav.stepTarget(rows, at.row, 1)?.let { Stop(it) } // Order's neighbour is the default search
        VersionsNav.orderBetween(rows, at.row, 1, can) -> Stop(at.row, order = true)
        else -> VersionsNav.stepTarget(rows, at.row, 1)?.let { Stop(it) }
    }

    /** UP from [at]; [fixed] = false replays the pre-fix rule (UP always stepped straight to the previous row). */
    private fun up(at: Stop, fixed: Boolean): Stop? = when {
        at.order -> Stop(at.row)
        else -> {
            val prev = VersionsNav.stepTarget(rows, at.row, -1)
            when {
                prev == null -> null
                fixed && VersionsNav.orderBetween(rows, at.row, -1, can) -> Stop(prev, order = true)
                else -> Stop(prev)
            }
        }
    }

    private fun walkDown(): List<Stop> {
        val path = arrayListOf(Stop(0))
        while (true) path += down(path.last()) ?: break
        return path
    }

    private fun walkUp(from: List<Stop>, fixed: Boolean): List<Stop> {
        val path = arrayListOf(from.last())
        repeat(from.size - 1) { path += up(path.last(), fixed) ?: return path }
        return path
    }

    @Test
    fun downThenUpRetracesEveryStopIncludingBothOrderButtons() {
        val downPath = walkDown()
        // a, a+Order, b, c, c+Order, SeeAll
        assertEquals(
            listOf(Stop(0), Stop(0, true), Stop(1), Stop(2), Stop(2, true), Stop(3)),
            downPath
        )
        assertEquals(downPath.reversed(), walkUp(downPath, fixed = true))
        assertEquals(Stop(0), walkUp(downPath, fixed = true).last())
    }

    @Test
    fun upFromTheRowAfterAnOrderablePickReachesOrderFirst() {
        assertEquals(Stop(2, true), up(Stop(3), fixed = true))
        assertEquals(Stop(2), up(Stop(2, true), fixed = true))
        assertEquals(Stop(1), up(Stop(2), fixed = true)) // b is READY: nothing between b and c's card
    }

    @Test
    fun theWalkDoesNotReturnToTheStartWithoutTheFix_negativeControl() {
        val downPath = walkDown()
        // Pre-fix rule: UP skipped Order, so the same number of UP presses overshoots instead of retracing the path.
        assertNotEquals(downPath.reversed(), walkUp(downPath, fixed = false))
    }

    @Test
    fun aPlainListWithoutOrderButtonsStaysSymmetricToo() {
        val plain = listOf(
            VersionsRow.Pick(PickKind.BEST_PICTURE, item("a", Availability.READY)),
            VersionsRow.Pick(PickKind.QUICK_START, item("b", Availability.READY)),
            VersionsRow.SeeAll(2)
        )
        val stops = ArrayList<Int>()
        var i = 0
        while (true) { stops += i; i = VersionsNav.stepTarget(plain, i, 1) ?: break }
        var j = stops.last()
        val back = ArrayList<Int>()
        while (true) { back += j; j = VersionsNav.stepTarget(plain, j, -1) ?: break }
        assertEquals(stops.reversed(), back)
        assertEquals(false, VersionsNav.orderBetween(plain, 1, -1, can))
    }
}
