package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.voice.VoiceSessionState
import kotlinx.coroutines.flow.update

/*
 * What dropUnadmitted() cannot do by filtering a list: the surfaces built around one title. A Kids viewer only; a
 * playback already running, and its subtitle, are never touched here.
 */

/** Moves each time expired evidence is applied to a Kids viewer's screen. */
internal val LocalKidsExpiries = compositionLocalOf { 0 }

/** For title menus held by a screen itself: [close] runs when evidence expires. */
@Composable
internal fun CloseOnKidsExpiry(close: () -> Unit) {
    val latest by rememberUpdatedState(close)
    LaunchedEffect(LocalKidsExpiries.current) { latest() }
}

/**
 * May a Kids voice request for [title] be answered? Not when it names the playback on screen and that title is no
 * longer admitted.
 */
internal fun HubViewModel.namesRefusedPlayback(title: String): Boolean {
    val meta = liveSession()?.meta ?: return false
    return !admitsTitle(meta) && meta.title.equals(title.trim(), ignoreCase = true)
}

/** Main only, after the lists were filtered. */
internal fun HubViewModel.closeExpiredTitleSurfaces() {
    closeExpiredVoice()
    _toastMessage.value = null // it may name a title
    leaveExpiredDetails()
    kidsRatings.expiries.update { it + 1 }
}

/**
 * Cards and messages carry only words, so any expiry closes them. A request still being looked up is dropped too: it
 * was admitted on evidence that may be the one that ran out.
 */
private fun HubViewModel.closeExpiredVoice() {
    when (voiceController.state.value) {
        is VoiceSessionState.ResolvedRecap,
        is VoiceSessionState.ResolvedMovieAnswer,
        is VoiceSessionState.Clarifying -> voiceController.reset()
        is VoiceSessionState.Processing -> cancelPendingVoiceLookups()
        else -> Unit
    }
}

/** Removes Detail pages of titles no longer admitted, on screen and in history, with everything they loaded. */
private fun HubViewModel.leaveExpiredDetails() {
    fun expired(route: HubRoute) = route is HubRoute.Detail && !admitsTitle(route.meta)
    val leaving = backStack.lastOrNull()?.let(::expired) == true

    val held = _detailState.value.meta
    if (held != null && !admitsTitle(held)) {
        listOf(detailJob, seasonJob, streamsJob, episodeStreamJob, collectionJob, recapJob, explainEndingJob)
            .forEach { it?.cancel() }
        cancelDetailWarmUp()
        _collectionInfo.value = null
        _detailState.value = HubDetailUiState()
    }
    backStack.removeAll(::expired)
    if (!leaving) return

    resolveJob?.cancel() // asked from the page being left
    resolveJob = null
    startSession.cancel()
    val top = backStack.last()
    showRoute(top)
    when (top) {
        HubRoute.Home, HubRoute.Library -> refreshContinueWatchingAndCreds()
        is HubRoute.Detail -> if (_detailState.value.meta?.tmdbId != top.meta.tmdbId) loadDetails(top.meta)
        else -> Unit
    }
    showToast(str(R.string.viewer_title_unavailable))
}
