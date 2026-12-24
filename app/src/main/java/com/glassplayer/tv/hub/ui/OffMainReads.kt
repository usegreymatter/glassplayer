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
    /** Number of the navigation on screen. Only [showRoute] moves it. */
    var navigation = 0L
}

/**
 * Changes screens. Data that fills in later (cast, more posters) writes the route directly instead, so it
 * stays the same navigation.
 */
internal fun HubViewModel.showRoute(route: HubRoute) {
    offMain.navigation++
    _currentRoute.value = route
}

/** Reads off Main. Null when the viewer navigated meanwhile: the caller must not act. */
internal suspend fun <T : Any> HubViewModel.readWhileHere(read: () -> T): T? {
    val startedOn = offMain.navigation
    val value = withContext(offMain.io) { read() }
    return value.takeIf { offMain.navigation == startedOn }
}

/**
 * Takes the start session for a newer play request, then drops the one still resolving, including its
 * spinner. A replacement is not an exit: the viewer's next Back must work.
 */
internal fun HubViewModel.supersedeResolve() {
    startSession.begin()
    dropResolve()
}

/** Cancels the resolve in flight and its spinner. Anything that replaces [HubViewModel.resolveJob] calls this. */
internal fun HubViewModel.dropResolve() {
    val previous = resolveJob?.takeIf { it.isActive } ?: return
    previous.cancel()
    _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
}

/** False once a newer resolve has taken over: [job] then leaves the spinner and startup timing alone. */
internal fun HubViewModel.holdsResolve(job: Job?): Boolean = resolveJob == null || ownsSpinner(resolveJob, job)

internal fun HubViewModel.clearResolving(job: Job?) {
    if (holdsResolve(job)) _detailState.update { it.copy(isResolvingStream = false, resolvingStatus = null) }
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
        if (mayPublishViewer(active, list)) _activeProfile.value = active
    }
}
