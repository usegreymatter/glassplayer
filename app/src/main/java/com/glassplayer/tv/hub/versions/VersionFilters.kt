package com.glassplayer.tv.hub.versions

enum class SizeBucket(val minBytes: Long, val maxBytes: Long) {
    UNDER_10(0L, 10L * VersionItem.GB),
    FROM_10_TO_30(10L * VersionItem.GB, 30L * VersionItem.GB),
    FROM_30_TO_60(30L * VersionItem.GB, 60L * VersionItem.GB),
    OVER_60(60L * VersionItem.GB, Long.MAX_VALUE);

    fun contains(bytes: Long): Boolean = bytes >= minBytes && bytes < maxBytes
}

enum class VersionSort { BEST, SMALLEST, LARGEST, MOST_SOURCES }

/**
 * User-chosen filters + sort for the version list. An empty set means "no restriction".
 * [serialize]/[parse] round-trip through a plain string so it can be stored per profile (see [VersionFilterStore]).
 */
data class VersionFilterState(
    val qualities: Set<ResolutionTier> = emptySet(),
    val hdrTypes: Set<HdrType> = emptySet(),
    val sizes: Set<SizeBucket> = emptySet(),
    val audio: Set<AudioClass> = emptySet(),
    val arabicOnly: Boolean = false,
    val sort: VersionSort = VersionSort.BEST
) {
    val isDefault: Boolean get() = this == DEFAULT

    fun matches(item: VersionItem): Boolean {
        if (qualities.isNotEmpty() && item.resolution !in qualities) return false
        if (hdrTypes.isNotEmpty() && item.hdr !in hdrTypes) return false
        if (audio.isNotEmpty() && item.audio !in audio) return false
        if (arabicOnly && !item.hasArabicAudio && !item.hasArabicSubs) return false
        if (sizes.isNotEmpty()) {
            val size = item.sizeBytes ?: return false
            if (sizes.none { it.contains(size) }) return false
        }
        return true
    }

    fun apply(items: List<VersionItem>): List<VersionItem> =
        if (isDefault) items else items.filter { matches(it) }

    /** Drops saved HDR choices the current display cannot show, so an old filter never hides every copy. */
    fun withSupportedHdr(caps: VersionDisplayCaps): VersionFilterState =
        copy(hdrTypes = hdrTypes.filter { caps.supports(it) }.toSet())

    fun serialize(): String {
        val parts = mutableListOf<String>()
        fun <E : Enum<E>> add(key: String, set: Set<E>) {
            if (set.isNotEmpty()) parts += key + "=" + set.sortedBy { it.ordinal }.joinToString(",") { it.name }
        }
        add("q", qualities)
        add("h", hdrTypes)
        add("s", sizes)
        add("a", audio)
        if (arabicOnly) parts += "ar=1"
        if (sort != VersionSort.BEST) parts += "o=${sort.name}"
        return parts.joinToString(";")
    }

    companion object {
        val DEFAULT = VersionFilterState()

        /** HDR types worth offering as filter chips: only what this display can show (SDR always). */
        fun offeredHdrTypes(caps: VersionDisplayCaps): List<HdrType> =
            HdrType.entries.filter { caps.supports(it) }

        private inline fun <reified E : Enum<E>> parseSet(raw: String?): Set<E> =
            raw.orEmpty().split(',')
                .mapNotNull { token -> enumValues<E>().firstOrNull { it.name == token.trim() } }
                .toSet()

        /** Tolerant: null, blank, unknown keys or unknown enum names fall back to defaults. */
        fun parse(raw: String?): VersionFilterState {
            if (raw.isNullOrBlank()) return DEFAULT
            val map = raw.split(';').mapNotNull { seg ->
                val i = seg.indexOf('=')
                if (i <= 0) null else seg.substring(0, i).trim() to seg.substring(i + 1).trim()
            }.toMap()
            return VersionFilterState(
                qualities = parseSet<ResolutionTier>(map["q"]),
                hdrTypes = parseSet<HdrType>(map["h"]),
                sizes = parseSet<SizeBucket>(map["s"]),
                audio = parseSet<AudioClass>(map["a"]),
                arabicOnly = map["ar"] == "1",
                sort = VersionSort.entries.firstOrNull { it.name == map["o"] } ?: VersionSort.BEST
            )
        }
    }
}
