package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.WatchPartyState
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.CuratedTitleQuery
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.RecommendationFilters
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/*
 * The one viewer boundary. Publishers and playback sources work on device-wide data, so everything they produced
 * belongs to the viewer who asked for it and must not outlive a change of viewer.
 */

/** The viewer a piece of work was started for. A content-language reload also makes it stale. */
internal class ViewerStamp(private val generation: AtomicLong) {
    private val taken = generation.get()
    fun isCurrent(): Boolean = generation.get() == taken
}

internal fun HubViewModel.viewerStamp(): ViewerStamp = ViewerStamp(profileGeneration)

/** A toast for work the viewer of [stamp] asked for: silent once anyone else is watching. Main only. */
internal fun HubViewModel.showToastFor(stamp: ViewerStamp, message: String, durationMs: Long = 3_200L) {
    if (stamp.isCurrent()) showToast(message, durationMs)
}

/** A producer's state write: dropped once its viewer is gone. Ask on Main, after the last suspension. */
internal fun <T> MutableStateFlow<T>.updateFor(viewer: ViewerStamp, change: (T) -> T) {
    if (viewer.isCurrent()) update(change)
}

/**
 * Voice lookups whose answer is published later. A request that outlived its viewer ends as cancelled, so the voice
 * controller records and shows nothing. Scene and replay calls belong to the playback and pass through.
 */
internal fun HubViewModel.stampedForViewer(raw: VoiceHubDelegate): VoiceHubDelegate = object : VoiceHubDelegate by raw {
    private suspend fun <T> forAsker(ask: suspend () -> T): T {
        val viewer = viewerStamp()
        val answer = ask()
        if (!viewer.isCurrent()) throw CancellationException("viewer changed")
        return answer
    }

    override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) =
        forAsker { raw.searchTitles(query, mediaType, yearHint, animatedHint) }

    override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) =
        forAsker { raw.findSimilar(referenceTitle, filters, curatedTitles) }

    override suspend fun discoverByProvider(
        providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind
    ) = forAsker { raw.discoverByProvider(providerName, genre, maxRuntimeMin, minYear, mediaType) }

    override suspend fun discoverWithConstraints(
        providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, maxYear: Int?,
        originalLanguage: String?, mediaType: MediaKind
    ) = forAsker {
        raw.discoverWithConstraints(providerName, genre, maxRuntimeMin, minYear, maxYear, originalLanguage, mediaType)
    }

    override suspend fun generateRecap(title: String, mediaType: MediaKind, season: Int?, episode: Int?) =
        forAsker { raw.generateRecap(title, mediaType, season, episode) }

    override suspend fun resolveCuratedList(heading: String, titles: List<CuratedTitleQuery>, onlyInCloud: Boolean) =
        forAsker { raw.resolveCuratedList(heading, titles, onlyInCloud) }

    override suspend fun answerMovieQuestionSoFar(question: String, activeMovie: ActiveMovieContext?) =
        forAsker { raw.answerMovieQuestionSoFar(question, activeMovie) }
}

/** Work that is cancelled when the viewer changes (but not by a content-language reload). */
internal fun HubViewModel.launchForViewer(block: suspend CoroutineScope.() -> Unit): Job =
    scope.launch(viewerJobs, block = block)

/** False for a playback started by a viewer who has since been replaced: its late saves are dropped. */
internal fun HubViewModel.isViewerPlayback(session: HubPlaybackSession): Boolean =
    session.playbackId !in revokedPlaybackIds

internal fun HubViewModel.trackViewerPlayback(playbackId: Long) {
    revokedPlaybackIds.remove(playbackId)
    viewerPlaybackIds.add(playbackId)
}

/** Orders an uncached stream. The order belongs to the [HubViewModel.cloudOwner] that asked for it. */
internal fun HubViewModel.orderUncachedStreamImpl(stream: RankedStream) {
    if (!viewerAllows(KidsFeature.TV_ORDER_ADMITTED)) {
        showToast(str(R.string.detail_kids_needs_grown_up))
        return
    }
    if (!keyStore.getCredentials().hasAnyDebridAuth) {
        showToast(str(R.string.home_toast_debrid_first))
        navigateTo(HubRoute.Settings)
        return
    }
    val hashOrMagnet = stream.stream.infoHash.trim()
    if (hashOrMagnet.isBlank()) {
        showToast(str(R.string.home_toast_no_magnet))
        return
    }
    val owner = cloudOwner
    scope.launch {
        _detailState.update { it.copy(isOrderingStream = true) }
        val result = activeDebridProvider.orderMagnet(hashOrMagnet)
        if (owner !== cloudOwner) return@launch
        _detailState.update { it.copy(isOrderingStream = false) }
        // A viewer without the Cloud sees no file or release name, and nothing is tracked or polled for them.
        val cloud = viewerAllows(KidsFeature.CLOUD)
        result.onSuccess { torrent ->
            val name = if (cloud) {
                torrent.filename.ifBlank { stream.stream.filename ?: "Torrent" }
            } else {
                str(R.string.home_your_torrent)
            }
            if (torrent.status.equals("downloaded", ignoreCase = true)) {
                showToast(str(R.string.home_toast_ready_to_play, name), 4_500L)
            } else {
                if (cloud) trackedOrderingIds.add(torrent.id)
                showToast(str(R.string.home_toast_ordered, name))
                if (cloud) startCloudPollingIfNeeded()
            }
            refreshCloudTorrents(silent = true)
        }.onFailure { err ->
            showToast(if (cloud) errorText(err, R.string.home_toast_order_failed) else str(R.string.home_toast_order_failed))
        }
    }
}

