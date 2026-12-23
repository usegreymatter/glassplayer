package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TmdbClient
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Invariant: an answer that arrives after its viewer changed causes no toast, state write or navigation. */
@RunWith(RobolectricTestRunner::class)
class ProducerStampTest {

    private val opened = mutableListOf<HubViewModel>()
    private val held = mutableListOf<HeldTmdb>()
    private lateinit var originalLocale: Locale
    private val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Film")

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        held.forEach { it.release.countDown() }
        held.clear()
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    /** A TMDB that never touches the network. Requests whose path contains [holdPath] wait for [release]. */
    private class HeldTmdb(private val holdPath: String) {
        val asked = CountDownLatch(1)
        val release = CountDownLatch(1)

        val client = TmdbClient(
            apiKeyProvider = { "test" },
            baseUrl = "http://tmdb.invalid",
            httpClient = OkHttpClient.Builder().addInterceptor { chain ->
                val path = chain.request().url.encodedPath
                if (path.contains(holdPath)) {
                    asked.countDown()
                    release.await(30, TimeUnit.SECONDS)
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"results":[],"genres":[],"cast":[]}""".toResponseBody()).build()
            }.build()
        )
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun HubViewModel.holdTmdb(path: String): HeldTmdb {
        val tmdb = HeldTmdb(path).also { held += it }
        HubViewModel::class.java.getDeclaredField("tmdbClient").apply { isAccessible = true }.set(this, tmdb.client)
        return tmdb
    }

    private fun HubViewModel.toggleKids() {
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
        _toastMessage.value = null
    }

    /** The jobs [call] started on the ViewModel scope. */
    private fun HubViewModel.startedBy(call: HubViewModel.() -> Unit): Set<Job> {
        val job = scope.coroutineContext[Job]!!
        val before = job.children.toSet()
        call()
        return job.children.toSet() - before
    }

    /** Completed, not merely cancelled: a cancelled job may still be running its last lines. */
    private fun pumpUntilDone(jobs: Set<Job>) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!jobs.all { it.isCompleted }) {
            check(System.nanoTime() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    @Test fun heldPersonCreditsSayAndOpenNothingAfterKidsOn() {
        val vm = viewModel()
        val tmdb = vm.holdTmdb("combined_credits")
        val started = vm.startedBy { openPersonCredits(CastMember(personId = 9, name = "Actor", character = null, profilePath = null)) }
        assertTrue(tmdb.asked.await(10, TimeUnit.SECONDS))
        vm.toggleKids()
        val route = vm.currentRoute.value
        tmdb.release.countDown()
        pumpUntilDone(started)

        assertNull(vm.toastMessage.value)
        assertEquals(route, vm.currentRoute.value)
    }

    @Test fun aHeldMarkWatchedSaysNothingAfterKidsOn() {
        val vm = viewModel()
        // Its publish step is queued for Main, which this thread does not run until the pump below.
        val started = vm.startedBy { markAsWatched(film) }
        vm.toggleKids()
        pumpUntilDone(started)

        assertNull(vm.toastMessage.value)
    }

    @Test fun kidsMoreLikeThisNamesNoUnadmittedTitle() {
        val vm = viewModel()
        val tmdb = vm.holdTmdb("recommendations")
        vm.toggleKids()
        val started = vm.startedBy { openMoreLikeThis(film) }
        assertEquals(vm.str(com.glassplayer.tv.R.string.viewer_finding_similar), vm.toastMessage.value)
        tmdb.release.countDown()
        pumpUntilDone(started)

        assertFalse(vm.toastMessage.value.orEmpty().contains(film.title))
    }

    @Test fun recentSearchesAreHiddenFromKidsAndKeptForTheAdult() {
        val vm = viewModel()
        vm.holdTmdb("nothing-is-held")
        val id = vm.activeProfile.value.id
        vm.recentSearchStore.add(id, "adult words")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("adult words"), vm.recentSearches.value)

        vm.toggleKids()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(vm.recentSearches.value.isEmpty())
        vm.submitSearch("kid words", allowSmartBrain = false)
        vm.clearRecentSearches()
        assertTrue(vm.recentSearches.value.isEmpty())

        vm.toggleKids()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("adult words"), vm.recentSearches.value)
    }
}
