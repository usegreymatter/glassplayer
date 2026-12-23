package com.glassplayer.tv.hub.ui

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The Search screen and every request that can still write to it (typed, chip, browse, next page, voice).
 * Invariant: all of it belongs to the profile that asked. A request captures who asked when it starts, and a
 * viewer change cancels every request and empties the screen ([endForViewerChange]). A voice listen is
 * owned by VoiceAttemptOwner, which the same viewer change ends.
 */
internal class ProfileSearchSession(
    private val state: MutableStateFlow<HubSearchUiState>,
    private val heading: MutableStateFlow<String?>
) {
    var searchJob: Job? = null
    var searchMoreJob: Job? = null
    var voiceTranscriptJob: Job? = null
    var pagination: SearchPaginationSource? = null
    /** Asks the last search again (language reload); the argument says whether it was still in flight. */
    var replay: ((Boolean) -> Unit)? = null

    /** Empties the Search screen, keeping the All / Movies / Shows tab. */
    fun clear() {
        replay = null
        searchJob?.cancel()
        searchMoreJob?.cancel()
        pagination = null
        heading.value = null
        state.update { HubSearchUiState(selectedType = it.selectedType) }
    }

    /** The viewer changed: nothing asked or shown so far carries over, the tab included. */
    fun endForViewerChange() {
        voiceTranscriptJob?.cancel()
        clear()
        state.value = HubSearchUiState()
    }
}

/**
 * Reads the asking profile BEFORE [ask] suspends and hands that id to [record], whoever is active by then.
 */
internal suspend fun <T> answerForAsker(
    activeProfileId: () -> String,
    ask: suspend () -> T,
    record: (askerId: String, answer: T) -> Unit
): T {
    val askerId = activeProfileId()
    val answer = ask()
    record(askerId, answer)
    return answer
}
