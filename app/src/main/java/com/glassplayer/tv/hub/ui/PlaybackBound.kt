package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.voice.ActiveMovieContext

/** A player value and the playback it was produced for. Null id: made outside the player. */
internal data class ForPlayback<T>(val playbackId: Long?, val value: T)

/** The value, only for the playback it was produced for. */
internal fun <T> ForPlayback<T>?.valueFor(playbackId: Long?): T? =
    this?.takeIf { it.playbackId == playbackId }?.value

/** What a voice retry hands back to the next capture. */
internal data class VoiceRetry(val movie: ActiveMovieContext?, val chapters: List<MediaChapter>)

internal fun HubViewModel.playerSubtitlePath(playbackId: Long?): String? = activePlayerSrtPath.valueFor(playbackId)

internal fun HubViewModel.isPlaybackReplaced(playbackId: Long?): Boolean =
    playbackReplaced(playbackId, (_currentRoute.value as? HubRoute.Player)?.session)

/** Stores search results only while the searched playback is still on screen. */
internal fun HubViewModel.keepOnlineSubtitles(playbackId: Long, found: List<OnlineSubtitleCandidate>): Boolean {
    if (isPlaybackReplaced(playbackId)) return false
    onlineSubtitleCandidates = ForPlayback(playbackId, found)
    return true
}

/**
 * Hands the player's subtitle state to the newly bound [session]. A Player-to-Player handoff skips
 * the exit cleanup, so nothing of the replaced playback may be left here.
 */
internal fun HubViewModel.bindPlayerState(session: HubPlaybackSession) {
    activePlayerSrtPath = session.subtitleSrtFilePath?.let { ForPlayback(session.playbackId, it) }
    onlineSubtitlesJob?.cancel()
    onlineSubtitleCandidates = null
    _onlineSubtitles.value = emptyList()
    _isSearchingOnlineSubtitles.value = false
}
