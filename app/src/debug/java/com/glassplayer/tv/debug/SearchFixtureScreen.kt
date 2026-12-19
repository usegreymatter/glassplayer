package com.glassplayer.tv.debug

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.ui.HubSearchScreen
import com.glassplayer.tv.hub.ui.HubSearchUiState
import com.glassplayer.tv.hub.ui.PersonSummary

private const val FILMS = 18
private const val SHOWS = 14 // every tab fills two rows of six

/**
 * DEBUG ONLY: the Search screen over fixture data.
 * `--es screen search --es state person|person_films|person_shows|comedy|empty` (default person).
 */
@Composable
internal fun SearchFixtureScreen(stateName: String, person: String, longTitle: String, onClose: () -> Unit) {
    val comedy = stringResource(R.string.home_search_heading_movies, stringResource(R.string.home_row_genre_comedy))
    var state by remember(stateName, comedy) { mutableStateOf(searchFixture(stateName, person, longTitle, comedy)) }

    HubSearchScreen(
        state = state,
        initialType = state.selectedType,
        onTypeChanged = { state = state.copy(selectedType = it) },
        onBack = onClose,
        onQueryChange = { state = state.copy(query = it) },
        onClearQuery = { state = HubSearchUiState() },
        onSelectQuickChip = { _, _, _ -> },
        onOpenDetails = {},
        onVoiceClick = {},
        onBrowseByGenre = { _, _, label -> state = state.copy(activeChip = label, query = "", personSummary = null) },
        onBrowseByProvider = { _, _ -> },
        onBrowseByVibe = { _, _ -> },
        activeBrowseHeading = state.activeChip,
        recentSearches = listOf(person, "Sample Film 2", "Sample Film 7")
    )
}

private fun searchFixture(name: String, person: String, longTitle: String, comedyHeading: String): HubSearchUiState {
    fun titles(count: Int, type: String, firstId: Int) = (0 until count).map {
        val number = firstId + it
        MediaItemMeta(
            tmdbId = number,
            mediaType = type,
            // "Sample Film 2..12" are the titles the Arabic coverage gate knows as seed data.
            title = if (number == 3) longTitle else "Sample Film ${2 + number % 11}",
            year = 2024 - it % 12,
            rating = 7.5
        )
    }
    val films = titles(FILMS, "movie", 1)
    // Sorted by year, so shows sit among the films on the "All" tab like a real filmography.
    val credits = (films + titles(SHOWS, "tv", FILMS + 1)).sortedByDescending { it.year }
    val personState = HubSearchUiState(
        query = person,
        results = credits,
        personSummary = PersonSummary(name = person, photoUrl = null, films = FILMS, shows = SHOWS)
    )
    return when (name) {
        "person_films" -> personState.copy(selectedType = "movie")
        "person_shows" -> personState.copy(selectedType = "tv")
        "comedy" -> HubSearchUiState(results = titles(24, "movie", 1), activeChip = comedyHeading, selectedType = "movie")
        "empty" -> HubSearchUiState()
        else -> personState
    }
}
