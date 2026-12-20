package com.glassplayer.tv.hub.versions

import android.view.KeyEvent
import kotlin.math.roundToLong

/** Simple = up to 3 "For this TV" picks, plus "See all" when there are more copies; Full = chips + grouped list. Default is Simple. */
enum class VersionsViewMode {
    SIMPLE, FULL;

    companion object {
        val DEFAULT = SIMPLE
        fun parse(raw: String?): VersionsViewMode = entries.firstOrNull { it.name == raw?.trim() } ?: DEFAULT
    }
}

/** One focusable line of the shared versions list (Detail and the in-player sheet render the same rows). */
sealed interface VersionsRow {
    val key: String

    data class Pick(val kind: PickKind, val item: VersionItem) : VersionsRow {
        override val key: String get() = "pick:${kind.name}"
    }

    data class SeeAll(val total: Int) : VersionsRow {
        override val key: String get() = KEY_SEE_ALL
    }

    /** The filter/sort chip strip (a single list item; its chips are the focus stops inside it). */
    object Chips : VersionsRow {
        override val key: String get() = KEY_CHIPS
    }

    data class Header(val group: VersionGroup) : VersionsRow {
        override val key: String get() = "hdr:${group.key.name}"
    }

    data class Entry(val item: VersionItem, val groupKey: GroupKey) : VersionsRow {
        override val key: String get() = "item:${item.id}"
    }

    /** Filters hid every copy; the only focusable thing left is the chip strip, which stays on screen. */
    object NoMatch : VersionsRow {
        override val key: String get() = KEY_NO_MATCH
    }

    companion object {
        const val KEY_SEE_ALL = "seeall"
        const val KEY_CHIPS = "chips"
        const val KEY_NO_MATCH = "nomatch"
        /** Focus keys of single chips inside the strip: "chip:<chipKey>"; asking for [KEY_CHIPS] lands on the first chip. */
        const val CHIP_PREFIX = "chip:"
        const val FIRST_CHIP_KEY = "chip:sort"
    }
}

object VersionsRows {
    /** Display order of the picks; the first kind that survives de-duplication gets the "Best picture" title. */
    private fun pickPairs(picks: VersionPicks): List<VersionsRow.Pick> = listOfNotNull(
        picks.bestPicture?.let { VersionsRow.Pick(PickKind.BEST_PICTURE, it) },
        picks.quickStart?.let { VersionsRow.Pick(PickKind.QUICK_START, it) },
        picks.dataSaver?.let { VersionsRow.Pick(PickKind.DATA_SAVER, it) }
    ).distinctBy { it.item.id }.distinctBy { sameCopySignature(it.item) }

    /** What a viewer can tell apart on a pick card; picks equal in all of it are one option. */
    internal fun sameCopySignature(i: VersionItem): List<Any?> = listOf(
        i.resolution, i.hdr, i.source, i.audio, i.availability,
        i.sizeBytes?.let { (it * 10.0 / VersionItem.GB).roundToLong() }
    )

    fun build(
        items: List<VersionItem>,
        picks: VersionPicks,
        mode: VersionsViewMode,
        filters: VersionFilterState,
        expanded: Set<GroupKey>
    ): List<VersionsRow> {
        if (items.isEmpty()) return emptyList()
        if (mode == VersionsViewMode.SIMPLE) {
            val shown = pickPairs(picks)
            // Nothing to "see all" of when every copy is already on screen.
            return if (items.size > shown.size) shown + VersionsRow.SeeAll(items.size) else shown
        }
        val rows = ArrayList<VersionsRow>(items.size.coerceAtMost(64) + 8)
        rows += VersionsRow.Chips
        val groups = VersionGrouping.build(items, filters, expanded)
        if (groups.isEmpty()) {
            rows += VersionsRow.NoMatch
        } else {
            for (g in groups) {
                rows += VersionsRow.Header(g)
                for (it in g.visibleItems) rows += VersionsRow.Entry(it, g.key)
            }
        }
        return rows
    }
}

/**
 * Pure focus arithmetic for the Full list (indexes are positions in the flat [VersionsRow] list).
 * The composable only translates these answers into focus requests, so every rule is unit-testable.
 */
