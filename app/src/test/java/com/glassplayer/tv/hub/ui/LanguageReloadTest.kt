package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.browse.BrowseTile
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import java.io.IOException
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Invariant: a content-language change never strands a loading screen. The Main looper is paused, so a load started
 * before the change is still in flight when the change happens. Every hub request fails at once, without a network.
 */
@RunWith(RobolectricTestRunner::class)
class LanguageReloadTest {

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalLocale: Locale
    private lateinit var originalClient: OkHttpClient
    private val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Film")
    private val show = MediaItemMeta(tmdbId = 88, mediaType = "tv", title = "Show", imdbId = "tt0000088")

    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }
    @Volatile private var requestGate: CountDownLatch? = null

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        val offline = Interceptor {
            requestGate?.await(10, TimeUnit.SECONDS)
            throw IOException("offline")
        }
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(offline).build())
    }

    @After fun tearDown() {
        requestGate?.countDown()
        requestGate = null
        opened.forEach { it.close() }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun HubViewModel.changeLanguage() {
        Locale.setDefault(Locale("ar"))
        onContentLanguageChanged()
    }

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.yield()
        }
        assertTrue("loading never settled", done())
    }

    @Test fun detailLoadingSettles() {
        val vm = viewModel()
        vm.navigateTo(HubRoute.Detail(film))
        assertTrue(vm.detailState.value.isLoadingDetails)

        vm.changeLanguage()

        assertEquals(HubRoute.Detail(film), vm.currentRoute.value)
        pumpUntil { !vm.detailState.value.isLoadingDetails }
    }

    @Test fun detailUnderAnotherRouteDoesNotLoadForEver() {
        val vm = viewModel()
        vm.navigateTo(HubRoute.Detail(film))
        vm.navigateTo(HubRoute.Settings)

        vm.changeLanguage()

        vm.startSession.begin() // ends the repeated-Back window
        assertTrue(vm.navigateBack())
        assertEquals(HubRoute.Detail(film), vm.currentRoute.value)
        pumpUntil { !vm.detailState.value.isLoadingDetails }
    }

    /** A TV Detail whose own load is done, so only the request started next is in flight. */
    private fun HubViewModel.openShow() {
        navigateTo(HubRoute.Detail(show))
        detailJob!!.cancel()
        _detailState.value = HubDetailUiState(meta = show)
    }

    @Test fun seasonLoadingIsAskedAgain() {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")
        vm.openShow()
        val gate = CountDownLatch(1).also { requestGate = it }
        vm.selectSeason(2)
        val cancelled = vm.seasonJob!!

        vm.changeLanguage()
        gate.countDown()
        requestGate = null

        assertEquals(HubRoute.Detail(show), vm.currentRoute.value)
        assertEquals(2, vm.detailState.value.selectedSeason)
        assertNotSame(cancelled, vm.seasonJob)
        pumpUntil { vm.seasonJob!!.isCompleted }
        assertFalse(vm.seasonJob!!.isCancelled)
    }

    @Test fun episodeStreamLoadingSettles() {
        val vm = viewModel()
        vm.openShow()
        val episode = TvEpisodeMeta(seasonNumber = 1, episodeNumber = 3, title = "Three")
        vm._detailState.value = vm.detailState.value.copy(isLoadingStreams = true)
        vm.selectEpisode(episode)

        vm.changeLanguage()

        assertEquals(HubRoute.Detail(show), vm.currentRoute.value)
        assertEquals(episode, vm.detailState.value.selectedEpisode)
        pumpUntil { !vm.detailState.value.isLoadingStreams }
    }

    @Test fun searchLoadingIsAskedAgain() {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")
        vm.navigateTo(HubRoute.Search)
        val gate = CountDownLatch(1).also { requestGate = it }
        vm.searchManual("alien")
        assertTrue(vm.searchState.value.isSearching)

        vm.changeLanguage()
        gate.countDown()
        requestGate = null

        assertEquals(HubRoute.Search, vm.currentRoute.value)
        assertTrue(vm.searchState.value.isSearching)
        pumpUntil { !vm.searchState.value.isSearching }
    }

    private fun loadingGrid() =
        HubRoute.PosterGrid(title = "Grid", subtitle = "", items = listOf(film), hasMore = true, isLoadingMore = true)

    @Test fun gridLoadingSettles() {
        val vm = viewModel()
        vm.navigateTo(loadingGrid())

        vm.changeLanguage()

        val grid = vm.currentRoute.value as HubRoute.PosterGrid
        assertEquals("Grid", grid.title)
        assertFalse(grid.isLoadingMore)
    }

    @Test fun gridUnderAnotherRouteSettles() {
        val vm = viewModel()
        vm.navigateTo(loadingGrid())
        vm.navigateTo(HubRoute.Settings)

        vm.changeLanguage()

        vm.startSession.begin()
        assertTrue(vm.navigateBack())
        assertFalse((vm.currentRoute.value as HubRoute.PosterGrid).isLoadingMore)
    }

    @Test fun browseGridLoadingIsAskedAgain() {
        val vm = viewModel()
        vm.keyStore.setTmdbApiKey("test-key")
        val tile = BrowseTile.Genre(28)
        val gate = CountDownLatch(1).also { requestGate = it }
        vm.openBrowseTile(tile)
        val cancelled = vm.browse.gridJob!!

        vm.changeLanguage()
        gate.countDown()
        requestGate = null

        assertEquals(BrowseRoute.Grid(tile), vm.currentRoute.value)
        assertNotSame(cancelled, vm.browse.gridJob)
        pumpUntil { vm.browse.state.value.grid?.loading == false }
    }
}
