package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.GPStartup
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.ViewerGate
import com.glassplayer.tv.hub.policy.admitted
import kotlinx.coroutines.flow.update

/*
 * Which titles a Kids viewer may open or play. A title passes with a known allowed rating, or when it is on the
 * admitted shelf. An unknown rating anywhere else is refused. Adults are never gated. Main only.
 */

private fun titleId(meta: MediaItemMeta): String = "${meta.mediaType.lowercase()}:${meta.tmdbId}"

/** Everything on screen that was stored through [com.glassplayer.tv.hub.policy.admit] for this viewer. */
private fun HubViewModel.admittedShelf(): Sequence<MediaItemMeta> {
    val home = _homeState.value
    val browsed = browse.state.value
    return sequence {
        yieldAll(home.trendingMovies)
        yieldAll(home.trendingShows)
        yieldAll(home.providerPicks)
        home.spatialDeckItems.values.forEach { yieldAll(it) }
        home.heroMeta?.let { yield(it) }
        browsed.grid?.let { yieldAll(it.items) }
        yieldAll(browsed.pick.picks)
    }
}

/** Keeps an admitted title admitted for this viewer: Detail reloads its metadata without the shelf's rating. */
internal fun HubViewModel.rememberAdmitted(meta: MediaItemMeta) {
    if (_activeProfile.value.isKids && ViewerGate.isAllowedForKids(meta)) kidsAdmittedKeys.add(titleId(meta))
}

internal fun HubViewModel.admitsTitle(meta: MediaItemMeta?): Boolean {
    val profile = _activeProfile.value
    if (!profile.isKids) return true
    if (meta == null) return false
    // A blocked genre or a known adult rating is final, wherever else the title was seen.
    if (!ViewerGate.isAllowedForKids(meta.copy(genres = meta.genres + "Family"))) return false
    val id = titleId(meta)
    val admitted = id in kidsAdmittedKeys || meta.admitted(profile, AdmitSource.RAW) ||
        admittedShelf().any { titleId(it) == id && ViewerGate.isAllowedForKids(it) }
    if (admitted) kidsAdmittedKeys.add(id)
    return admitted
}

/** The session on screen, if the player is showing. */
internal fun HubViewModel.liveSession(): HubPlaybackSession? = (_currentRoute.value as? HubRoute.Player)?.session

/** May [origin] still start or commit a replacement? Its viewer must own it, and for Kids it must be on screen. */
internal fun HubViewModel.mayContinue(origin: HubPlaybackSession): Boolean =
    isViewerPlayback(origin) && (!_activeProfile.value.isKids || liveSession()?.playbackId == origin.playbackId)

/** [origin]: the live playback being continued. Its own title is the only exception to admission. */
internal fun HubViewModel.admitsPlayback(meta: MediaItemMeta?, origin: HubPlaybackSession?): Boolean {
    if (!_activeProfile.value.isKids) return true
    if (origin != null && !mayContinue(origin)) return false
    val continued = origin?.meta
    return (meta != null && continued != null && titleId(meta) == titleId(continued)) || admitsTitle(meta)
}

/** True after refusing: the caller starts nothing. */
internal fun HubViewModel.refusedForViewer(meta: MediaItemMeta, origin: HubPlaybackSession?, press: Int?): Boolean {
    if (admitsPlayback(meta, origin)) return false
    press?.let { GPStartup.finishPress(it, "aborted", "why" to "not_admitted") }
    _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
    showToast(str(R.string.viewer_title_unavailable))
    return true
}

/** The route-level backstop under every caller: Detail and Player open only for an admitted title. */
internal fun HubViewModel.mayOpen(target: HubRoute): Boolean {
    val allowed = when (target) {
        is HubRoute.Detail -> admitsTitle(target.meta)
        is HubRoute.Player -> admitsPlayback(target.session.meta, liveSession())
        else -> true
    }
    if (!allowed) showToast(str(R.string.viewer_title_unavailable))
    return allowed
}
