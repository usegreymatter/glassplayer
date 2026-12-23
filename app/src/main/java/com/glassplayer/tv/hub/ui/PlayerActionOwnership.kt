package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import kotlinx.coroutines.flow.update

/*
 * One-shot work is owned by the playback (and viewer) it was started for. A viewer change or a replaced player drops
 * whatever was not consumed yet; the running engine is never touched. Main only.
 */

/** A microphone permission dialog: who opened it, over which playback, and what they were watching. */
internal class MicRequest(
    val viewer: ViewerStamp,
    val playbackId: Long?,
    val movie: ActiveMovieContext?,
    val chapters: List<MediaChapter>
)

/** Which playback may consume each pending player action. */
internal class PlayerActionOwnership {
    private class SourceSwitch(val originId: Long, val sourceId: String, var boundId: Long? = null)

    private var seekOwner: Long? = null
    private var replayOwner: Long? = null
    private var sourceSwitch: SourceSwitch? = null
    var mic: MicRequest? = null

    fun offerSeek(playbackId: Long?) {
        seekOwner = playbackId
    }

    fun offerReplay(playbackId: Long?) {
        replayOwner = playbackId
    }

    /** True once, and only for the playback the seek was made for. */
    fun takeSeek(playbackId: Long): Boolean = (seekOwner == playbackId).also { if (it) seekOwner = null }

    fun takeReplay(playbackId: Long): Boolean = (replayOwner == playbackId).also { if (it) replayOwner = null }

    fun requestSwitch(originId: Long?, sourceId: String) {
        sourceSwitch = originId?.let { SourceSwitch(it, sourceId) }
    }

    fun cancelSwitch() {
        sourceSwitch = null
    }

    /** True once, for the playback that replaced the origin with the requested source. */
    fun takeSwitch(playbackId: Long): Boolean =
        (sourceSwitch?.boundId == playbackId).also { if (it) sourceSwitch = null }

    /** [next] replaces [previous]. Only the requested switch of the same title survives, bound to [next]. */
    fun onPlayerBound(previous: HubPlaybackSession?, next: HubPlaybackSession) {
        seekOwner = null
        replayOwner = null
        val switch = sourceSwitch ?: return
        val isRequested = switch.boundId == null && previous != null && previous.playbackId == switch.originId &&
            next.activeSourceId == switch.sourceId && previous.meta?.tmdbId == next.meta?.tmdbId &&
            previous.season == next.season && previous.episode == next.episode
        if (isRequested) switch.boundId = next.playbackId else sourceSwitch = null
    }

    /** Viewer change or player exit. The permission request stays: its viewer stamp decides it. */
    fun clear() {
        seekOwner = null
        replayOwner = null
        sourceSwitch = null
    }
}

private val HubViewModel.playingId: Long?
    get() = (_currentRoute.value as? HubRoute.Player)?.session?.playbackId

internal fun HubViewModel.offerSceneSeek(seconds: Double) {
    playerActions.offerSeek(playingId)
    _pendingSceneSeekSec.value = seconds
}

internal fun HubViewModel.offerReplay() {
    playerActions.offerReplay(playingId)
    _whatDidTheySayNonce.update { it + 1 }
}

internal fun HubViewModel.bindPlayerActions(previous: HubPlaybackSession?, next: HubPlaybackSession) {
    playerActions.onPlayerBound(previous, next)
    _pendingSceneSeekSec.value = null
}

internal fun HubViewModel.invalidatePlayerActions() {
    sceneJumpJob?.cancel() // a lookup still running must not land its seek for the next viewer
    playerActions.clear()
    _pendingSceneSeekSec.value = null
}

/** Call before opening the system permission dialog. */
internal fun HubViewModel.stampMicRequest(movie: ActiveMovieContext?, chapters: List<MediaChapter>) {
    playerActions.mic = MicRequest(viewerStamp(), playingId, movie, chapters)
}

/**
 * The movie and chapters to listen with, once. Null: the dialog belonged to someone else, so nothing may start.
 * A replaced playback keeps the request but forgets what was on screen.
 */
internal fun HubViewModel.takeMicRequest(): Pair<ActiveMovieContext?, List<MediaChapter>>? {
    val request = playerActions.mic ?: return null
    playerActions.mic = null
    if (!request.viewer.isCurrent()) return null
    return if (request.playbackId == playingId) request.movie to request.chapters else null to emptyList()
}

/** What a Kids viewer hears about a refused request: never the title. Null for adults. */
internal fun HubViewModel.neutralVoiceRefusal(): String? =
    if (activeProfile.value.isKids) str(R.string.viewer_voice_refused) else null
