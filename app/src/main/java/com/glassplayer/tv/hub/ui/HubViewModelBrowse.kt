package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.R
import com.glassplayer.tv.hub.browse.BrowseCatalog
import com.glassplayer.tv.hub.browse.BrowseRowKind
import com.glassplayer.tv.hub.browse.BrowseSort
import com.glassplayer.tv.hub.browse.BrowseTile
import com.glassplayer.tv.hub.browse.PickAnswers
import com.glassplayer.tv.hub.browse.PickStep
import com.glassplayer.tv.hub.browse.PickTime
import com.glassplayer.tv.hub.browse.PickWho
import com.glassplayer.tv.hub.browse.QuickAction
import com.glassplayer.tv.hub.browse.browseQuery
import com.glassplayer.tv.hub.browse.eligiblePicks
import com.glassplayer.tv.hub.browse.excludedFromPicks
import com.glassplayer.tv.hub.browse.isPoorlyRated
import com.glassplayer.tv.hub.browse.pickQuery
import com.glassplayer.tv.hub.data.ContentLanguage
import com.glassplayer.tv.hub.data.FlightRecorder
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.browse
import com.glassplayer.tv.hub.policy.AdmitSource
import com.glassplayer.tv.hub.policy.admit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class BrowseGridState(
    val tile: BrowseTile,
    val mediaType: String,
    val sort: BrowseSort,
    val items: List<MediaItemMeta> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = true,
    val loading: Boolean = false,
    val failed: Boolean = false,
    /** The last load gave up after [BROWSE_EMPTY_PAGE_CAP] filtered-away pages while TMDB still has more. */
    val stalled: Boolean = false
)

internal data class BrowsePickState(
    val answers: PickAnswers = PickAnswers(),
    val picks: List<MediaItemMeta> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false
)

internal data class BrowseUiState(
    /** Profile, Kids flag and language this state was built for; screens ignore a state that is not theirs. */
    val owner: String = "",
    val art: Map<String, String> = emptyMap(),
    val genreNames: Map<Int, String> = emptyMap(),
    val grid: BrowseGridState? = null,
    val pick: BrowsePickState = BrowsePickState()
)

internal class BrowseStore {
    val state = MutableStateFlow(BrowseUiState())

    /** Last focused element per owner and screen. Keyed by owner, so a Kids profile has its own history. */
    val focus = HashMap<String, String>()
    var artJob: Job? = null
    var gridJob: Job? = null
    var pickJob: Job? = null
    var playJob: Job? = null

    fun cancel() {
        artJob?.cancel()
        gridJob?.cancel()
        pickJob?.cancel()
        playJob?.cancel()
        artJob = null
        gridJob = null
        pickJob = null
        playJob = null
    }
}

private const val MAX_BROWSE_PAGE = 500
internal const val BROWSE_EMPTY_PAGE_CAP = 3

/** Gave up on filtered-away pages (cap reached, nothing added) although more pages exist: the grid must not dead-end. */
internal fun browseLoadStalled(added: Int, more: Boolean): Boolean = added == 0 && more
private const val PICK_COUNT = 6

private fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000L

internal fun HubViewModel.browseOwner(): String =
    "${activeProfile.value.id}|${activeProfile.value.isKids}|${ContentLanguage.tag()}"

private fun HubViewModel.syncBrowseOwner() {
    val owner = browseOwner()
    if (browse.state.value.owner == owner) return
    browse.cancel()
    browse.state.value = BrowseUiState(owner = owner)
}

internal fun HubViewModel.openBrowse() {
    navigateTo(BrowseRoute.Main)
    loadBrowse(logOpen = true)
}

