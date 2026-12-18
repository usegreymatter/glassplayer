package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker

/**
 * THE single source of truth for "can this copy play right now".
 *
 * Root cause of the old "Instant" header + "Needs Download" on every card: the previous check was a
 * Boolean "has a cached marker", so ABSENCE of a marker (addons that never tag anything) was rendered as
 * "Needs Download". Absence of evidence is not evidence of absence: it is [Availability.UNKNOWN].
 *  - READY: explicit cached marker (RD+/AD+/PM+/TB+, ⚡, cached, instant) or a direct URL.
 *  - NEEDS_DOWNLOAD: only when the addon explicitly says uncached ([StreamRanker.isExplicitlyUncachedProxy]).
 *  - UNKNOWN: everything else; never shows an Order button.
 */
object AvailabilityResolver {
    private val CACHED_INSTANT_REGEX = Regex(
        "(?i)(?:\\[?(?:RD|AD|PM|TB|DL|EN)\\+\\]?|⚡|\\bcached\\b|\\binstant\\b)"
    )

    fun resolve(stream: ScraperStream): Availability {
        if (StreamRanker.isExplicitlyUncachedProxy(stream)) return Availability.NEEDS_DOWNLOAD
        if (!stream.directUrl.isNullOrBlank()) return Availability.READY
        return if (CACHED_INSTANT_REGEX.containsMatchIn("${stream.name} ${stream.title} ${stream.source}")) {
            Availability.READY
        } else {
            Availability.UNKNOWN
        }
    }

    fun resolve(ranked: RankedStream): Availability = resolve(ranked.stream)

    /** The Order (download-to-debrid) action exists only for an explicitly uncached copy that has a hash. */
    fun canOrder(stream: ScraperStream): Boolean =
        resolve(stream) == Availability.NEEDS_DOWNLOAD && stream.infoHash.isNotBlank()

    fun canOrder(item: VersionItem): Boolean = item.availability == Availability.NEEDS_DOWNLOAD
}
