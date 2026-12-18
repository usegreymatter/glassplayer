package com.glassplayer.tv.hub.versions

import com.glassplayer.tv.SwitchableSource
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.ui.LOCAL_CACHE_SOURCE_LABEL
import com.glassplayer.tv.hub.ui.formatFileSize
import com.glassplayer.tv.hub.ui.rankedSourceId

/**
 * THE one RankedStream -> in-player [SwitchableSource] mapping (HubViewModel and the debug fixture both use it).
 *
 * Root cause of the thin in-player list: only the top 10 streams were passed, and each was flattened to display
 * badges (with the "Best for Samsung" headline as its label), so the sheet had to re-parse strings and lost
 * REMUX/WEB-DL, cached/uncached, Arabic and seeders. The source now carries the real stream and ranker score.
 */
object SwitchableMapping {
    /** Sensible ceiling for one title's switch list; the Detail page already shows the same full ranked list. */
    const val MAX_SOURCES = 500

    fun fromRanked(ranked: RankedStream, runtimeMin: Int? = null): SwitchableSource {
        val s = ranked.stream
        val local = s.source == LOCAL_CACHE_SOURCE_LABEL
        val quality = if (local) "LAN" else listOfNotNull(
            s.resolution?.uppercase(),
            s.hdrTag?.takeIf { it.isNotBlank() }
        ).joinToString(" ").ifBlank { ranked.badges.firstOrNull() ?: "HD" }
        return SwitchableSource(
            id = rankedSourceId(ranked),
            label = if (local) LOCAL_CACHE_SOURCE_LABEL else s.title.replace("\n", " · "),
            qualityBadge = quality,
            sizeBadge = if (local) "" else formatFileSize(s.sizeBytes),
            audioBadge = if (local) "" else s.audioTag.orEmpty(),
            stream = s,
            rankScore = ranked.score,
            isCam = ranked.isCam,
            isLocal = local,
            runtimeMin = runtimeMin?.takeIf { it > 0 }
        )
    }

    fun fromRankedList(list: List<RankedStream>, runtimeMin: Int? = null): List<SwitchableSource> =
        list.asSequence().take(MAX_SOURCES).map { fromRanked(it, runtimeMin) }.toList()

    /**
     * The ranked stream to resolve when the viewer picks [source]. The session keeps only the top few ranked
     * candidates while the sheet lists up to [MAX_SOURCES], so a lower pick is rebuilt from the source's own stream.
     */
    fun rankedForSwitch(candidates: List<RankedStream>, source: SwitchableSource): RankedStream? =
        candidates.firstOrNull { rankedSourceId(it) == source.id }
            ?: source.stream?.let { RankedStream(it, source.rankScore, isCam = source.isCam) }

    /** [candidates] with [picked] appended when missing, so reconnect and "last good" can find the active source. */
    fun withCandidate(candidates: List<RankedStream>, picked: RankedStream): List<RankedStream> =
        if (candidates.any { rankedSourceId(it) == rankedSourceId(picked) }) candidates else candidates + picked
}
