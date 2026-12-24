package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.GPStartup
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.flow.update

/*
 * Which titles a Kids viewer may open or play: only those the current rating evidence allows (KidsRatings.kt), asked
 * at the moment of the effect. Adults are never gated. In-memory only, so it is safe on the main thread.
 */

internal fun HubViewModel.admitsTitle(meta: MediaItemMeta?): Boolean {
    if (!_activeProfile.value.isKids) return true
    return meta != null && kidsRatings.allows(meta)
}

/** The session on screen, if the player is showing. */
internal fun HubViewModel.liveSession(): HubPlaybackSession? = (_currentRoute.value as? HubRoute.Player)?.session

/** May [origin] still start or commit a replacement? Its viewer must own it, and for Kids it must be on screen. */
internal fun HubViewModel.mayContinue(origin: HubPlaybackSession): Boolean =
    isViewerPlayback(origin) && (!_activeProfile.value.isKids || liveSession()?.playbackId == origin.playbackId)

/** [origin]: the live playback being continued. It must still be on screen, and the title needs evidence anyway. */
internal fun HubViewModel.admitsPlayback(meta: MediaItemMeta?, origin: HubPlaybackSession?): Boolean {
    if (!_activeProfile.value.isKids) return true
    if (origin != null && !mayContinue(origin)) return false
    return admitsTitle(meta)
}

/** True after refusing: the caller starts nothing. */
internal fun HubViewModel.refusedForViewer(meta: MediaItemMeta, origin: HubPlaybackSession?, press: Int?): Boolean {
    if (admitsPlayback(meta, origin)) return false
    press?.let { GPStartup.finishPress(it, "aborted", "why" to "not_admitted") }
    _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
    showToast(str(R.string.viewer_title_unavailable))
    return true
}

/**
 * True when nothing more of [origin] may be started (next episode, another source). The playback already running is
 * left alone, with its subtitle.
 */
internal fun HubViewModel.refusesContinuation(meta: MediaItemMeta?, origin: HubPlaybackSession): Boolean {
    if (!mayContinue(origin)) return true
    if (admitsTitle(meta)) return false
    playerActions.cancelSwitch()
    showToast(str(R.string.viewer_title_unavailable))
    return true
}

/** The very stream already playing, bound again (a reconnect): the running playback, not a new title. */
private fun HubViewModel.isRunningStream(target: HubPlaybackSession): Boolean {
    val live = liveSession() ?: return false
    return mayContinue(live) && target.request.url == live.request.url &&
        target.meta?.tmdbId == live.meta?.tmdbId && target.meta?.mediaType == live.meta?.mediaType &&
        target.season == live.season && target.episode == live.episode
}

/** The route-level backstop under every caller: Detail and Player open only for an admitted title. */
internal fun HubViewModel.mayOpen(target: HubRoute): Boolean {
    val allowed = when (target) {
        is HubRoute.Detail -> admitsTitle(target.meta)
        is HubRoute.Player -> isRunningStream(target.session) || admitsPlayback(target.session.meta, liveSession())
        else -> true
    }
    if (!allowed) showToast(str(R.string.viewer_title_unavailable))
    return allowed
}
