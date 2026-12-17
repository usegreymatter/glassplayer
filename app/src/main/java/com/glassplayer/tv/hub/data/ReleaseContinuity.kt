package com.glassplayer.tv.hub.data

/**
 * Same-release continuity across episodes: remember what the viewer last played for a show and,
 * for the next episode, float matching releases to the front of the already-ranked list.
 * Never removes or demotes anything, so a miss falls back to normal ranking.
 */
internal data class ReleaseHint(
    val tmdbId: Int,
    val bingeGroup: String? = null,
    val releaseGroup: String? = null,
    val resolution: String? = null,
    val sourceTag: String? = null
) {
    /** Release-group fingerprint is only trusted when a group was actually parsed. */
    val hasFingerprint: Boolean get() = !releaseGroup.isNullOrBlank()
    val isUsable: Boolean get() = !bingeGroup.isNullOrBlank() || hasFingerprint
}

internal object ReleaseContinuity {

    private val GROUP_REGEX = Regex("""-([A-Za-z0-9]{2,16})(?:\[[^\]]*\])?$""")
    private const val MAX_SHOWS = 24

    fun releaseGroupOf(stream: ScraperStream): String? {
        val name = (stream.filename ?: stream.title.lineSequence().firstOrNull().orEmpty())
            .trim()
            .substringAfterLast('/')
            .replace(Regex("""(?i)\.(mkv|mp4|avi|m4v|ts|m2ts|webm)$"""), "")
        return GROUP_REGEX.find(name)?.groupValues?.get(1)?.lowercase()
    }

    fun hintFrom(tmdbId: Int, stream: ScraperStream): ReleaseHint? {
        if (tmdbId <= 0) return null
        val name = stream.filename ?: stream.title.lineSequence().firstOrNull().orEmpty()
        val parsed = parseReleaseFilename(name)
        val hint = ReleaseHint(
            tmdbId = tmdbId,
            bingeGroup = stream.bingeGroup?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
            releaseGroup = releaseGroupOf(stream),
            resolution = (stream.resolution ?: parsed.resolution)?.lowercase(),
            sourceTag = parsed.sourceTag?.lowercase()
        )
        return hint.takeIf { it.isUsable }
    }

    fun matches(hint: ReleaseHint, stream: ScraperStream): Boolean {
        val bg = stream.bingeGroup?.trim()?.lowercase()
        if (!hint.bingeGroup.isNullOrBlank() && bg == hint.bingeGroup) return true
        if (!hint.hasFingerprint) return false
        val candidate = hintFrom(hint.tmdbId, stream) ?: return false
        return candidate.releaseGroup == hint.releaseGroup &&
            candidate.resolution == hint.resolution &&
            candidate.sourceTag == hint.sourceTag
    }

    /**
     * Stable partition: matching releases first (original order kept inside both halves).
     * CAM and explicit-uncached-proxy streams never get promoted. Null/unusable hint or a hint
     * for a different show returns [ranked] untouched.
     */
    fun preferSameRelease(ranked: List<RankedStream>, hint: ReleaseHint?, tmdbId: Int): List<RankedStream> {
        if (hint == null || !hint.isUsable || hint.tmdbId != tmdbId || ranked.size < 2) return ranked
        val (same, rest) = ranked.partition {
            !it.isCam && it.score >= 0 && "SAMPLE" !in it.badges && "DV Only" !in it.badges &&
                !StreamRanker.isExplicitlyUncachedProxy(it.stream) && matches(hint, it.stream)
        }
        return if (same.isEmpty()) ranked else same + rest
    }

    // --- Persistence: one bounded, most-recent-first line list in a single pref string. ---

    fun encode(hints: List<ReleaseHint>): String = hints.take(MAX_SHOWS).joinToString("\n") {
        listOf(it.tmdbId.toString(), it.bingeGroup.orEmpty(), it.releaseGroup.orEmpty(), it.resolution.orEmpty(), it.sourceTag.orEmpty())
            .joinToString("\t") { f -> f.replace('\t', ' ').replace('\n', ' ') }
    }

    fun decode(raw: String?): List<ReleaseHint> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('\t')
        val id = p.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        ReleaseHint(
            tmdbId = id,
            bingeGroup = p.getOrNull(1)?.takeIf { it.isNotEmpty() },
            releaseGroup = p.getOrNull(2)?.takeIf { it.isNotEmpty() },
            resolution = p.getOrNull(3)?.takeIf { it.isNotEmpty() },
            sourceTag = p.getOrNull(4)?.takeIf { it.isNotEmpty() }
        ).takeIf { it.isUsable }
    }.toList()

    /** New hint goes to the front; any older entry for the same show is replaced. */
    fun upsert(existing: List<ReleaseHint>, hint: ReleaseHint): List<ReleaseHint> =
        (listOf(hint) + existing.filterNot { it.tmdbId == hint.tmdbId }).take(MAX_SHOWS)

    fun find(existing: List<ReleaseHint>, tmdbId: Int): ReleaseHint? = existing.firstOrNull { it.tmdbId == tmdbId }
}
