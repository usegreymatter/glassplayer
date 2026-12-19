package com.glassplayer.phone.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.glassplayer.phone.data.LibraryRepository
import com.glassplayer.phone.data.TmdbApi
import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DetailModel(val media: MediaItemMeta, val inWatchlist: Boolean, val markedWatched: Boolean = false)

class DetailViewModel(private val library: LibraryRepository, private val tmdb: TmdbApi) : ViewModel() {
    private val _state = MutableStateFlow<UiState<DetailModel>>(UiState.Loading)
    val state: StateFlow<UiState<DetailModel>> = _state.asStateFlow()
    private val _actionError = MutableStateFlow<UiState.Failure?>(null)
    val actionError: StateFlow<UiState.Failure?> = _actionError.asStateFlow()
    private var loading: Job? = null
    private var action: Job? = null

    fun load(tmdbId: Int, mediaType: String) {
        loading?.cancel()
        _actionError.value = null
        loading = viewModelScope.launch {
            _state.value = UiState.Loading
            _state.value = uiStateOf {
                coroutineScope {
                    val media = async { tmdb.details(tmdbId, mediaType) }
                    val listed = async { library.isInWatchlist(tmdbId, mediaType) }
                    DetailModel(media.await(), listed.await())
                }
            }
        }
    }

    fun toggleWatchlist() = act { model ->
        val media = model.media
        if (model.inWatchlist) {
            library.removeFromWatchlist(media.tmdbId, media.mediaType)
        } else {
            library.addToWatchlist(media.tmdbId, media.mediaType)
        }
        model.copy(inWatchlist = !model.inWatchlist)
    }

    /** For a show, leaving out [season] and [episode] marks the whole show as watched. */
    fun markWatched(season: Int? = null, episode: Int? = null) = act { model ->
        library.markWatched(model.media.tmdbId, model.media.mediaType, season, episode)
        model.copy(markedWatched = true)
    }

    /** One write at a time, so a double tap cannot send two. */
    private fun act(write: suspend (DetailModel) -> DetailModel) {
        val model = (_state.value as? UiState.Ready<DetailModel>)?.data ?: return
        if (action?.isActive == true) return
        action = viewModelScope.launch {
            _actionError.value = null
            when (val result = uiStateOf { write(model) }) {
                is UiState.Failure -> _actionError.value = result
                // Ignore a late answer if the screen has moved to another title.
                else -> _state.update { if (it == UiState.Ready(model)) result else it }
            }
        }
    }
}
