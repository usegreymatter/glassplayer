package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.browse.BrowseSort
import com.glassplayer.tv.hub.browse.BrowseTile
import com.glassplayer.tv.hub.browse.PickAnswers
import com.glassplayer.tv.hub.browse.PickTime
import com.glassplayer.tv.hub.browse.PickWho
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.RatingStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Admission is asked at publication, a missed expiry is still applied, and a kept player's work has an owner. */
@RunWith(RobolectricTestRunner::class)
class KidsReviewFourContentTest {

    @get:Rule val folder = TemporaryFolder()

    /** Holds the first request that [matches] until [release]; [code] is what it is then answered with. */
    private class Gate(val code: Int = 200, val matches: (HttpUrl) -> Boolean) {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
    }

    @Volatile private var gate: Gate? = null

    /** JSON by path and query; anything not answered here is an empty result. */
    @Volatile private var answers: (HttpUrl) -> String? = { null }

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalClient: Any
    private val sharedField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }

    private val transport = Interceptor { chain ->
        val url = chain.request().url
        val held = gate?.takeIf { it.arrived.count > 0L && it.matches(url) }
        if (held != null) {
            held.arrived.countDown()
            held.release.await(20, TimeUnit.SECONDS)
        }
        Response.Builder()
            .request(chain.request())
            .protocol(Protocol.HTTP_1_1)
            .code(held?.code ?: 200)
            .message("test")
            .body((answers(url) ?: "{\"results\":[]}").toResponseBody("application/json".toMediaType()))
            .build()
    }

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
        originalClient = sharedField.get(null)!!
        sharedField.set(null, OkHttpClient.Builder().addInterceptor(transport).build())
    }

    @After fun tearDown() {
        gate?.release?.countDown()
        opened.forEach { it.close() }
        opened.clear()
        sharedField.set(null, originalClient)
        FakeAndroidKeyStore.uninstall()
    }

    private fun viewModel(kids: Boolean): HubViewModel {
        val vm = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }
        vm.keyStore.setTmdbApiKey("0123456789abcdef0123456789abcdef")
        if (kids) assertTrue(vm.toggleProfileKidsMode(vm.activeProfile.value.id))
        return vm
    }

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(2)
        }
        assertTrue("timed out", done())
    }

    private fun hold(code: Int = 200, matches: (HttpUrl) -> Boolean): Gate = Gate(code, matches).also { gate = it }

    private fun HubViewModel.rate(tmdbId: Int, certification: String) =
        kidsRatings.store.put("movie", tmdbId, RatingEvidence(certification, listOf("Family")))

    private fun entry(id: Int, title: String = "Title $id") =
        "{\"id\":$id,\"media_type\":\"movie\",\"title\":\"$title\",\"release_date\":\"2000-01-01\"," +
            "\"original_language\":\"en\",\"genre_ids\":[10751],\"vote_average\":8.0,\"vote_count\":5000," +
            "\"popularity\":50,\"poster_path\":\"/p$id.jpg\",\"backdrop_path\":\"/b$id.jpg\"," +
            "\"overview\":\"o\",\"adult\":false,\"character\":\"Lead\"}"

    private fun results(vararg entries: String) = "{\"results\":[${entries.joinToString(",")}]}"

    private fun ratingOf(id: Int): (HttpUrl) -> Boolean = {
        it.encodedPath == "/3/movie/$id" && it.queryParameter("append_to_response") == "release_dates"
    }

    private fun ratingJson(id: Int) =
        "{\"id\":$id,\"genres\":[],\"release_dates\":{\"results\":[{\"iso_3166_1\":\"US\"," +
            "\"release_dates\":[{\"certification\":\"PG\"}]}]}}"

    private fun discoverPage(page: Int): (HttpUrl) -> Boolean = {
        it.encodedPath == "/3/discover/movie" && it.queryParameter("page") == page.toString()
    }

    private fun film(id: Int) =
        MediaItemMeta(tmdbId = id, mediaType = "movie", title = "Title $id", certification = "PG")

    // --- F5: browse paging ---

    private fun HubViewModel.gridWithOneTitle() {
        val grid = BrowseGridState(BrowseTile.Genre(10751), "movie", BrowseSort.POPULAR, items = listOf(film(1)), page = 1)
        browse.state.value = BrowseUiState(owner = browseOwner(), grid = grid)
    }

    private fun nextPageWhileTheFirstTitleStopsBeingAdmitted(kids: Boolean, code: Int = 200): List<Int> {
        val vm = viewModel(kids)
        vm.rate(1, "PG")
        vm.rate(2, "PG")
        vm.gridWithOneTitle()
        answers = { if (discoverPage(2)(it)) results(entry(2)) else null }
        val held = hold(code, discoverPage(2))
        vm.loadMoreBrowse()
        pumpUntil { held.arrived.count == 0L }
        vm.rate(1, "R")
        held.release.countDown()
        pumpUntil { vm.browse.gridJob?.isCompleted == true }
        return vm.browse.state.value.grid!!.items.map { it.tmdbId }
    }

    @Test fun aNextPageDoesNotRepublishATitleNoLongerAdmitted() {
        assertEquals(listOf(2), nextPageWhileTheFirstTitleStopsBeingAdmitted(kids = true))
    }

    @Test fun aFailedPageDoesNotRestoreATitleNoLongerAdmitted() {
        assertEquals(emptyList<Int>(), nextPageWhileTheFirstTitleStopsBeingAdmitted(kids = true, code = 500))
    }

    @Test fun anAdultKeepsEveryPage() {
        assertEquals(listOf(1, 2), nextPageWhileTheFirstTitleStopsBeingAdmitted(kids = false))
    }

    // --- F5: Quick Picks ---

    private fun picksWhileTheFirstTitleStopsBeingAdmitted(kids: Boolean): List<Int> {
        val vm = viewModel(kids)
        vm.rate(1, "PG")
        vm.rate(2, "PG")
        answers = { url ->
            when {
                discoverPage(1)(url) -> results(entry(1), entry(2))
                url.encodedPath == "/3/movie/1" -> "{\"id\":1,\"title\":\"Title 1\",\"runtime\":90,\"genres\":[]}"
                url.encodedPath == "/3/movie/2" -> "{\"id\":2,\"title\":\"Title 2\",\"runtime\":90,\"genres\":[]}"
                else -> null
            }
        }
        val held = hold { it.encodedPath == "/3/movie/2" }
        // An adult picking for Kids is offered only titles that carry a rating, and adults cause no rating lookup.
        val who = if (kids) PickWho.KIDS else PickWho.ME
        vm.loadPicks(PickAnswers(BrowseTile.Genre(10751), PickTime.ANY, who))
        pumpUntil { held.arrived.count == 0L }
        vm.rate(1, "R")
        held.release.countDown()
        pumpUntil { vm.browse.pickJob?.isCompleted == true }
        return vm.browse.state.value.pick.picks.map { it.tmdbId }.sorted()
    }

    @Test fun quickPicksAreAskedAgainAfterTheRuntimeLookups() {
        assertEquals(listOf(2), picksWhileTheFirstTitleStopsBeingAdmitted(kids = true))
    }

    @Test fun anAdultGetsBothQuickPicks() {
        assertEquals(listOf(1, 2), picksWhileTheFirstTitleStopsBeingAdmitted(kids = false))
    }

    // --- F5: Search ---

    private fun searchWhileTheDirectHitStopsBeingAdmitted(kids: Boolean): List<Int> {
        val vm = viewModel(kids)
        vm.rate(1, "PG")
        answers = { url ->
            when {
                url.encodedPath == "/3/search/multi" -> results(entry(1, "Tom Hanks Story"))
                url.encodedPath == "/3/search/person" ->
                    results("{\"id\":9,\"name\":\"Tom Hanks\",\"known_for_department\":\"Acting\"}")
                url.encodedPath == "/3/person/9/combined_credits" -> "{\"cast\":[${entry(3)}],\"crew\":[]}"
                ratingOf(3)(url) -> ratingJson(3)
                else -> null
            }
        }
        // An adult causes no rating lookup, so the credits request is the one held for them.
        val held = hold { if (kids) ratingOf(3)(it) else it.encodedPath == "/3/person/9/combined_credits" }
        var found: List<Int>? = null
        vm.scope.launch {
            found = vm.searchCatalogWithPersonFilmography("Tom Hanks", kids).results.map { it.tmdbId }
        }
        pumpUntil { held.arrived.count == 0L }
        vm.rate(1, "R")
        held.release.countDown()
        pumpUntil { found != null }
        return found!!.sorted()
    }

    @Test fun searchDoesNotMergeADirectHitNoLongerAdmitted() {
        assertEquals(listOf(3), searchWhileTheDirectHitStopsBeingAdmitted(kids = true))
    }

    @Test fun anAdultSearchKeepsBoth() {
        assertEquals(listOf(1, 3), searchWhileTheDirectHitStopsBeingAdmitted(kids = false))
    }

    // --- F5: tile pictures ---

    @Test fun aTilePictureLeavesWithItsTitle() {
        val vm = viewModel(kids = true)
        vm.rate(1, "PG")
        answers = { if (it.encodedPath.startsWith("/3/discover/")) results(entry(1)) else null }
        vm.loadBrowse()
        pumpUntil { vm.browse.artJob?.isCompleted == true }
        assertTrue(vm.browse.state.value.art.values.any { it.endsWith("/b1.jpg") })

        vm.rate(1, "R")
        vm.dropUnadmitted()

        assertFalse(vm.browse.state.value.art.values.any { it.endsWith("/b1.jpg") })
    }

    // --- F6: the expiry schedule ---

    /** Runs the schedule over one rating, then brings a second one after [later] ms. Returns whether it lapsed. */
    private fun lapsedWhenANewRatingArrives(later: Long): Boolean = runBlocking {
        val clock = AtomicLong(1_000_000_000_000L)
        val store = RatingStore(File(folder.root, "ratings.json"), clock::get)
        store.put("movie", 1, RatingEvidence("PG", emptyList()))
        val waits = AtomicInteger()
        val waiting = CompletableDeferred<Unit>()
        val waitingAgain = CompletableDeferred<Unit>()
        val lapsed = CompletableDeferred<Unit>()
        val now = {
            // Read once before each wait, and once more to see whether an earlier wait was overtaken.
            if (waits.incrementAndGet() == 1) waiting.complete(Unit) else waitingAgain.complete(Unit)
            clock.get()
        }
        val job = launch(Dispatchers.Default) {
            followRatingExpiries(store, now) { lapsed.complete(Unit) }
        }
        assertNotNull(withTimeoutOrNull(5_000) { waiting.await() })
        clock.addAndGet(later)
        store.put("movie", 2, RatingEvidence("PG", emptyList()))
        assertNotNull(withTimeoutOrNull(5_000) { waitingAgain.await() })
        val result = withTimeoutOrNull(1_000) { lapsed.await() } != null
        job.cancelAndJoin()
        result
    }

    @Test fun aRatingThatArrivesAfterAMissedExpiryDoesNotCancelItsCleanup() {
        assertTrue(lapsedWhenANewRatingArrives(later = RatingStore.FOUND_TTL_MS + 1L))
    }

    @Test fun aRatingThatArrivesBeforeTheExpiryAppliesNothing() {
        assertFalse(lapsedWhenANewRatingArrives(later = 1_000L))
    }

    // --- F9: work a retained player started ---

    private fun resultOfHeldWork(toggle: Boolean): String? {
        val vm = viewModel(kids = false)
        val held = CompletableDeferred<String>()
        var done = false
        var result: String? = null
        vm.scope.launch {
            result = vm.forCurrentViewer { held.await() }
            done = true
        }
        if (toggle) assertTrue(vm.toggleProfileKidsMode(vm.activeProfile.value.id))
        held.complete("subtitle")
        pumpUntil { done }
        return result
    }

    @Test fun aResultForThePreviousViewerIsDropped() {
        assertNull(resultOfHeldWork(toggle = true))
    }

    @Test fun theSameViewerGetsTheResult() {
        assertEquals("subtitle", resultOfHeldWork(toggle = false))
    }

    @Test fun audioAttachedAcrossAKidsToggleIsTakenBack() {
        val vm = viewModel(kids = false)
        val request = Any()
        val work = vm.retainedWork(request, "a") { request to "a" }
        var undone = 0
        assertTrue(work.keeps(applied = true) { undone++ })
        assertEquals(0, undone)

        assertTrue(vm.toggleProfileKidsMode(vm.activeProfile.value.id))

        assertFalse(work.keeps(applied = true) { undone++ })
        assertEquals(1, undone)
        assertTrue(work.samePlayback())
    }

    @Test fun aReplacedSourceIsLeftAlone() {
        val vm = viewModel(kids = false)
        val request = Any()
        var source = "a"
        val work = vm.retainedWork(request, source) { request to source }
        source = "b"
        var undone = 0

        assertFalse(work.keeps(applied = true) { undone++ })
        assertEquals(0, undone)
    }
}
