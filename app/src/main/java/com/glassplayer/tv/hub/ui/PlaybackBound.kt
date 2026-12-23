package com.glassplayer.tv.hub.ui

import android.net.Uri
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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

/**
 * A subtitle file on the player. [fetchedFor] is set only when the viewer downloaded or translated the
 * file, and names the title it was produced for. A file from the source (embedded or extracted) never has it.
 */
internal data class PlayerSrt(val path: String, val fetchedFor: SubtitleTitle? = null)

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

/**
 * True when this session asks for a subtitle of its own. A source switch or reconnect marks its copy with
 * [HubPlaybackSession.inheritsSubtitle]; what that copy holds is not a new choice.
 */
internal fun HubPlaybackSession.choosesOwnSubtitle(): Boolean =
    !inheritsSubtitle && (subtitleSrtFilePath != null || request.externalSubtitles.isNotEmpty())

/**
 * The file from [previous] that the next session keeps, or null. Only a viewer-fetched file of the same
 * title is kept, the file must still exist, and an explicit choice in the next session wins.
 */
internal fun carryOverSubtitle(
    previous: PlayerSrt?,
    next: SubtitleTitle,
    nextHasOwnSubtitle: Boolean,
    fileExists: (String) -> Boolean = { File(it).exists() }
): PlayerSrt? {
    val file = previous ?: return null
    val fetchedFor = file.fetchedFor ?: return null
    if (nextHasOwnSubtitle || !fetchedFor.isSameTitleAs(next) || !fileExists(file.path)) return null
    return file
}

/** Only the job that holds a spinner may clear it; a cancelled or superseded job must leave it alone. */
internal fun ownsSpinner(current: Job?, finishing: Job?): Boolean = finishing != null && current === finishing

internal fun HubViewModel.playerSubtitle(playbackId: Long?): PlayerSrt? = activePlayerSrtPath.valueFor(playbackId)

internal fun HubViewModel.playerSubtitlePath(playbackId: Long?): String? = playerSubtitle(playbackId)?.path

internal fun HubViewModel.isPlaybackReplaced(playbackId: Long?): Boolean =
    playbackReplaced(playbackId, (_currentRoute.value as? HubRoute.Player)?.session)

/**
 * Keeps a subtitle a resolver just produced, for the playback on screen now. Null: nothing to keep.
 * The playback is captured here, before the launch, so a handoff in between makes the keep a no-op.
 * A playback that already tracks its subtitle keeps it: what voice captured from that same playback
 * and hands back is not a new choice.
 */
internal fun HubViewModel.keepResolvedSubtitle(path: String?) {
    if (path == null) return
    val boundTo = (_currentRoute.value as? HubRoute.Player)?.session?.playbackId
    if (playerSubtitle(boundTo) != null) return
    scope.launch { keepPlayerSubtitle(path, boundTo) }
}

/** Stores search results only while the searched playback is still on screen. */
internal fun HubViewModel.keepOnlineSubtitles(playbackId: Long, found: List<OnlineSubtitleCandidate>): Boolean {
    if (isPlaybackReplaced(playbackId)) return false
    onlineSubtitleCandidates = ForPlayback(playbackId, found)
    return true
}

/** The subtitle of the playback on screen, which is the one a handoff leaves. */
internal fun HubViewModel.playerSubtitleOnScreen(): PlayerSrt? =
    playerSubtitle((_currentRoute.value as? HubRoute.Player)?.session?.playbackId)

/**
 * Hands the player's subtitle state to the newly bound [session] and returns the session to play.
 * A Player-to-Player handoff skips the exit cleanup, so nothing of the replaced playback may be left
 * here. A viewer-fetched subtitle of the same title is carried over into the session's own subtitle and
 * external subtitle request, which is what the engine loads.
 */
internal fun HubViewModel.bindPlayerState(session: HubPlaybackSession): HubPlaybackSession {
    val carried = carryOverSubtitle(
        previous = playerSubtitleOnScreen(),
        next = session.titleIdentity(),
        nextHasOwnSubtitle = session.choosesOwnSubtitle()
    )
    val consumed = session.copy(inheritsSubtitle = false) // the mark is for this handoff only
    val bound = if (carried == null) consumed else consumed.copy(
        subtitleSrtFilePath = carried.path,
        request = session.request.copy(externalSubtitles = listOf(Uri.fromFile(File(carried.path)).toString()))
    )
    activePlayerSrtPath = (carried ?: bound.subtitleSrtFilePath?.let { PlayerSrt(it) })?.let { ForPlayback(session.playbackId, it) }
    val previous = (_currentRoute.value as? HubRoute.Player)?.session
    if (previous != null) {
        dropPlaybackState(keepTitleData = previous.titleIdentity().isSameTitleAs(session.titleIdentity()))
    }
    return bound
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
