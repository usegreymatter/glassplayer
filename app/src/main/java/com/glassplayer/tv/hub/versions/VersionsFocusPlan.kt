package com.glassplayer.tv.hub.versions

/**
 * Pure answers to "where does focus go when the thing it was on is no longer there" for the shared versions panel.
 * Keys are the panel's focus keys: row keys ("pick:…", "seeall", "hdr:…", "item:…") and chip keys ("chip:…").
 */
object VersionsFocusPlan {
    /** Focus keys that are really mounted for [rows]: the chip strip's chips exist only while the strip is a row. */
    fun liveKeys(rows: List<VersionsRow>, chipKeys: List<String>): Set<String> {
        val live = HashSet<String>(rows.size + chipKeys.size)
        for (r in rows) if (r !== VersionsRow.Chips) live += r.key
        if (rows.any { it === VersionsRow.Chips }) live += chipKeys
        return live
    }

    private fun isStopRow(r: VersionsRow) = r !== VersionsRow.Chips && r !== VersionsRow.NoMatch

    private fun firstChipOrRow(newRows: List<VersionsRow>, live: Set<String>): String? =
        VersionsRow.FIRST_CHIP_KEY.takeIf { it in live }
            ?: newRows.firstOrNull { isStopRow(it) }?.key
            ?: newRows.firstOrNull()?.key

    private fun firstPick(newRows: List<VersionsRow>): String? =
        newRows.firstOrNull { it is VersionsRow.Pick }?.key ?: newRows.firstOrNull { isStopRow(it) }?.key

    /** Same chip if it survived, else the next one after it, else the previous one (Reset vanishing lands on a neighbour). */
    private fun nearestChip(lastKey: String, oldChips: List<String>, live: Set<String>): String? {
        val at = oldChips.indexOf(lastKey)
        if (at < 0) return null
        return (at + 1 until oldChips.size).firstOrNull { oldChips[it] in live }?.let { oldChips[it] }
            ?: (at - 1 downTo 0).firstOrNull { oldChips[it] in live }?.let { oldChips[it] }
    }

    private fun nearestRow(lastKey: String, oldRows: List<VersionsRow>, newRows: List<VersionsRow>, live: Set<String>): String? {
        val at = oldRows.indexOfFirst { it.key == lastKey }
        if (at >= 0) {
            val old = oldRows[at]
            if (old is VersionsRow.Entry) {
                // next sibling in the same group, then the group's own header
                (at + 1 until oldRows.size).map { oldRows[it] }
                    .takeWhile { it is VersionsRow.Entry && it.groupKey == old.groupKey }
                    .firstOrNull { it.key in live }?.let { return it.key }
                oldRows.firstOrNull { (it as? VersionsRow.Header)?.group?.key == old.groupKey && it.key in live }?.let { return it.key }
            }
            (at + 1 until oldRows.size).map { oldRows[it] }.firstOrNull { isStopRow(it) && it.key in live }?.let { return it.key }
            (at - 1 downTo 0).map { oldRows[it] }.firstOrNull { isStopRow(it) && it.key in live }?.let { return it.key }
        }
        return firstChipOrRow(newRows, live)
    }

    /**
     * The key focus should land on after the visible set changed from ([oldRows], [oldChipKeys]) to
     * ([newRows], [newChipKeys]). Returns [lastKey] when it is still mounted, null when nothing is remembered.
     */
    fun resolve(
        lastKey: String?,
        oldRows: List<VersionsRow>,
        oldChipKeys: List<String>,
        newRows: List<VersionsRow>,
        newChipKeys: List<String>
    ): String? {
        if (lastKey == null) return null
        val live = liveKeys(newRows, newChipKeys)
        if (lastKey in live) return lastKey
        return when {
            lastKey == VersionsRow.KEY_SEE_ALL -> firstChipOrRow(newRows, live)
            lastKey == VersionsRow.CHIP_PREFIX + SIMPLE_CHIP -> firstPick(newRows)
            lastKey.startsWith(VersionsRow.CHIP_PREFIX) ->
                nearestChip(lastKey, oldChipKeys, live) ?: firstChipOrRow(newRows, live)
            else -> nearestRow(lastKey, oldRows, newRows, live)
        }
    }

    const val SIMPLE_CHIP = "simple"

    /** The chip strip's focus keys in display order: the Simple-view chip first, then the filter/sort chips. */
    fun chipFocusKeys(chips: List<VersionChip>): List<String> =
        listOf(VersionsRow.CHIP_PREFIX + SIMPLE_CHIP) + chips.map { VersionsRow.CHIP_PREFIX + it.key }
}
