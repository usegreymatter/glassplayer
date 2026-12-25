package com.glassplayer.tv.hub.versions

/** The three one-tap recommendations shown above the full version list. */
data class VersionPicks(
    val bestPicture: VersionItem?,
    val quickStart: VersionItem?,
    val dataSaver: VersionItem?
) {
    val all: List<VersionItem> get() = listOfNotNull(bestPicture, quickStart, dataSaver)
}

/**
 * Chooses [VersionPicks] from display-scored items. Rules:
 *  - never a copy the TV cannot show properly (resolution above the display, purple/green DV) while a
 *    fitting copy exists, so an uncapped 4K DV is never "Best picture" on a 1080p non-DV TV;
 *  - READY copies beat UNKNOWN beat NEEDS_DOWNLOAD (a copy that plays now beats a slightly better one that does not);
 *  - the three picks are distinct whenever enough copies exist.
 */
object VersionPicker {
    const val QUICK_START_MAX_BYTES: Long = 25L * VersionItem.GB
    /** Below this a 1080p+ "copy" is a sample/clip, never a data-saver answer. */
    const val MIN_PLAUSIBLE_HD_BYTES: Long = 700_000_000L

    fun availabilityRank(a: Availability): Int = when (a) {
        Availability.READY -> 0
        Availability.UNKNOWN -> 1
        Availability.NEEDS_DOWNLOAD -> 2
    }

    private fun fits(item: VersionItem) = !item.fit.resolutionCapped && !item.fit.brokenColour

    private val BEST: Comparator<VersionItem> =
        compareBy<VersionItem> { availabilityRank(it.availability) }
            .thenByDescending { it.combinedScore }
            .thenByDescending { it.rankScore }
            .thenBy { it.sizeBytes ?: Long.MAX_VALUE }
            .thenBy { it.id }

    private val SMALLEST: Comparator<VersionItem> =
        compareBy<VersionItem> { availabilityRank(it.availability) }
            .thenBy { it.sizeBytes ?: Long.MAX_VALUE }
            .thenByDescending { it.combinedScore }
            .thenBy { it.id }

    private fun isQuickStart(item: VersionItem): Boolean {
        val size = item.sizeBytes?.takeIf { it > 0L }
        return (size != null && size <= QUICK_START_MAX_BYTES) || item.source == SourceType.WEB
    }

    private val INSTANT: Comparator<VersionItem> =
        compareBy<VersionItem> { availabilityRank(it.availability) }
            .thenBy { if (isQuickStart(it)) 0 else 1 }
            .thenByDescending { it.combinedScore }
            .thenByDescending { it.rankScore }
            .thenBy { it.sizeBytes ?: Long.MAX_VALUE }
            .thenBy { it.id }

    /**
     * Picks the best copy that can start now: a non-CAM, display-fitting READY copy, preferring
     * quick-start/web sizes, with a deterministic fallback when no READY copy exists.
     */
    fun bestInstantPlay(items: List<VersionItem>): VersionItem? {
        val base = items.filter { !it.isCam }
        if (base.isEmpty()) return null
        val readyFitting = base.filter { it.availability == Availability.READY && fits(it) }
        if (readyFitting.isNotEmpty()) return readyFitting.sortedWith(INSTANT).first()
        val fitting = base.filter { fits(it) }
        val fallbackPool = fitting.ifEmpty {
            base.filter { !it.fit.brokenColour }.ifEmpty { base }
        }
        return fallbackPool.sortedWith(INSTANT).firstOrNull()
    }

    private fun firstDistinct(
        preferred: List<VersionItem>,
        used: Set<String>,
        fallback: List<VersionItem>
    ): VersionItem? =
        preferred.firstOrNull { it.id !in used }
            ?: fallback.firstOrNull { it.id !in used }
            ?: preferred.firstOrNull()

    fun pick(items: List<VersionItem>): VersionPicks {
        val base = items.filter { !it.isCam }.ifEmpty { items }
        if (base.isEmpty()) return VersionPicks(null, null, null)
        // Fitting copies first; only when none fit do we fall back to the least-bad (non-broken) ones.
        val fitting = base.filter { fits(it) }
        val pool = fitting.ifEmpty { base.filter { !it.fit.brokenColour }.ifEmpty { base } }
        val ranked = pool.sortedWith(BEST)
        val fallbackAll = (ranked + base.sortedWith(BEST)).distinctBy { it.id }

        val used = LinkedHashSet<String>()
        val best = ranked.first()
        used += best.id

        val quickPreferred = ranked.filter {
            val size = it.sizeBytes?.takeIf { s -> s > 0L }
            (size != null && size <= QUICK_START_MAX_BYTES) || (size == null && it.source == SourceType.WEB)
        }
        val quick = firstDistinct(quickPreferred, used, fallbackAll)
        quick?.let { used += it.id }

        val saverPreferred = pool.filter {
            it.resolution.height >= ResolutionTier.FHD.height &&
                (it.sizeBytes ?: 0L) >= MIN_PLAUSIBLE_HD_BYTES
        }.sortedWith(SMALLEST)
        val saver = firstDistinct(saverPreferred.ifEmpty { ranked }, used, fallbackAll)
        return VersionPicks(best, quick, saver)
    }
}
