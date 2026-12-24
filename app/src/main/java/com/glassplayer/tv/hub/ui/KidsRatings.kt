package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingLookup
import com.glassplayer.tv.hub.data.RatingStore
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.UserProfile
import com.glassplayer.tv.hub.policy.ViewerGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/*
 * The one source of positive admission for a Kids viewer: stored rating evidence. A certification already on an item,
 * a remembered id, a server cap or a cached list admits nothing by itself.
 */

/** One per view model. [tmdb] is read per request. */
internal class KidsRatings(dir: File, private val tmdb: () -> TmdbClient) {
    val store = RatingStore(File(dir, "kids_ratings.json"))

    /** A lookup failed for the current viewer; the screen shows a neutral line with a retry. */
    val checkFailed = MutableStateFlow(false)

    /** Moves to make stored entries be looked up again. */
    val retries = MutableStateFlow(0)

    /** Moves when expired evidence is applied, for menus a screen holds itself (KidsExpiry.kt). */
    val expiries = MutableStateFlow(0)

    /** By route key: fetches a "More like this", person or provider grid again, already age-gated. Main only. */
    val gridReloads = HashMap<String, suspend (HubRoute.PosterGrid?) -> List<MediaItemMeta>>()

    /** [item] rated from the in-memory evidence only. Safe on the main thread. */
    fun stamped(item: MediaItemMeta): MediaItemMeta =
        KidsRatingAdmit.stamp(item, if (item.tmdbId > 0) store.peek(item.mediaType, item.tmdbId) else null)

    fun allows(item: MediaItemMeta): Boolean = ViewerGate.isAllowedForKids(stamped(item))

    suspend fun rated(items: List<MediaItemMeta>, profile: UserProfile): List<MediaItemMeta> =
        KidsRatingAdmit(RatingLookup(tmdb(), store)).rated(items, profile) { checkFailed.value = true }
}

/**
 * Call before any list is published. Adults get the same list at once, with no request. Kids get it stamped with real
 * ratings, not filtered: the caller's gate does that. Cancelled when the viewer changes.
 */
internal suspend fun HubViewModel.rated(items: List<MediaItemMeta>): List<MediaItemMeta> {
    val profile = activeProfile.value
    if (!profile.isKids || items.isEmpty()) return items
    val viewer = viewerStamp()
    val work = scope.async(viewerJobs + Dispatchers.IO) { kidsRatings.rated(items, profile) }
    val stamped = try {
        work.await()
    } finally {
        work.cancel() // no-op when done; a superseded caller takes its lookups with it
    }
    if (!viewer.isCurrent()) throw CancellationException("viewer changed")
    // A batch waits for its slowest lookup: asked again of the evidence that is current as it is handed out.
    return kidsStamped(stamped)
}

/** [rated] without waiting: stored evidence only. */
internal fun HubViewModel.kidsStamped(items: List<MediaItemMeta>): List<MediaItemMeta> =
    if (!activeProfile.value.isKids) items else items.map { kidsRatings.stamped(it) }

/** Fetches evidence for stored entries (mediaType, tmdbId), so the synchronous gates can answer for them. */
internal suspend fun HubViewModel.lookUpRatings(titles: List<Pair<String, Int>>) {
    try {
        rated(titles.distinct().map { (type, id) -> MediaItemMeta(tmdbId = id, mediaType = type, title = "") })
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive() // only the viewer's work was cancelled, not this caller
    }
}

/** Once per view model, after its state exists. */
internal fun HubViewModel.startKidsRatings() {
    // Continue Watching and My List carry no rating of their own, also after a restart.
    scope.launch {
        combine(
            activeProfile,
            _homeState.map { state -> state.continueWatching.map { it.mediaType to it.tmdbId } }.distinctUntilChanged(),
            _watchlist.map { list -> list.map { it.mediaType to it.tmdbId } }.distinctUntilChanged(),
            kidsRatings.retries
        ) { profile, continued, listed, retry ->
            Triple(profile.id, retry, if (profile.isKids) continued + listed else emptyList())
        }.distinctUntilChanged().collectLatest { (_, _, titles) ->
            if (titles.isNotEmpty()) lookUpRatings(titles)
        }
    }
    // Evidence that runs out takes its titles with it.
    scope.launch(Dispatchers.IO) {
        followRatingExpiries(kidsRatings.store, System::currentTimeMillis) {
            withContext(Dispatchers.Main.immediate) { dropUnadmitted() }
            kidsRatings.retries.update { it + 1 }
        }
    }
}

/**
 * Waits for the next rating to run out, then calls [lapse]. Each new revision restarts the wait, and the rating that
 * brought it may have removed the entry being waited for: a restart first applies a time that has already passed.
 */
