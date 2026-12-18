package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.data.WatchlistItem
import com.glassplayer.tv.hub.home.DeckInput
import com.glassplayer.tv.hub.home.HomeInputs
import com.glassplayer.tv.hub.home.HomeRowBuilder
import com.glassplayer.tv.hub.home.ARABIC_PICKS_DECK
import com.glassplayer.tv.hub.home.BYW_DECK_PREFIX
import com.glassplayer.tv.hub.home.NEXT_IN_SERIES_PREFIX
import com.glassplayer.tv.hub.home.NEXT_IN_SERIES_SEED_PREFIX
import com.glassplayer.tv.hub.policy.ViewerGate
import kotlinx.coroutines.flow.update
import com.glassplayer.tv.hub.home.newEpisodeMetas
import com.glassplayer.tv.hub.home.parseTitleKey
import com.glassplayer.tv.hub.home.seedRecsFromDecks
import com.glassplayer.tv.hub.home.titleKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Genre decks an adult profile may get from its own history: TMDB genre name -> id (all exist as spatial decks). */
internal val HOME_HISTORY_GENRES: Map<String, Int> = mapOf(
    "Action" to 28, "Sci-Fi" to 878, "Comedy" to 35, "Thriller" to 53, "Horror" to 27, "Drama" to 18, "Animation" to 16
)

/** Kids decks in display order: deck key -> fallback label (the UI localises by key, see homeRowTitle). */
internal val KIDS_HOME_DECKS: List<Pair<String, String>> = listOf(
    "genre_10751" to "Family films", "genre_16" to "Animation", "kidstv_10762" to "Kids TV"
)

/** Profile switch / Kids toggle: nothing fetched for the previous viewer may survive (deck caches included). */
internal fun HubHomeUiState.resetForViewer(): HubHomeUiState = copy(
    trendingMovies = emptyList(),
    trendingShows = emptyList(),
    providerPicks = emptyList(),
    spatialDeckItems = emptyMap(),
    spatialDeckPages = emptyMap(),
    spatialDeckHasMore = emptyMap(),
    spatialDeckLoadingKey = null,
    heroMeta = null
)

/** Gathers the already-fetched inputs for [HomeRowBuilder]; no I/O. */
internal fun buildHomeInputs(
    home: HubHomeUiState,
    watchlist: List<WatchlistItem>,
    watchedKeys: Set<String>,
    hiddenKeys: Set<String>,
    profile: UserProfile,
    newEpisodeBadges: Map<Int, String> = emptyMap()
): HomeInputs {
    val decks = home.spatialDeckItems
    val catalog: List<MediaItemMeta> = home.trendingMovies + home.trendingShows + decks.values.flatten() + home.providerPicks
    val known = HashMap<String, MediaItemMeta>(catalog.size * 2)
    catalog.forEach { known.putIfAbsent(titleKey(it.mediaType, it.tmdbId), it) }
    fun seedTitle(seed: String): String? = known[seed]?.title
        ?: parseTitleKey(seed)?.let { (type, id) ->
            home.continueWatching.firstOrNull { it.tmdbId == id && it.mediaType.equals(type, true) }?.title
                ?: watchlist.firstOrNull { it.tmdbId == id && it.mediaType.equals(type, true) }?.title
        }
    val historyKeys = HashSet<String>(watchedKeys).apply {
        home.continueWatching.forEach { add(titleKey(it.mediaType, it.tmdbId)) }
    }
    val history = historyKeys.mapNotNull { known[it.replace('_', ':')] }
    val genreDecks = HomeRowBuilder.topHistoryGenres(history, HOME_HISTORY_GENRES).map { (id, name) ->
        DeckInput("genre_$id", name, decks["genre_$id"].orEmpty())
    }
    return HomeInputs(
        profile = profile,
        continueWatching = home.continueWatching,
        newEpisodes = newEpisodeMetas(newEpisodeBadges, home.continueWatching, watchlist, known),
        becauseYouWatched = seedRecsFromDecks(decks, ::seedTitle),
        arabicPicks = decks[ARABIC_PICKS_DECK].orEmpty(),
        watchlist = watchlist,
        trendingMovies = home.trendingMovies,
        trendingShows = home.trendingShows,
        genreDecks = genreDecks,
        kidsDecks = KIDS_HOME_DECKS.map { (key, label) -> DeckInput(key, label, decks[key].orEmpty()) },
        watchedKeys = watchedKeys,
        hiddenKeys = hiddenKeys,
        knownMeta = known
    )
}

