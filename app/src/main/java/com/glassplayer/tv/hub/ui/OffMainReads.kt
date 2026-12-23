package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.UserProfile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where store reads run (replaced by tests), and the jobs that own them. */
internal class OffMainReads {
    var io: CoroutineDispatcher = Dispatchers.IO
    var profileJob: Job? = null
}

/** Reads off Main. Null when the viewer changed screen or title meanwhile: the caller must not act. */
internal suspend fun <T : Any> HubViewModel.readWhileHere(read: () -> T): T? {
    val screen = _currentRoute.value.screenIdentity()
    val value = withContext(offMain.io) { read() }
    return value.takeIf { _currentRoute.value.screenIdentity() == screen }
}

/** Which screen and title a route shows. Data that fills in later (cast, more posters) is not part of it. */
private fun HubRoute.screenIdentity(): Any = when (this) {
    is HubRoute.Player -> "player" to session.playbackId
    is HubRoute.Detail -> Triple("detail", meta.mediaType, meta.tmdbId.takeIf { it > 0 } ?: meta.title)
    is HubRoute.PosterGrid -> "grid" to routeKey
    else -> this
}

/** A newer play request replaces the one still resolving, including its spinner. */
internal fun HubViewModel.supersedeResolve() {
    val previous = resolveJob?.takeIf { it.isActive } ?: return
    previous.cancel()
    startSession.cancel()
    _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
}

/** Refreshes the profile picker. A read overtaken by a newer profile change is dropped. */
internal fun HubViewModel.loadProfilePicker(profiles: MutableStateFlow<List<UserProfile>>) {
    offMain.profileJob?.cancel()
    offMain.profileJob = scope.launch {
        val listBefore = profiles.value
        val activeBefore = _activeProfile.value
        val (list, active) = readWhileHere {
            profileStore.getProfiles() to profileStore.getActiveProfile()
        } ?: return@launch
        if (profiles.value !== listBefore || _activeProfile.value !== activeBefore) return@launch
        profiles.value = list
        _activeProfile.value = active
    }
}