/** Localised genre names and the genre tiles' backdrops; fetches only what is still missing. */
internal fun HubViewModel.loadBrowse(logOpen: Boolean = false) {
    syncBrowseOwner()
    if (browse.artJob?.isActive == true) return
    val started = System.nanoTime()
    val profile = activeProfile.value
    browse.artJob = scope.launch {
        if (tmdbClient.hasApiKey()) {
            val tag = ContentLanguage.tag()
            val names = withContext(Dispatchers.IO) {
                tmdbClient.genreCatalog.ensure(tag, tmdbClient::getJson)
                (BrowseCatalog.ADULT_GENRE_IDS + BrowseCatalog.KIDS_GENRE_IDS)
                    .mapNotNull { id -> tmdbClient.genreCatalog.name(tag, id)?.let { id to it } }
                    .toMap()
            }
            browse.state.update { it.copy(genreNames = names) }

            val missing = BrowseCatalog.rows(profile.isKids).first { it.kind == BrowseRowKind.GENRES }.tiles
                .filter { it.id !in browse.state.value.art }
            val popular = coroutineScope {
                missing.map { tile ->
                    async {
                        val type = BrowseCatalog.mediaTypes(tile).first()
                        val items = try {
                            fetchBrowse(tile, type, BrowseSort.POPULAR, 1, profile.isKids)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            emptyList() // the tile keeps its plain face
                        }
                        tile to admit(items, profile, AdmitSource.CAPPED)
                    }
                }.awaitAll()
            }
            val art = LinkedHashMap(browse.state.value.art)
            popular.forEach { (tile, items) ->
                // Two genres often share their top title: give each tile its own picture.
                items.mapNotNull { it.backdropUrl("w780") }.firstOrNull { it !in art.values }?.let { art[tile.id] = it }
            }
            browse.state.update { it.copy(art = art) }
        }
        if (logOpen) {
            FlightRecorder.system(
                "browse_open",
                "kids=${profile.isKids} art=${browse.state.value.art.size} ms=${elapsedMs(started)}"
            )
        }
    }
}

private suspend fun HubViewModel.fetchBrowse(
    tile: BrowseTile,
    mediaType: String,
    sort: BrowseSort,
    page: Int,
    kids: Boolean
): List<MediaItemMeta> {
    val region = withContext(Dispatchers.IO) { keyStore.getWatchRegion() }
    val query = browseQuery(tile, mediaType, sort, page, tmdbClient.todayProvider(), region, kids) ?: return emptyList()
    if (tmdbClient.hasApiKey()) return tmdbClient.browse(query)
    // Without a TMDB key only adult genre tiles have a fallback catalog, one page of it.
    return if (!kids && tile is BrowseTile.Genre && page == 1) {
        tmdbClient.discoverByGenre(mediaType = mediaType, genreId = tile.genreId)
    } else {
        emptyList()
    }
}

internal fun HubViewModel.openBrowseTile(tile: BrowseTile) {
    syncBrowseOwner()
    browse.focus["${browseOwner()}|main"] = tile.id
    browse.focus.remove("${browseOwner()}|grid")
    browse.state.update { it.copy(grid = null) }
    navigateTo(BrowseRoute.Grid(tile))
    ensureBrowseGrid(tile)
}

/** Loads the grid for [tile] unless it is already there; a tile this viewer may not see goes back. */
internal fun HubViewModel.ensureBrowseGrid(tile: BrowseTile) {
    syncBrowseOwner()
    if (!BrowseCatalog.allows(tile, activeProfile.value.isKids)) {
        navigateBack()
        return
    }
    if (browse.state.value.grid?.tile == tile) return
    showBrowseGrid(BrowseGridState(tile, BrowseCatalog.mediaTypes(tile).first(), BrowseCatalog.defaultSort(tile)))
}

internal fun HubViewModel.showBrowseGrid(grid: BrowseGridState) {
    browse.gridJob?.cancel()
    browse.gridJob = null
    browse.state.update { it.copy(grid = grid) }
    loadMoreBrowse(openedAtNs = System.nanoTime())
}