/**
 * The ONLY code run on a real viewer change: a switch to a different profile, deletion of the active one, or a Kids
 * toggle on the active one. Main only, in the same turn as the profile change; the new profile and its store id are
 * already set. A content-language change is not a viewer change and must not come here.
 *
 * [clearWatched]: also forget the previous viewer's finished titles. [keepPlayer] (Kids toggle): a running player
 * stays, with its engine, playback id and subtitles, and now belongs to the new viewer state.
 */
internal fun HubViewModel.crossViewerBoundary(clearWatched: Boolean, keepPlayer: Boolean) {
    val top = backStack.lastOrNull()
    val kept = (top as? HubRoute.Player)?.takeIf { keepPlayer }
    val hadPlayer = backStack.any { it is HubRoute.Player }

    resetViewerState(clearWatched) // the one generation bump, and the profile-scoped job cancels
    viewerJobs.cancelChildren()
    invalidatePlayerActions() // also when the player is kept: its pending actions were the old viewer's

    val under: HubRoute? = kept ?: top?.takeIf { it == HubRoute.Settings || it == HubRoute.Profiles }
    backStack.clear()
    backStack.add(HubRoute.Home)
    if (under != null) backStack.add(under)

    val keptId = kept?.session?.playbackId
    revokedPlaybackIds.addAll(viewerPlaybackIds.filter { it != keptId })
    viewerPlaybackIds.retainAll { it == keptId }

    if (kept == null) {
        if (hadPlayer) cancelPlayerBackgroundJobs()
        playbackWatchClock.reset()
        lastWatchNextPosMs = null
        lastProgressEntry = null
        lastScrobbleKey = null
        lastScrobbleAction = null
        multiDebridRouter.clearAllCaches()
    }
    // Also with a kept player: what was fetched ahead was fetched for the previous viewer.
    warmedSubtitleCache.clear()
    clearNextEpisodePrefetchCaches()

    clearViewerScreens()
    if (activeProfile.value.isKids) stopDeviceSettingWork()
    stopViewerWatchParty()
    forgetViewerCloud()
    lanKeyExportConfirmation.deny() // the phone's pending key request and its banner
    pendingDeepLink = null
    reconcileWatchNext() // a Kids toggle navigates nowhere, so the launcher rows are reconciled here
    // A kept player's series needs evidence before its next episode may start.
    kept?.session?.meta?.let { meta -> launchForViewer { lookUpRatings(listOf(meta.mediaType to meta.tmdbId)) } }

    val shown = backStack.last()
    if (_currentRoute.value != shown) showRoute(shown)
    // The old viewer's screen must not fade out over the new one. Settings stays mounted so it keeps its place.
    if (top != HubRoute.Settings) viewerCuts.value += 1
}

/** Search and its heading, and the voice session, are already cleared by cancelProfileScopedJobs. */
private fun HubViewModel.clearViewerScreens() {
    _detailState.value = HubDetailUiState()
    _currentAvailableStreams.value = emptyList()
    _collectionInfo.value = null
    _surprisePick.value = null
    _watchlist.value = emptyList()
    _radarItems.value = emptyList()
    _homeState.update { it.copy(continueWatching = emptyList(), isOfflineCache = false) }
    browse.state.value = BrowseUiState()
    _toastMessage.value = null
    // Device jobs keep running; their codes, messages and progress were the previous viewer's.
    _settingsState.update {
        it.copy(rdDeviceCode = null, rdStatusMessage = null, traktDeviceCode = null, traktStatusMessage = null)
    }
    _openAiKeyTestStatus.value = null
    _updateDownloadProgress.value = null
    lastVoiceRetry = null
    lastCuratedInCloudKeys = emptySet()
    kidsRatings.checkFailed.value = false
    synchronized(lanLock) { lanConfigServer?.clearMovieNight() }
}

/** The room is owned by its own token, so late callbacks of this room are ignored. Smart lights are unaffected. */
private fun HubViewModel.stopViewerWatchParty() {
    watchPartyRoom = null
    watchPartyClient.stop(dropQueuedSends = true)
    suppressWatchPartyBroadcastUntilMs = 0L
    _watchPartyState.value = WatchPartyState()
}

private fun HubViewModel.forgetViewerCloud() {
    cloudOwner = Any()
    cloudOrderPollJob?.cancel()
    cloudOrderPollJob = null
    trackedOrderingIds.clear()
    _cloudState.value = RdCloudUiState()
}
