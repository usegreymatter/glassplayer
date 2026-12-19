package com.glassplayer.phone.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.glassplayer.phone.data.TmdbApi
import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SearchViewModel(private val tmdb: TmdbApi) : ViewModel() {
    private val _state = MutableStateFlow<UiState<List<MediaItemMeta>>>(UiState.Ready(emptyList()))
    val state: StateFlow<UiState<List<MediaItemMeta>>> = _state.asStateFlow()
    private var job: Job? = null

    /** Call on every keystroke, and again with the same text to retry. */
    fun search(query: String) {
        job?.cancel()
        val text = query.trim()
        if (text.isEmpty()) {
            _state.value = UiState.Ready(emptyList())
            return
        }
        // Loading from the first keystroke, or the pause would read as "nothing found".
        _state.value = UiState.Loading
        job = viewModelScope.launch {
            delay(TYPING_PAUSE_MS)
            _state.value = uiStateOf { tmdb.search(text) }
        }
    }

    private companion object {
        const val TYPING_PAUSE_MS = 300L
    }
}
