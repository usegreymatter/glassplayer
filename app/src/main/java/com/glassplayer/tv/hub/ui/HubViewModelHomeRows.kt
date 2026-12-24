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
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.ViewerGate
import com.glassplayer.tv.hub.policy.admit
import kotlinx.coroutines.flow.update
import com.glassplayer.tv.hub.home.newEpisodeMetas
import com.glassplayer.tv.hub.home.parseTitleKey
import com.glassplayer.tv.hub.home.recommendationSeeds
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
    // Their loads are cancelled or stale after the reset and will not clear these.
    isLoadingProvider = false,
    isLoadingMoreProvider = false,
    isLoadingMoreTrendingMovies = false,
    isLoadingMoreTrendingShows = false,
    heroMeta = null,
    autoRetriesExhausted = false
)

/** Gathers the already-fetched inputs for [HomeRowBuilder]; no I/O. */
internal fun buildHomeInputs(
    home: HubHomeUiState,
    watchlist: List<WatchlistItem>,
    watchedKeys: Set<String>,
    hiddenKeys: Set<String>,
    profile: UserProfile,
    hasApiKey: Boolean,
    newEpisodeBadges: Map<Int, String> = emptyMap()
): HomeInputs {
    // Everything stored in state was admitted at store time; this read-side pass is the idempotent safety net for knownMeta.
    val decks = if (profile.isKids) home.spatialDeckItems.mapValues { (k, v) -> admit(v, profile, deckAdmitSource(k, hasApiKey)) } else home.spatialDeckItems
    val trendingSource = trendingAdmitSource(hasApiKey)
    val catalog: List<MediaItemMeta> =
        admit(home.trendingMovies + home.trendingShows, profile, trendingSource) +
            decks.values.flatten() + admit(home.providerPicks, profile, AdmitSource.RAW)
    val known = HashMap<String, MediaItemMeta>(catalog.size * 2)
    catalog.forEach { known.putIfAbsent(titleKey(it.mediaType, it.tmdbId), it) }
    // A heading names its seed. Kids get that name only from the admitted catalog, never from stored history.
    fun seedTitle(seed: String): String? = known[seed]?.takeIf { !profile.isKids || ViewerGate.isAllowedForKids(it) }?.title
        ?: parseTitleKey(seed)?.takeUnless { profile.isKids }?.let { (type, id) ->
            home.continueWatching.firstOrNull { it.tmdbId == id && it.mediaType.equals(type, true) }?.title
                ?: watchlist.firstOrNull { it.tmdbId == id && it.mediaType.equals(type, true) }?.title
        }
    val historyKeys = HashSet<String>(watchedKeys).apply {
        recommendationSeeds(home.continueWatching, Int.MAX_VALUE).forEach { add(titleKey(it.mediaType, it.tmdbId)) }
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
        trendingMovies = admit(home.trendingMovies, profile, trendingSource),
        trendingShows = admit(home.trendingShows, profile, trendingSource),
        genreDecks = genreDecks,
        kidsDecks = KIDS_HOME_DECKS.map { (key, label) -> DeckInput(key, label, decks[key].orEmpty()) },
        watchedKeys = watchedKeys,
        hiddenKeys = hiddenKeys,
        knownMeta = known
    )
}

/**
 * Kids: Continue Watching and My List entries that are in no catalog list still get metadata, rated from stored
 * evidence, so an admitted one shows after a restart.
 */
private fun HubViewModel.knownWithStored(inputs: HomeInputs): Map<String, MediaItemMeta> {
    if (!inputs.profile.isKids) return inputs.knownMeta
    val stored = inputs.continueWatching.map {
        MediaItemMeta(it.tmdbId, it.imdbId, it.mediaType, it.title, posterPath = it.posterPath, backdropPath = it.backdropPath)
    } + inputs.watchlist.map {
        MediaItemMeta(tmdbId = it.tmdbId, mediaType = it.mediaType, title = it.title, posterPath = it.posterPath)
    }
    val known = HashMap(inputs.knownMeta)
    admit(kidsStamped(stored), inputs.profile, AdmitSource.RAW)
        .forEach { known.putIfAbsent(titleKey(it.mediaType, it.tmdbId), it) }
    return known
}

/** Home state with [HubHomeUiState.homeRows] filled by the one builder. Rebuilds only when its inputs change. */
internal fun HubViewModel.homeStateWithRows(): Flow<HubHomeUiState> {
    val base = combine(_homeState, _watchlist, _watchedKeys, _hiddenKeys, _activeProfile) { h, wl, w, hid, p ->
        buildHomeInputs(h, wl, w, hid, p, tmdbClient.hasApiKey())
    }
    val rows = combine(base, _newEpisodeBadges, kidsRatings.store.revision) { b, badges, _ ->
        val known = knownWithStored(b)
        b.copy(knownMeta = known, newEpisodes = newEpisodeMetas(badges, b.continueWatching, b.watchlist, known))
    }.distinctUntilChanged().map { HomeRowBuilder.build(it, System.currentTimeMillis()) }.distinctUntilChanged()
    return combine(_homeState, rows) { h, r -> h.copy(homeRows = r) }
}