/** The next page. Pages that are filtered away completely are skipped, up to three at a time. */
internal fun HubViewModel.loadMoreBrowse(openedAtNs: Long? = null) {
    val grid = browse.state.value.grid ?: return
    if (!grid.hasMore || browse.gridJob?.isActive == true) return
    val profile = activeProfile.value
    browse.gridJob = scope.launch {
        browse.state.update { it.copy(grid = grid.copy(loading = true, failed = false, stalled = false)) }
        try {
            val seen = grid.items.mapTo(HashSet()) { it.returnKey }
            var page = grid.page
            var more = true
            var added = emptyList<MediaItemMeta>()
            var tries = 0
            while (added.isEmpty() && more && tries < BROWSE_EMPTY_PAGE_CAP) {
                page++
                tries++
                val raw = fetchBrowse(grid.tile, grid.mediaType, grid.sort, page, profile.isKids)
                more = raw.isNotEmpty() && page < MAX_BROWSE_PAGE && tmdbClient.hasApiKey()
                added = admit(raw, profile, AdmitSource.CAPPED)
                    .filterNot { isPoorlyRated(it) || isMetaHidden(it, hiddenKeys.value) || it.returnKey in seen }
                    .distinctBy { it.returnKey }
            }
            browse.state.update {
                it.copy(
                    grid = grid.copy(
                        items = grid.items + added, page = page, hasMore = more, loading = false, failed = false,
                        stalled = browseLoadStalled(added.size, more)
                    )
                )
            }
            if (openedAtNs != null) {
                FlightRecorder.system(
                    "tile_open",
                    "kind=${grid.tile.kind} id=${grid.tile.value} n=${added.size} ms=${elapsedMs(openedAtNs)}"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            browse.state.update { it.copy(grid = grid.copy(loading = false, failed = true, stalled = false)) }
        }
    }
}

private suspend fun HubViewModel.excludedTitles(): Set<String> = withContext(Dispatchers.IO) {
    excludedFromPicks(watchProgressStore.getAllEntries(), watchProgressStore.getContinueWatching(500), computeWatchedKeys())
}

/** "Just play something good": the Surprise Me pool, never a watched title, played straight away. */
internal fun HubViewModel.browseJustPlay() {
    syncBrowseOwner()
    browse.focus["${browseOwner()}|main"] = QuickAction.JUST_PLAY.name
    if (browse.playJob?.isActive == true) return
    val started = System.nanoTime()
    val owner = browseOwner()
    val kids = activeProfile.value.isKids
    browse.playJob = scope.launch {
        val excluded = excludedTitles()
        val pick = surpriseCandidate(excluded, allowWatched = false) ?: freshPick(excluded, kids)
        FlightRecorder.system("just_play", "found=${pick != null} kids=$kids ms=${elapsedMs(started)}")
        // The viewer may have moved on while this was loading.
        if (owner != browseOwner() || currentRoute.value != BrowseRoute.Main) return@launch
        pick?.let { rememberAdmitted(it) } // picked from an admitted pool that the screen state does not keep
        if (pick == null) showToast(str(R.string.browse_nothing_new)) else smartPlay(pick)
    }
}

/** When the home feed has nothing unwatched left: a well-rated title from discover. */
private suspend fun HubViewModel.freshPick(excluded: Set<String>, kids: Boolean): MediaItemMeta? {
    val answers = if (kids) {
        PickAnswers(BrowseTile.Genre(10751), PickTime.ANY, PickWho.KIDS)
    } else {
        PickAnswers(BrowseTile.Mood(TmdbClient.DiscoveryVibe.CRITICS_8_PLUS), PickTime.ANY, PickWho.ME)
    }
    val query = pickQuery(answers, 1, tmdbClient.todayProvider(), kids) ?: return null
    val items = try {
        tmdbClient.browse(query)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        emptyList()
    }
    return eligiblePicks(admit(items, activeProfile.value, AdmitSource.CAPPED), excluded, kids)
        .filterNot { isMetaHidden(it, hiddenKeys.value) }
        .randomOrNull()
}

internal fun HubViewModel.openBrowsePick() {
    syncBrowseOwner()
    browse.focus["${browseOwner()}|main"] = QuickAction.HELP_PICK.name
    browse.focus.remove("${browseOwner()}|pick")
    browse.pickJob?.cancel()
    browse.state.update { it.copy(pick = BrowsePickState()) }
    navigateTo(BrowseRoute.Pick)
}

internal fun HubViewModel.answerPick(answers: PickAnswers) {
    browse.pickJob?.cancel()
    browse.focus.remove("${browseOwner()}|pick")
    browse.state.update { it.copy(pick = BrowsePickState(answers = answers)) }
    if (answers.step == PickStep.DONE) loadPicks(answers)
}

/** One question back; false when Back should leave the screen. */
internal fun HubViewModel.pickBack(): Boolean {
    val previous = browse.state.value.pick.answers.back(activeProfile.value.isKids) ?: return false
    answerPick(previous)
    return true
}

internal fun HubViewModel.loadPicks(answers: PickAnswers) {
    browse.pickJob?.cancel()
    val started = System.nanoTime()
    val profile = activeProfile.value
    val time = answers.time ?: return
    browse.pickJob = scope.launch {
        browse.state.update { it.copy(pick = BrowsePickState(answers = answers, loading = true)) }
        try {
            val excluded = excludedTitles()
            val region = withContext(Dispatchers.IO) { keyStore.getWatchRegion() }
            val picks = ArrayList<MediaItemMeta>(PICK_COUNT)
            var failures = 0
            var page = 0
            while (picks.size < PICK_COUNT && page < 4) {
                page++
                val query = pickQuery(answers, page, tmdbClient.todayProvider(), profile.isKids) ?: break
                val raw = tmdbClient.browse(query)
                if (raw.isEmpty()) break
                val candidates = eligiblePicks(
                    admit(raw, profile, AdmitSource.CAPPED), excluded, answers.who == PickWho.KIDS
                ).filterNot { item -> isMetaHidden(item, hiddenKeys.value) || picks.any { it.tmdbId == item.tmdbId } }
                for (chunk in candidates.chunked(PICK_COUNT)) {
                    if (picks.size >= PICK_COUNT) break
                    // Discover pages carry no runtime; the reason line shows the real one.
                    val looked = coroutineScope {
                        chunk.map { item -> async { item to movieRuntime(item.tmdbId, region) } }.awaitAll()
                    }
                    failures += looked.count { it.second is RuntimeLookup.Failed }
                    // A failed lookup keeps the candidate: TMDB already filtered it by runtime in the query.
                    picks.addAll(
                        looked.filter { admitPick(time, it.second) }
                            .map { (item, lookup) -> item.copy(runtimeMin = (lookup as? RuntimeLookup.Found)?.min) }
                            .take(PICK_COUNT - picks.size)
                    )
                }
            }
            browse.state.update {
                it.copy(pick = BrowsePickState(answers = answers, picks = picks, failed = shouldFailPicks(picks.isEmpty(), failures)))
            }
            FlightRecorder.system(
                "quick_pick",
                "mood=${answers.mood?.value} time=${time.name} who=${answers.who?.name} n=${picks.size} ms=${elapsedMs(started)}"
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            browse.state.update { it.copy(pick = BrowsePickState(answers = answers, failed = true)) }
        }
    }
}

/** A runtime lookup is either answered (the runtime may still be unknown) or failed; the two must never look alike. */
internal sealed interface RuntimeLookup {
    data class Found(val min: Int?) : RuntimeLookup
    object Failed : RuntimeLookup
}

/** A found runtime must fit the answer; a failed lookup keeps the candidate, TMDB already filtered it by runtime. */
internal fun admitPick(time: PickTime, lookup: RuntimeLookup): Boolean = when (lookup) {
    is RuntimeLookup.Found -> time.accepts(lookup.min)
    RuntimeLookup.Failed -> true
}

/** No picks and at least one failed lookup is an error with Retry, not "no unwatched match". */
internal fun shouldFailPicks(picksEmpty: Boolean, failures: Int): Boolean = picksEmpty && failures > 0

private suspend fun HubViewModel.movieRuntime(tmdbId: Int, region: String): RuntimeLookup = try {
    RuntimeLookup.Found(tmdbClient.movieSummary(tmdbId, region).meta.runtimeMin)
} catch (ce: CancellationException) {
    throw ce
} catch (_: Exception) {
    RuntimeLookup.Failed
}
