package com.glassplayer.tv.hub.versions

import kotlin.math.abs
import kotlin.math.max

/** Display order of the version groups; [NOT_READY] is always last. */
enum class GroupKey { UHD_REMUX, UHD_ENCODE, FHD_REMUX, FHD_ENCODE, HD_AND_LOWER, NOT_READY }

/** User-facing quality tier display order. */
enum class QualityTier { UHD_DV_HDR_REMUX, UHD_WEB, FHD_FAST, ARABIC_AUDIO_SUBS, OTHER }

data class QualityTierGroup(
    val tier: QualityTier,
    val label: String,
    val items: List<VersionItem>
)

data class VersionGroup(
    val key: GroupKey,
    /** Every representative in this group, sorted by the chosen [VersionSort]. */
    val items: List<VersionItem>,
    /** Best [VersionGrouping.COLLAPSED_COUNT] unless [expanded]. */
    val visibleItems: List<VersionItem>,
    val expanded: Boolean
) {
    /** Header count: copies in the group, near-duplicates included. */
    val copyCount: Int get() = items.sumOf { 1 + it.similarCount }
    val minSizeBytes: Long? get() = items.mapNotNull { it.sizeBytes }.minOrNull()
    val maxSizeBytes: Long? get() = items.mapNotNull { it.sizeBytes }.maxOrNull()

    /** N for the "Show all N" button; null when everything is already visible. */
    val showAllCount: Int? get() = if (!expanded && items.size > visibleItems.size) items.size else null
}

object VersionGrouping {
    const val COLLAPSED_COUNT = 3
    /** Two copies of the same kind whose sizes differ by at most this fraction are one choice for the viewer. */
    const val NEAR_DUPLICATE_TOLERANCE = 0.05

    fun groupKeyOf(item: VersionItem): GroupKey {
        if (item.availability == Availability.NEEDS_DOWNLOAD) return GroupKey.NOT_READY
        val remux = item.source == SourceType.REMUX
        return when (item.resolution) {
            ResolutionTier.UHD_4K -> if (remux) GroupKey.UHD_REMUX else GroupKey.UHD_ENCODE
            ResolutionTier.FHD -> if (remux) GroupKey.FHD_REMUX else GroupKey.FHD_ENCODE
            else -> GroupKey.HD_AND_LOWER
        }
    }

    private val BEST: Comparator<VersionItem> =
        compareBy<VersionItem> { VersionPicker.availabilityRank(it.availability) }
            .thenByDescending { it.combinedScore }
            .thenByDescending { it.rankScore }
            .thenBy { it.sizeBytes ?: Long.MAX_VALUE }
            .thenBy { it.id }

    fun comparatorFor(sort: VersionSort): Comparator<VersionItem> = when (sort) {
        VersionSort.BEST -> BEST
        VersionSort.SMALLEST -> compareBy<VersionItem> { it.sizeBytes ?: Long.MAX_VALUE }.then(BEST)
        VersionSort.LARGEST -> compareByDescending<VersionItem> { it.sizeBytes ?: -1L }.then(BEST)
        VersionSort.MOST_SOURCES -> compareByDescending<VersionItem> { it.sources }.then(BEST)
    }

    private fun nearSize(a: Long?, b: Long?): Boolean {
        if (a == null || b == null || a <= 0L || b <= 0L) return false
        return abs(a - b).toDouble() / max(a, b).toDouble() <= NEAR_DUPLICATE_TOLERANCE
    }

    /**
     * Folds copies with the same resolution + HDR + source + audio class and sizes within 5% into one
     * representative (the best by availability, then score) carrying [VersionItem.similarCount].
     */
    fun collapseNearDuplicates(items: List<VersionItem>): List<VersionItem> {
        val out = ArrayList<VersionItem>(items.size)
        val clusters = items.groupBy { listOf(it.resolution, it.hdr, it.source, it.audio) }
        for (cluster in clusters.values) {
            val reps = ArrayList<VersionItem>()
            for (item in cluster.sortedWith(BEST)) {
                val idx = reps.indexOfFirst { nearSize(it.sizeBytes, item.sizeBytes) }
                if (idx < 0) {
                    reps += item
                } else {
                    val rep = reps[idx]
                    reps[idx] = rep.copy(
                        similarCount = rep.similarCount + 1 + item.similarCount,
                        sources = rep.sources + item.sources
                    )
                }
            }
            out += reps
        }
        return out
    }

    private fun labelFor(tier: QualityTier): String = when (tier) {
        QualityTier.UHD_DV_HDR_REMUX -> "4K DV/HDR Remux"
        QualityTier.UHD_WEB -> "4K Web"
        QualityTier.FHD_FAST -> "1080p Fast"
        QualityTier.ARABIC_AUDIO_SUBS -> "Arabic Audio/Subs"
        QualityTier.OTHER -> "Other"
    }

    private fun isFast1080p(item: VersionItem): Boolean {
        if (item.resolution != ResolutionTier.FHD) return false
        if (item.source == SourceType.WEB) return true
        val size = item.sizeBytes
        return size == null || size <= VersionPicker.QUICK_START_MAX_BYTES
    }

    fun qualityTierOf(item: VersionItem): QualityTier = when {
        item.resolution == ResolutionTier.UHD_4K && item.source == SourceType.REMUX ->
            QualityTier.UHD_DV_HDR_REMUX
        item.resolution == ResolutionTier.UHD_4K -> QualityTier.UHD_WEB
        item.hasArabicAudio || item.hasArabicSubs -> QualityTier.ARABIC_AUDIO_SUBS
        isFast1080p(item) -> QualityTier.FHD_FAST
        else -> QualityTier.OTHER
    }

    /** Groups items into ordered non-empty user-facing quality tiers, best-first inside each tier. */
    fun groupByQualityTier(items: List<VersionItem>): List<QualityTierGroup> {
        val grouped = items.groupBy { qualityTierOf(it) }
        val comparator = comparatorFor(VersionSort.BEST)
        return QualityTier.entries.mapNotNull { tier ->
            val list = grouped[tier]?.sortedWith(comparator) ?: return@mapNotNull null
            QualityTierGroup(tier = tier, label = labelFor(tier), items = list)
        }
    }

    /**
     * filter -> collapse near-duplicates -> group (Resolution x Source, NEEDS_DOWNLOAD last as "Not ready yet")
     * -> sort each group -> collapse each to its best [COLLAPSED_COUNT] unless its key is in [expandedGroups].
     */
    fun build(
        items: List<VersionItem>,
        filters: VersionFilterState = VersionFilterState.DEFAULT,
        expandedGroups: Set<GroupKey> = emptySet()
    ): List<VersionGroup> {
        val comparator = comparatorFor(filters.sort)
        val reps = collapseNearDuplicates(filters.apply(items))
        val grouped = reps.groupBy { groupKeyOf(it) }
        return GroupKey.entries.mapNotNull { key ->
            val list = grouped[key]?.sortedWith(comparator) ?: return@mapNotNull null
            val expanded = key in expandedGroups
            VersionGroup(
                key = key,
                items = list,
                visibleItems = if (expanded) list else list.take(COLLAPSED_COUNT),
                expanded = expanded
            )
        }
    }
}