@Composable
internal fun HubViewModel.collectHomeStateWithRows(): State<HubHomeUiState> {
    val flow = remember(this) { homeStateWithRows() }
    // Synchronous first frame: rows must exist before the spatial stage picks its initial deck.
    val initial = remember(this) {
        val h = _homeState.value
        val inputs = buildHomeInputs(h, _watchlist.value, _watchedKeys.value, _hiddenKeys.value, _activeProfile.value, tmdbClient.hasApiKey(), _newEpisodeBadges.value)
        h.copy(homeRows = HomeRowBuilder.build(inputs, System.currentTimeMillis()))
    }
    return flow.collectAsState(initial = initial)
}

/** Deck keys the home rows will want for this viewer (kids: fixed kids decks; adults: their top history genres). */
internal fun homeDeckKeysToPreload(inputs: HomeInputs): List<String> =
    if (inputs.profile.isKids) inputs.kidsDecks.map { it.deckKey } else inputs.genreDecks.map { it.deckKey }

/** Deck keys preloaded for this viewer. Kids never load the unrated/uncapped "for_you" recommendation deck. */
internal fun homePreloadKeys(inputs: HomeInputs): List<String> =
    (if (inputs.profile.isKids) emptyList() else listOf("for_you")) + homeDeckKeysToPreload(inputs)

/**
 * Which [AdmitSource] a deck's data is: only genre / kids-TV / Arabic-kids / trending decks are server rating-capped;
 * everything else (for_you, byw_*, nextcol_*, provider_*, ...) is raw and needs a known allowed rating for Kids.
 */
internal fun deckAdmitSource(deckKey: String?, hasApiKey: Boolean): AdmitSource = when {
    deckKey == null -> AdmitSource.RAW
    deckKey == "trending_movies" || deckKey == "trending_shows" -> trendingAdmitSource(hasApiKey)
    deckKey == ARABIC_PICKS_DECK || deckKey.startsWith("genre_") || deckKey.startsWith("kidstv_") -> AdmitSource.CAPPED
    else -> AdmitSource.RAW
}

/**
 * Trending data is rating-stamped / capped only on the TMDB path (kids discover). Without a TMDB key
 * TmdbClient.trending returns raw Cinemeta (no rating), so it is RAW: Kids see only known-allowed ratings (fail-closed).
 */
internal fun trendingAdmitSource(hasApiKey: Boolean): AdmitSource = if (hasApiKey) AdmitSource.CAPPED else AdmitSource.RAW

/** Decks that have no next page (single fetch, derived, or per-seed): their poster grid must never try to load more. */
internal fun homeDeckPaginates(deckKey: String): Boolean =
    deckKey != ARABIC_PICKS_DECK && listOf("pick_up_again", "new_episodes", "continue_watching", "my_library", BYW_DECK_PREFIX,
        NEXT_IN_SERIES_PREFIX, NEXT_IN_SERIES_SEED_PREFIX).none { deckKey.startsWith(it) }

/**
 * Reloads everything fetched for the viewer (language change; a viewer change calls it from [crossViewerBoundary]).
 * Bumps the generation so in-flight loads are dropped, cancels profile-scoped jobs (incl. the deck preload), and clears deck caches, hero,
 * taste DNA and new-episode badges. [clearWatched]: also forget the previous viewer's finished-title keys.
 */
internal fun HubViewModel.resetViewerState(clearWatched: Boolean) {
    profileGeneration.incrementAndGet()
    cancelProfileScopedJobs()
    lastNewEpisodeCheckAtMs = 0L
    lastNewEpisodeCheckKey = ""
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
    if (!mayPublishViewer(active, profileStore.getProfiles())) return // KidsPinRules.kt
    val changed = _activeProfile.value.id != active.id
    _activeProfile.value = active
    if (changed) crossViewerBoundary(clearWatched = true, keepPlayer = false)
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
        val inputs = buildHomeInputs(_homeState.value, _watchlist.value, _watchedKeys.value, _hiddenKeys.value, _activeProfile.value, tmdbClient.hasApiKey())
        // "for_you" first (adults only): its per-seed recommendations feed the Because-you-watched rows (no extra calls).
        // Preload loads live in their OWN job slot (deckJobs.preloadJob): they never cancel a user-started deck load.
        for (key in homePreloadKeys(inputs)) {
            if (profileGeneration.get() != gen) return@launch
            if (!_homeState.value.spatialDeckItems[key].isNullOrEmpty()) continue
            loadSpatialDeck(key, fromPreload = true)
            withTimeoutOrNull(10_000L) { deckJobs.preloadJob?.join() }
        }
    }
}
