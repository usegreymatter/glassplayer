package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Late, expired and failed rating evidence for a Kids viewer. */
@RunWith(RobolectricTestRunner::class)
class KidsRatingFollowUpTest {

    private val opened = mutableListOf<HubViewModel>()
    private val latches = mutableListOf<CountDownLatch>()
    private lateinit var originalLocale: Locale

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        latches.forEach { it.countDown() }
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private fun latch() = CountDownLatch(1).also { latches += it }

    /** A view model whose TMDB answers from [answer] and never leaves the machine. */
    private fun viewModel(answer: (path: String) -> String?): HubViewModel =
        HubViewModel(RuntimeEnvironment.getApplication()).also { vm ->
            opened += vm
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val body = answer(chain.request().url.encodedPath)
                    ?: """{"results":[],"genres":[],"cast":[],"crew":[]}"""
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody()).build()
            }.build()
            val tmdb = TmdbClient(apiKeyProvider = { "test" }, baseUrl = "http://tmdb.invalid", httpClient = http)
            vm.javaClass.getDeclaredField("tmdbClient").apply { isAccessible = true }.set(vm, tmdb)
        }

    private fun HubViewModel.kids() {
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
        _toastMessage.value = null
    }

    private fun movieRating(id: Int, certification: String) =
        """{"id":$id,"genres":[],"release_dates":{"results":[""" +
            """{"iso_3166_1":"US","release_dates":[{"certification":"$certification"}]}]}}"""

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    /** The one job [action] starts on the view model scope. */
    private fun HubViewModel.jobStartedBy(action: HubViewModel.() -> Unit): Job {
        val root = scope.coroutineContext[Job]!!
        val before = root.children.toSet()
        action()
        return (root.children.toSet() - before).single()
    }

    @Test fun aBareDeepLinkWaitsForTheLookupAndThenTheRouteGateDecides() {
        listOf(201 to "R", 202 to "", 203 to "PG").forEach { (id, certification) ->
            val answer = latch()
            val vm = viewModel { path ->
                if (!path.endsWith("/movie/$id")) null
                else {
                    answer.await(10, TimeUnit.SECONDS)
                    movieRating(id, certification)
                }
            }
            if (!vm.activeProfile.value.isKids) vm.kids()
            val route = vm.currentRoute.value

            val job = vm.jobStartedBy { openDeepLink("movie", id) }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(route, vm.currentRoute.value)
            assertNull(vm.toastMessage.value)

            answer.countDown()
            pumpUntil { job.isCompleted }
            if (certification == "PG") {
                assertEquals(id, (vm.currentRoute.value as HubRoute.Detail).meta.tmdbId)
            } else {
                assertEquals(vm.str(R.string.viewer_title_unavailable), vm.toastMessage.value)
                assertEquals(route, vm.currentRoute.value)
            }
        }
    }

    @Test fun aLateDeepLinkAnswerIsDroppedAfterARouteOrViewerChange() {
        val answer = latch()
        val vm = viewModel { path ->
            val id = path.substringAfterLast('/').toIntOrNull()
            if (id != 204 && id != 205) null
            else {
                answer.await(10, TimeUnit.SECONDS)
                movieRating(id, "PG")
            }
        }
        val first = vm.createProfile("Kid", 0xFF4A90E2L, true)
        val second = vm.createProfile("Other kid", 0xFF4A90E2L, true)
        assertTrue(vm.switchProfile(first.id))

        val moved = vm.jobStartedBy { openDeepLink("movie", 204) }
        vm.navigateTo(HubRoute.Search)
        answer.countDown()
        pumpUntil { moved.isCompleted }
        assertEquals(HubRoute.Search, vm.currentRoute.value)

        vm.navigateTo(HubRoute.Home)
        val held = latch()
        val other = viewModel { path ->
            if (!path.endsWith("/movie/206")) null
            else {
                held.await(10, TimeUnit.SECONDS)
                movieRating(206, "PG")
            }
        }
        assertEquals(first.id, other.activeProfile.value.id)
        val switched = other.jobStartedBy { openDeepLink("movie", 206) }
        assertTrue(other.switchProfile(second.id))
        val shown = other.currentRoute.value
        held.countDown()
        pumpUntil { switched.isCompleted }
        assertEquals(shown, other.currentRoute.value)
    }

    @Test fun expiredEvidenceAlsoLeavesOlderGridsAndVoiceChoices() {
        val vm = viewModel { null }
        vm.kids()
        val kept = MediaItemMeta(tmdbId = 301, mediaType = "movie", title = "Kept")
        val gone = MediaItemMeta(tmdbId = 302, mediaType = "movie", title = "Gone")
        listOf(kept, gone).forEach { vm.kidsRatings.store.put("movie", it.tmdbId, RatingEvidence("PG", emptyList())) }
        vm.navigateTo(HubRoute.PosterGrid(title = "Grid", subtitle = "", items = listOf(kept, gone), routeKey = "old"))
        vm.navigateTo(HubRoute.Detail(kept))
        @Suppress("UNCHECKED_CAST")
        val voice = VoiceSessionController::class.java.getDeclaredField("_state").apply { isAccessible = true }
            .get(vm.voiceController) as MutableStateFlow<VoiceSessionState>
        voice.value = VoiceSessionState.Disambiguating(
            prompt = "Which one?", originalQuery = "one",
            candidates = listOf(VoiceMediaCandidate(301, "Kept"), VoiceMediaCandidate(302, "Gone")),
            expiresAtMs = Long.MAX_VALUE
        )

        // What the expiry timer runs once the evidence no longer admits a title.
        vm.kidsRatings.store.put("movie", gone.tmdbId, RatingEvidence(null, emptyList()))
        vm.dropUnadmitted()

        val grid = vm.backStack.filterIsInstance<HubRoute.PosterGrid>().single()
        assertEquals(listOf(301), grid.items.map { it.tmdbId })
        assertEquals(VoiceSessionState.Idle, vm.voiceController.state.value)
    }

    @Test fun retryReloadsAPersonGrid() {
        val ratingsUp = AtomicBoolean()
        fun credit(id: Int) =
            """{"id":$id,"media_type":"movie","title":"Title $id","release_date":"2010-01-01","genre_ids":[18],""" +
                """"poster_path":"/p.jpg","vote_average":7.0,"vote_count":500,"popularity":50,"character":"Hero","order":0}"""
        val vm = viewModel { path ->
            when {
                path.endsWith("/combined_credits") -> """{"cast":[${credit(401)},${credit(402)}],"crew":[]}"""
                path.endsWith("/movie/401") -> movieRating(401, "PG")
                path.endsWith("/movie/402") -> if (ratingsUp.get()) movieRating(402, "PG") else "{}"
                else -> null
            }
        }
        vm.kids()
        fun shown() = (vm.currentRoute.value as? HubRoute.PosterGrid)?.items?.map { it.tmdbId }.orEmpty()

        vm.openPersonCredits(CastMember(personId = 5, name = "Person"))
        pumpUntil { shown().isNotEmpty() }
        assertEquals(listOf(401), shown())

        ratingsUp.set(true)
        vm.retryKidsRatings()
        pumpUntil { shown().size == 2 }
    }

    @Test fun aKeptSeriesContinuesOnceItsRatingArrivesAfterTheSwitch() {
        val answer = latch()
        val vm = viewModel { path ->
            if (!path.endsWith("/tv/5")) null
            else {
                answer.await(10, TimeUnit.SECONDS)
                """{"id":5,"genres":[],"content_ratings":{"results":[{"iso_3166_1":"US","rating":"TV-PG"}]}}"""
            }
        }
        val next = TvEpisodeMeta(seasonNumber = 1, episodeNumber = 2, title = "Two")
        vm.keyStore.saveTorBoxApiKey("test-key")
        vm.keyStore.setPreferredSubtitleLang("off")
        vm.debridProvider = KidsSliceDebrid()
        vm.navigateTo(
            HubRoute.Player(
                HubPlaybackSession(
                    request = MediaRequest(url = "http://127.0.0.1:1/v.mkv", title = "Show"),
                    meta = MediaItemMeta(tmdbId = 5, mediaType = "tv", title = "Show"),
                    season = 1, episode = 1, nextEpisode = next
                )
            )
        )
        vm.kids() // the only thing that can start the lookup
        val kept = (vm.currentRoute.value as HubRoute.Player).session
        vm.prefetchedNextStreams["5:s1e2"] = listOf(RankedStream(ScraperStream(infoHash = "abc", title = "S"), score = 0))

        vm.playNextEpisode(kept)
        assertEquals(vm.str(R.string.viewer_title_unavailable), vm.toastMessage.value)
        assertEquals(kept, (vm.currentRoute.value as HubRoute.Player).session)

        answer.countDown()
        pumpUntil { vm.kidsRatings.store.peek("tv", 5) != null }
        vm.playNextEpisode(kept)
        pumpUntil { (vm.currentRoute.value as? HubRoute.Player)?.session?.episode == 2 }
    }
}
