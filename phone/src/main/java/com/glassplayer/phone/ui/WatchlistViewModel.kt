package com.glassplayer.phone.ui

import androidx.lifecycle.viewModelScope
import com.glassplayer.phone.data.LibraryRepository
import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class WatchlistViewModel(private val library: LibraryRepository) :
    LoadViewModel<List<MediaItemMeta>>(library::watchlist) {

    private val _actionError = MutableStateFlow<UiState.Failure?>(null)
    val actionError: StateFlow<UiState.Failure?> = _actionError.asStateFlow()

    fun add(item: MediaItemMeta) = change { library.addToWatchlist(item.tmdbId, item.mediaType) }

    fun remove(item: MediaItemMeta) = change { library.removeFromWatchlist(item.tmdbId, item.mediaType) }

    /** Call once the error has been shown, so it does not come back with the tab. */
    fun clearActionError() {
        _actionError.value = null
    }

    private fun change(write: suspend () -> Unit) {
        viewModelScope.launch {
            _actionError.value = null
            when (val result = uiStateOf(write)) {
                is UiState.Failure -> _actionError.value = result
                else -> refresh()
            }
        }
    }
}