object VersionsNav {
    /** LEFT on a row -> the header of its group (null when the row has none). */
    fun leftTarget(rows: List<VersionsRow>, index: Int): Int? {
        val row = rows.getOrNull(index) as? VersionsRow.Entry ?: return null
        return rows.indices.firstOrNull { i -> (rows[i] as? VersionsRow.Header)?.group?.key == row.groupKey }
    }

    /** DOWN on a group's last row -> the next group header; null means "let normal focus movement happen". */
    fun downTarget(rows: List<VersionsRow>, index: Int): Int? {
        if (rows.getOrNull(index) !is VersionsRow.Entry) return null
        if (rows.getOrNull(index + 1) is VersionsRow.Entry) return null
        return ((index + 1) until rows.size).firstOrNull { rows[it] is VersionsRow.Header }
    }

    /** A pick card with an Order button underneath: the button is a plain focus stop that is not a row of its own. */
    fun hasOrderAction(row: VersionsRow?, canOrder: (VersionItem) -> Boolean): Boolean =
        (row as? VersionsRow.Pick)?.let { canOrder(it.item) } == true

    /**
     * True when a step must be left to the default focus search because the Order button sits between the row and its
     * neighbour: DOWN from an orderable pick, and UP into the row that follows one (UP must retrace DOWN).
     */
    fun orderBetween(rows: List<VersionsRow>, index: Int, direction: Int, canOrder: (VersionItem) -> Boolean): Boolean =
        when {
            direction > 0 -> hasOrderAction(rows.getOrNull(index), canOrder)
            direction < 0 -> hasOrderAction(stepTarget(rows, index, direction)?.let { rows[it] }, canOrder)
            else -> false
        }

    /** UP (-1) / DOWN (+1): the neighbouring focusable row; null past either end, where focus leaves the list. */
    fun stepTarget(rows: List<VersionsRow>, index: Int, direction: Int): Int? {
        if (direction == 0) return null
        var target = index + direction
        while (target in rows.indices && rows[target] is VersionsRow.NoMatch) target += direction
        return target.takeIf { it in rows.indices }
    }

    /** Channel/Page keys and FF/REW page by one screen; always lands on a focusable row inside the list. */
    fun pageTarget(rows: List<VersionsRow>, index: Int, direction: Int, pageSize: Int): Int {
        if (rows.isEmpty()) return 0
        val step = pageSize.coerceAtLeast(1) * if (direction < 0) -1 else 1
        var target = (index + step).coerceIn(0, rows.lastIndex)
        while (target in rows.indices && rows[target] is VersionsRow.NoMatch) target += if (direction < 0) -1 else 1
        return target.coerceIn(0, rows.lastIndex)
    }

    /** +1 page down, -1 page up, 0 not a paging key. */
    fun pageDirection(androidKeyCode: Int): Int = when (androidKeyCode) {
        KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> 1
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_REWIND -> -1
        else -> 0
    }

    /**
     * After the rows changed (a chip toggled, a group expanded) focus must never be lost: keep the focused row if
     * it survived, else the chip strip, else the first row.
     */
    fun restoreKey(oldFocusedKey: String?, newRows: List<VersionsRow>, chipKeys: Set<String> = emptySet()): String? {
        if (newRows.isEmpty()) return null
        if (oldFocusedKey != null && (oldFocusedKey in chipKeys || newRows.any { it.key == oldFocusedKey })) return oldFocusedKey
        return newRows.firstOrNull { it is VersionsRow.Chips }?.key ?: newRows.first().key
    }

    /** First focus when the panel opens: the playing copy if listed, else the first pick / first row. */
    fun initialKey(rows: List<VersionsRow>, preferredItemId: String?): String? {
        if (preferredItemId != null) {
            rows.firstOrNull { (it as? VersionsRow.Entry)?.item?.id == preferredItemId || (it as? VersionsRow.Pick)?.item?.id == preferredItemId }
                ?.let { return it.key }
        }
        return rows.firstOrNull { it !is VersionsRow.Chips && it !is VersionsRow.NoMatch }?.key ?: rows.firstOrNull()?.key
    }
}