/** Home state with [HubHomeUiState.homeRows] filled by the one builder. Rebuilds only when its inputs change. */
internal fun HubViewModel.homeStateWithRows(): Flow<HubHomeUiState> {
    val base = combine(_homeState, _watchlist, _watchedKeys, _hiddenKeys, _activeProfile) { h, wl, w, hid, p ->
        buildHomeInputs(h, wl, w, hid, p)
    }
    val rows = combine(base, _newEpisodeBadges) { b, badges ->
        b.copy(newEpisodes = newEpisodeMetas(badges, b.continueWatching, b.watchlist, b.knownMeta))
    }.distinctUntilChanged().map { HomeRowBuilder.build(it, System.currentTimeMillis()) }.distinctUntilChanged()
    return combine(_homeState, rows) { h, r -> h.copy(homeRows = r) }
}

@Composable
internal fun HubViewModel.collectHomeStateWithRows(): State<HubHomeUiState> {
    val flow = remember(this) { homeStateWithRows() }
    // Synchronous first frame: rows must exist before the spatial stage picks its initial deck.
    val initial = remember(this) {
        val h = _homeState.value
        val inputs = buildHomeInputs(h, _watchlist.value, _watchedKeys.value, _hiddenKeys.value, _activeProfile.value, _newEpisodeBadges.value)
        h.copy(homeRows = HomeRowBuilder.build(inputs, System.currentTimeMillis()))
    }
    return flow.collectAsState(initial = initial)
}

/** Deck keys the home rows will want for this viewer (kids: fixed kids decks; adults: their top history genres). */
internal fun homeDeckKeysToPreload(inputs: HomeInputs): List<String> =
    if (inputs.profile.isKids) inputs.kidsDecks.map { it.deckKey } else inputs.genreDecks.map { it.deckKey }

/** The one "may this viewer see this title" check for home/grid code paths (adults: always true). */
internal fun MediaItemMeta.allowedFor(profile: UserProfile): Boolean = ViewerGate.isAllowed(this, profile)

/** Decks that have no next page (single fetch, derived, or per-seed): their poster grid must never try to load more. */
internal fun homeDeckPaginates(deckKey: String): Boolean =
    deckKey != ARABIC_PICKS_DECK && listOf("pick_up_again", "new_episodes", "continue_watching", "my_library", BYW_DECK_PREFIX,
        NEXT_IN_SERIES_PREFIX, NEXT_IN_SERIES_SEED_PREFIX).none { deckKey.startsWith(it) }

/**
 * The viewer changed (Kids toggle, active profile deleted): same reset a profile switch does. Bumps the generation so
 * in-flight loads are dropped, cancels profile-scoped jobs (incl. the deck preload), and clears deck caches, hero,
 * taste DNA and new-episode badges. [clearWatched]: also forget the previous viewer's finished-title keys.
 */
internal fun HubViewModel.resetViewerState(clearWatched: Boolean) {
    profileGeneration.incrementAndGet()
    cancelProfileScopedJobs()
    providerPicksCache.clear()
    lastTasteDnaProfileId = null
    _tasteDnaTitle.value = null
    _tasteDnaItems.value = emptyList()
    _newEpisodeBadges.value = emptyMap()
    if (clearWatched) _watchedKeys.value = emptySet()
    _homeState.update { it.resetForViewer() }
}

/** Makes [active] the active profile; when that is a different profile than before, resets everything viewer-scoped. */
internal fun HubViewModel.adoptActiveProfile(active: UserProfile) {
    val changed = _activeProfile.value.id != active.id
    _activeProfile.value = active
    if (changed) resetViewerState(clearWatched = true)
}

/**
 * Fetches the decks the builder needs, one at a time. The whole preload (extras included) is ONE job in
 * [HubViewModel.preloadJob]: a second refreshHome, a profile change or close() cancels it. It waits for each deck's
 * own load job, so a failed or cancelled deck moves on at once instead of stalling the loop.
 */
internal fun HubViewModel.preloadHomeDecks(gen: Long) {
    preloadJob?.cancel()
    preloadJob = scope.launch {
        launch { loadHomeExtras(gen) }
        val inputs = buildHomeInputs(_homeState.value, _watchlist.value, _watchedKeys.value, _hiddenKeys.value, _activeProfile.value)
        // "for_you" first: its per-seed recommendations feed the Because-you-watched rows (no extra calls).
        for (key in listOf("for_you") + homeDeckKeysToPreload(inputs)) {
            if (profileGeneration.get() != gen) return@launch
            if (!_homeState.value.spatialDeckItems[key].isNullOrEmpty()) continue
            loadSpatialDeck(key)
            withTimeoutOrNull(10_000L) { spatialDeckJob?.join() }
        }
    }
}
