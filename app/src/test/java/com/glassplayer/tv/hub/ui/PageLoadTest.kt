package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TmdbClient
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
class PageLoadTest {

    private val notice = PageFailureNotice()
    private val applied = mutableListOf<String>()
    private var failures = 0
    private var notices = 0
    private val opened = mutableListOf<HubViewModel>()
    private val controlled = mutableListOf<ControlledTmdb>()
    private lateinit var originalLocale: Locale
    private val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Film")

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        controlled.forEach { it.release.countDown() }
        controlled.clear()
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    /** A TMDB that holds requests on [holdPath] until [release], then answers or fails. */
    private class ControlledTmdb(
        private val holdPath: String,
        private val failAfterHold: Boolean = false,
        private val body: String = """{"results":[],"genres":[]}"""
    ) {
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
                    if (failAfterHold) throw IOException("offline")
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(body.toResponseBody()).build()
            }.build()
        )
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun HubViewModel.controlledTmdb(tmdb: ControlledTmdb): ControlledTmdb {
        controlled += tmdb
        HubViewModel::class.java.getDeclaredField("tmdbClient").apply { isAccessible = true }.set(this, tmdb.client)
        return tmdb
    }

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
        assertTrue("condition never settled", condition())
    }

    private fun trendingGrid() = HubRoute.PosterGrid(
        title = "Trending",
        subtitle = "",
        items = listOf(film),
        deckKey = "trending_movies",
        routeKey = "trending_movies",
        page = 1,
        hasMore = true
    )

    private fun HubViewModel.stackedGrid(): HubRoute.PosterGrid? =
        backStack.filterIsInstance<HubRoute.PosterGrid>().lastOrNull()

    @Test fun detailOpenedMidLoadStillAppliesThePageToTheBackStackedGrid() {
        val vm = viewModel()
        val tmdb = vm.controlledTmdb(ControlledTmdb(
            holdPath = "/trending/movie/week",
            body = """{"results":[{"id":99,"title":"More","original_title":"More","release_date":"2020-01-01","vote_average":7.5,"vote_count":100,"overview":""}],"genres":[]}"""
        ))
        vm.navigateTo(trendingGrid())
        vm.loadMorePosterGrid()
        assertTrue((vm.currentRoute.value as HubRoute.PosterGrid).isLoadingMore)
        pumpUntil { tmdb.asked.count == 0L }

        vm.navigateTo(HubRoute.Detail(film))
        vm.detailJob?.cancel()

        tmdb.release.countDown()
        pumpUntil { vm.stackedGrid()?.isLoadingMore == false }

        val stacked = vm.stackedGrid()!!
        assertEquals(2, stacked.page)
        assertEquals(listOf(77, 99), stacked.items.map { it.tmdbId })

        vm.startSession.begin()
        assertTrue(vm.navigateBack())
        val restored = vm.currentRoute.value as HubRoute.PosterGrid
        assertFalse(restored.isLoadingMore)
        assertEquals(listOf(77, 99), restored.items.map { it.tmdbId })
    }

    @Test fun staleGridFailureDoesNotToastAfterDetailOpened() {
        val vm = viewModel()
        val tmdb = vm.controlledTmdb(ControlledTmdb(
            holdPath = "/trending/movie/week",
            failAfterHold = true
        ))
        vm.navigateTo(trendingGrid())
        vm.loadMorePosterGrid()
        assertTrue((vm.currentRoute.value as HubRoute.PosterGrid).isLoadingMore)
        pumpUntil { tmdb.asked.count == 0L }

        vm.navigateTo(HubRoute.Detail(film))
        vm.detailJob?.cancel()

        tmdb.release.countDown()
        pumpUntil { vm.stackedGrid()?.isLoadingMore == false }

        assertNull(vm.toastMessage.value)
        assertEquals(HubRoute.Detail(film), vm.currentRoute.value)
        vm.startSession.begin()
        assertTrue(vm.navigateBack())
        assertFalse((vm.currentRoute.value as HubRoute.PosterGrid).isLoadingMore)
    }

    private fun load(key: String, fetch: suspend () -> String): Throwable? = runBlocking {
        runCatching {
            loadNextPage(
                key = key,
                notice = notice,
                fetch = fetch,
                apply = { applied += it },
                failed = { failures++ },
                notify = { notices++ }
            )
        }.exceptionOrNull()
    }

    private fun fail(key: String) = load(key) { throw IOException("offline") }

    @Test
    fun successAppliesThePageWithoutFailingOrNotifying() {
        load("a") { "page2" }
        assertEquals(listOf("page2"), applied)
        assertEquals(0, failures)
        assertEquals(0, notices)
    }

    @Test
    fun firstFailureCallsFailedAndNotifies() {
        fail("a")
        assertEquals(1, failures)
        assertEquals(1, notices)
    }

    @Test
    fun consecutiveFailuresOfAKeyNotifyOnlyOnce() {
        repeat(3) { fail("a") }
        assertEquals(3, failures)
        assertEquals(1, notices)
    }

    @Test
    fun aFailureForADifferentKeyNotifiesAgain() {
        fail("a")
        fail("b")
        assertEquals(2, failures)
        assertEquals(2, notices)
    }

    @Test
    fun aSuccessfulLoadLetsTheNextFailureNotifyAgain() {
        fail("a")
        load("a") { "page2" }
        fail("a")
        assertEquals(2, failures)
        assertEquals(2, notices)
    }

    @Test
    fun anotherKeysSuccessDoesNotResetAFailedKeysNotice() {
        fail("a")
        load("b") { "page2" }
        fail("a")
        assertEquals(2, failures)
        assertEquals(1, notices)
    }

    @Test
    fun aKeysOwnSuccessLetsItsNextFailureNotifyAgain() {
        fail("a")
        load("a") { "page2" }
        fail("a")
        assertEquals(2, failures)
        assertEquals(2, notices)
    }

    @Test
    fun cancellationIsRethrownWithoutFailingOrNotifying() {
        val thrown = load("a") { throw CancellationException("superseded") }
        assertEquals(CancellationException::class.java, thrown?.javaClass)
        assertEquals(0, failures)
        assertEquals(0, notices)
    }

    private fun page(strict: Boolean, fetch: suspend () -> List<Int>): Result<List<Int>> =
        runBlocking { runCatching { providerPage(strict, fetch) } }

    @Test
    fun providerPageReturnsTheFetchedListInBothModes() {
        assertEquals(listOf(1, 2), page(strict = false) { listOf(1, 2) }.getOrNull())
        assertEquals(listOf(1, 2), page(strict = true) { listOf(1, 2) }.getOrNull())
    }

    @Test
    fun lenientProviderPageReadsAFailureAsEmpty() {
        assertEquals(emptyList<Int>(), page(strict = false) { throw IOException("offline") }.getOrNull())
    }

    @Test
    fun strictProviderPagePropagatesAFailure() {
        val result = page(strict = true) { throw IOException("offline") }
        assertEquals(IOException::class.java, result.exceptionOrNull()?.javaClass)
    }

    @Test
    fun lenientProviderPagePropagatesCancellation() {
        val result = page(strict = false) { throw CancellationException("superseded") }
        assertEquals(CancellationException::class.java, result.exceptionOrNull()?.javaClass)
    }

    @Test
    fun strictProviderPagePropagatesCancellation() {
        val result = page(strict = true) { throw CancellationException("superseded") }
        assertEquals(CancellationException::class.java, result.exceptionOrNull()?.javaClass)
    }
}
