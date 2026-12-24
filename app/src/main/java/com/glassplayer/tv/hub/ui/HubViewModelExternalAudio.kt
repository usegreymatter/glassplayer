package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.*
import kotlinx.coroutines.*

/**
 * Resolves an alternative [ScraperStream] to a direct playable HTTP(S) URL for dual-stream
 * external audio merge without mutating active playback state or disrupting video playback.
 */
internal suspend fun HubViewModel.resolveExternalAudioUrlImpl(stream: ScraperStream): String? {
    val direct = stream.directUrl?.trim()
    if (!direct.isNullOrBlank()) {
        // Playing an uncached proxy link starts a cloud download, which is an order. Callers may be off Main.
        val startsOrder = StreamRanker.isExplicitlyUncachedProxy(stream) &&
            !withContext(Dispatchers.Main.immediate) { viewerAllows(KidsFeature.TV_ORDER_ADMITTED) }
        if (!startsOrder) return direct
    }
    if (stream.infoHash.isBlank()) return null
    if (!keyStore.getCredentials().hasAnyDebridAuth) return null

    val playerSession = (_currentRoute.value as? HubRoute.Player)?.session
    val detail = _detailState.value
    val season = playerSession?.season
        ?: detail.selectedSeason.takeIf { detail.meta?.isTv == true }
    val episode = playerSession?.episode
        ?: detail.selectedEpisode?.episodeNumber?.takeIf { detail.meta?.isTv == true }

    return try {
        val resolved = activeDebridProvider.resolveBestCachedStream(
            rankedStreams = listOf(RankedStream(stream = stream, score = 0)),
            maxAttempts = 1,
            season = season,
            episode = episode,
            onProgress = null
        )
        resolved.unrestrictedLink.downloadUrl.takeIf { it.isNotBlank() }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }
}
