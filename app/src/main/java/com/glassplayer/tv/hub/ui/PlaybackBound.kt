package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import kotlinx.coroutines.Job

/** A player value and the playback it was produced for. Null id: made outside the player. */
internal data class ForPlayback<T>(val playbackId: Long?, val value: T)

/** The value, only for the playback it was produced for. */
internal fun <T> ForPlayback<T>?.valueFor(playbackId: Long?): T? =
    this?.takeIf { it.playbackId == playbackId }?.value

/** What a voice retry hands back to the next capture. */
internal data class VoiceRetry(val movie: ActiveMovieContext?, val chapters: List<MediaChapter>)

/** Which title a subtitle belongs to. Season and episode stay null for movies. */
internal data class SubtitleTitle(
    val mediaType: String?,
    val tmdbId: Int?,
    val imdbId: String?,
    val season: Int?,
    val episode: Int?
)

internal fun HubPlaybackSession.titleIdentity(): SubtitleTitle = SubtitleTitle(
    mediaType = meta?.mediaType ?: if (season != null) "tv" else "movie",
    tmdbId = meta?.tmdbId?.takeIf { it > 0 },
    imdbId = meta?.imdbId?.takeIf { it.isNotBlank() },
    season = season,
    episode = episode
)

/**
 * True when both titles name the same media type, the same tmdb or imdb id, and the same season and
 * episode. A title without a usable id, or a TV title without its episode, never matches.
 */
internal fun SubtitleTitle.isSameTitleAs(other: SubtitleTitle): Boolean {
    val sameId = (tmdbId != null && tmdbId == other.tmdbId) ||
        (!imdbId.isNullOrBlank() && imdbId == other.imdbId)
    val episodeKnown = mediaType != "tv" || (season != null && episode != null)
    return mediaType != null && mediaType == other.mediaType && sameId &&
        season == other.season && episode == other.episode && episodeKnown
}

/** Only the job that holds a spinner may clear it; a cancelled or superseded job must leave it alone. */
internal fun ownsSpinner(current: Job?, finishing: Job?): Boolean = finishing != null && current === finishing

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
    val previous = (_currentRoute.value as? HubRoute.Player)?.session
    bindPlayerActions(previous, session)
    if (previous != null) {
        dropPlaybackState(keepTitleData = previous.titleIdentity().isSameTitleAs(session.titleIdentity()))
    }
}

/**
 * Cancels the jobs and clears the state of the playback being replaced or left. Runs before the next
 * playback starts any job of its own, so callers start those after navigateTo.
 * [keepTitleData]: the next playback is the same title. Skip segments, next episode, cast and finished
 * AI chapters stay, with the fetches still filling them, because a reconnect reloads none of them.
 */
internal fun HubViewModel.dropPlaybackState(keepTitleData: Boolean) {
    sceneJumpJob?.cancel()
    sceneJumpJob = null
    onlineSubtitlesJob?.cancel()
    translateSubtitlesJob?.cancel()
    translateSubtitlesJob = null
    autoRescueSubJob?.cancel()
    aiChaptersJob?.cancel()
    aiChaptersJob = null
    activePlayerChapters = emptyList()
    onlineSubtitleCandidates = null
    _onlineSubtitles.value = emptyList()
    _isSearchingOnlineSubtitles.value = false
    _isTranslatingSubtitles.value = false
    _isGeneratingAiChapters.value = false
    if (keepTitleData) return
    introDbJob?.cancel()
    playerMetadataJob?.cancel()
    _externalSkipSegments.value = emptyList()
    _aiChapters.value = emptyList()
}