internal suspend fun followRatingExpiries(store: RatingStore, now: () -> Long, lapse: suspend () -> Unit) {
    var due: Long? = null
    store.load()
    store.revision.collectLatest {
        val next = store.nextExpiryAtMs()
        val missed = due
        if (missed != null && now() >= missed) {
            lapse()
            due = null
        }
        if (next == null) return@collectLatest
        due = next
        delay((next - now()).coerceAtLeast(0L) + 1L)
        lapse()
        due = null
        store.expired()
    }
}

/** Removes from every published list what the current evidence no longer admits. Adults: nothing. Main only. */
internal fun HubViewModel.dropUnadmitted() {
    if (!activeProfile.value.isKids) return
    fun kept(items: List<MediaItemMeta>) = admittedNow(items)
    _homeState.update { home ->
        home.copy(
            trendingMovies = kept(home.trendingMovies),
            trendingShows = kept(home.trendingShows),
            providerPicks = kept(home.providerPicks),
            spatialDeckItems = home.spatialDeckItems.mapValues { kept(it.value) },
            heroMeta = kept(listOfNotNull(home.heroMeta)).firstOrNull()
        )
    }
    _searchState.update { it.copy(results = kept(it.results)) }
    _tasteDnaItems.value = kept(_tasteDnaItems.value)
    _surprisePick.value = kept(listOfNotNull(_surprisePick.value)).firstOrNull()
    _collectionInfo.value = _collectionInfo.value?.let { it.copy(parts = kept(it.parts)) }
    _detailState.update { detail ->
        val details = detail.details ?: return@update detail
        detail.copy(details = details.copy(recommendations = kept(details.recommendations), similar = kept(details.similar)))
    }
    browse.state.update { state ->
        state.copy(
            grid = state.grid?.let { it.copy(items = kept(it.items)) },
            pick = state.pick.copy(picks = kept(state.pick.picks))
        ).withTileArt(emptyList()) { kept(it) }
    }
    // Also the grids further back in history, and a voice choice strip on screen.
    for (i in backStack.indices) {
        val grid = backStack[i] as? HubRoute.PosterGrid ?: continue
        backStack[i] = grid.copy(items = kept(grid.items))
    }
    updateCurrentPosterGrid { it.copy(items = kept(it.items)) }
    voiceController.closeChoicesUnless { kept(listOf(it.toMediaItemMeta())).isNotEmpty() }
    closeExpiredTitleSurfaces()
    reconcileWatchNext() // the launcher holds its own copy of these rows
}

/**
 * Opens Detail for a title that came from outside every list (deep link). Fresh stored evidence cannot be changed by a
 * lookup, so the route gate decides at once. A Kids viewer without any waits for the lookup, and only if they are still
 * where they were.
 */
internal fun HubViewModel.openRatedDetail(meta: MediaItemMeta) {
    if (admitsTitle(meta) || kidsRatings.store.peek(meta.mediaType, meta.tmdbId) != null) {
        navigateTo(HubRoute.Detail(meta))
        return
    }
    val viewer = viewerStamp()
    val from = currentRoute.value
    scope.launch {
        lookUpRatings(listOf(meta.mediaType to meta.tmdbId))
        if (viewer.isCurrent() && currentRoute.value == from) navigateTo(HubRoute.Detail(meta))
    }
}

/** The retry on the "couldn't check ages" line: loads the screen on view again. */
internal fun HubViewModel.retryKidsRatings() {
    kidsRatings.checkFailed.value = false
    kidsRatings.retries.update { it + 1 }
    when (val route = currentRoute.value) {
        HubRoute.Home -> {
            val provider = _homeState.value.selectedProvider
            providerPicksCache.clear()
            refreshHome()
            selectProvider(provider)
        }
        HubRoute.Search -> searchSession.replay?.invoke(false)
        is HubRoute.Detail -> loadDetails(route.meta)
        is BrowseRoute.Grid -> browse.state.value.grid?.let {
            showBrowseGrid(BrowseGridState(it.tile, it.mediaType, it.sort))
        }
        BrowseRoute.Pick -> browse.state.value.pick.answers.let { if (it.time != null) loadPicks(it) }
        is HubRoute.PosterGrid -> reloadPosterGrid(route)
        else -> Unit
    }
}

/** Adds what a new fetch admits; what is on screen stays, so paging is kept. */
private fun HubViewModel.reloadPosterGrid(shown: HubRoute.PosterGrid) {
    val reload = kidsRatings.gridReloads[shown.routeKey] ?: return
    val viewer = viewerStamp()
    launchForViewer {
        val more = try {
            reload(shown)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            if (viewer.isCurrent()) kidsRatings.checkFailed.value = true // keep the retry on screen
            return@launchForViewer
        }
        if (!viewer.isCurrent()) return@launchForViewer
        updateCurrentPosterGrid { grid ->
            if (grid.routeKey != shown.routeKey) grid
            else grid.copy(items = (grid.items + more).distinctBy { "${it.mediaType}_${it.tmdbId}" })
        }
    }
}
