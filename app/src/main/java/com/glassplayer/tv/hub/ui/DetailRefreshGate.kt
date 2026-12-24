package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import java.util.concurrent.atomic.AtomicLong

/** What a detail progress read was started for: the title and (for TV) the season it read. */
internal data class DetailRefreshKey(val tmdbId: Int, val mediaType: String, val season: Int)

/** Handed out when a read starts; only the newest ticket for the still-current key may write state. */
internal data class DetailRefreshTicket(val token: Long, val key: DetailRefreshKey)

/**
 * Orders concurrent detail progress reads (several can fire on player exit). A read may write only if no newer
 * read began after it AND the screen still shows the same title/media type/season it started with, so a slow
 * older read can never overwrite a newer one, and a read for another season is dropped after selectSeason.
 */
internal class DetailRefreshGate {
    private val sequence = AtomicLong(0L)

    fun begin(key: DetailRefreshKey): DetailRefreshTicket = DetailRefreshTicket(sequence.incrementAndGet(), key)

    fun admits(ticket: DetailRefreshTicket, current: DetailRefreshKey?): Boolean =
        ticket.token == sequence.get() && ticket.key == current
}

internal fun HubDetailUiState.refreshKey(): DetailRefreshKey? =
    meta?.let { DetailRefreshKey(it.tmdbId, it.mediaType.lowercase(), selectedSeason) }

/** Season switch is synchronous: the old season's Resume label and progress must not linger while the read runs. */
internal fun HubDetailUiState.withSeasonSelected(seasonNumber: Int): HubDetailUiState =
    copy(selectedSeason = seasonNumber, rankedStreams = emptyList(), resumeEntry = null, episodeProgressMap = emptyMap())

// Movie and TV TMDB ids are separate number spaces: the same number names two different titles.
internal fun HubDetailUiState.isTitle(title: MediaItemMeta): Boolean =
    meta?.tmdbId == title.tmdbId && meta.mediaType.equals(title.mediaType, ignoreCase = true)

// The one test for reusing Detail streams: same title and, for TV, the same season and episode.
internal fun HubDetailUiState.holdsStreamsFor(title: MediaItemMeta, season: Int?, episode: Int?): Boolean =
    isTitle(title) && (!title.isTv || (selectedSeason == season && selectedEpisode?.episodeNumber == episode))

internal fun HubDetailUiState.streamsFor(title: MediaItemMeta, season: Int?, episode: Int?): List<RankedStream> =
    if (holdsStreamsFor(title, season, episode)) rankedStreams else emptyList()
