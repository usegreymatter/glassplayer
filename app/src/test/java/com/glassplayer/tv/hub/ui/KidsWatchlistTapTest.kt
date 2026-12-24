package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.WatchlistItem
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Job
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The Watchlist tap: who was watching is fixed at the tap, and nothing is claimed that was not saved. */
@RunWith(RobolectricTestRunner::class)
class KidsWatchlistTapTest {

    private val opened = mutableListOf<HubViewModel>()
    private lateinit var originalLocale: Locale
    private lateinit var originalClient: OkHttpClient
    private val clientField = HubHttpClient::class.java.getDeclaredField("_shared").apply { isAccessible = true }

    private val rated = MediaItemMeta(tmdbId = 1, mediaType = "movie", title = "Rated PG", certification = "PG")
    private val unrated = MediaItemMeta(tmdbId = 2, mediaType = "movie", title = "Unrated")

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
        originalClient = HubHttpClient.shared
        val offline = Interceptor { throw IOException("offline") }
        clientField.set(HubHttpClient, OkHttpClient.Builder().addInterceptor(offline).build())
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        clientField.set(HubHttpClient, originalClient)
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private fun viewModel(kids: Boolean): HubViewModel =
        HubViewModel(RuntimeEnvironment.getApplication()).also {
            opened += it
            if (kids) it.toggleKids()
            if (kids) it.kidsRatings.store.put("movie", rated.tmdbId, RatingEvidence("PG", emptyList()))
        }

    private fun HubViewModel.toggleKids() = assertTrue(toggleProfileKidsMode(activeProfile.value.id))

    private fun HubViewModel.open(meta: MediaItemMeta) {
        _detailState.value = HubDetailUiState(meta = meta)
    }

    private fun item(meta: MediaItemMeta) = WatchlistItem(tmdbId = meta.tmdbId, mediaType = meta.mediaType, title = meta.title)

    private fun text(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    /** Taps and returns the job that writes. */
    private fun HubViewModel.tap(meta: MediaItemMeta): Job {
        val parent = scope.coroutineContext[Job]!!
        val before = parent.children.toSet()
        toggleWatchlist(item(meta))
        return (parent.children.toSet() - before).single()
    }

    private fun await(done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + 10_000_000_000L
        while (true) {
            main.idle()
            if (done()) return
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.yield()
        }
    }

    private fun finish(job: Job) = await { job.isCompleted }

    @Test fun aKidsAddIsSavedWithItsMark() {
        val vm = viewModel(kids = true)
        vm.open(rated)
        finish(vm.tap(rated))
        assertTrue(vm.watchProgressStore.getWatchlist().single().localOnly)
        assertEquals(text(R.string.home_toast_list_added), vm.toastMessage.value)
    }

    @Test fun anAdultAddIsNotMarked() {
        val vm = viewModel(kids = false)
        finish(vm.tap(unrated))
        assertFalse(vm.watchProgressStore.getWatchlist().single().localOnly)
    }

    @Test fun aKidsViewerCannotAddAnUnratedTitle() {
        val vm = viewModel(kids = true)
        finish(vm.tap(unrated))
        assertEquals(emptyList<WatchlistItem>(), vm.watchProgressStore.getWatchlist())
        assertEquals(text(R.string.viewer_title_unavailable), vm.toastMessage.value)
    }

    @Test fun kidsToggledOffBetweenTapAndWriteWritesNothing() {
        val vm = viewModel(kids = true)
        vm.open(rated)
        val job = synchronized(vm.watchProgressStore) { // the write waits here
            vm.tap(rated).also { vm.toggleKids() }
        }
        finish(job)
        assertEquals(emptyList<WatchlistItem>(), vm.watchProgressStore.getWatchlist())
    }

    @Test fun kidsToggledOnBetweenTapAndWriteWritesNothing() {
        val vm = viewModel(kids = false)
        val job = synchronized(vm.watchProgressStore) {
            vm.tap(unrated).also { vm.toggleKids() }
        }
        finish(job)
        assertEquals(emptyList<WatchlistItem>(), vm.watchProgressStore.getWatchlist())
    }

    @Test fun aProfileSwitchBetweenTapAndWriteWritesNothingToEither() {
        val vm = viewModel(kids = false)
        val first = vm.activeProfile.value.id
        val other = vm.createProfile("Other", 0xFF000000L, isKids = false)
        val job = synchronized(vm.watchProgressStore) {
            vm.tap(unrated).also { assertTrue(vm.switchProfile(other.id)) }
        }
        finish(job)
        assertEquals(emptyList<WatchlistItem>(), vm.watchProgressStore.getWatchlist())
        assertTrue(vm.switchProfile(first))
        assertEquals(emptyList<WatchlistItem>(), vm.watchProgressStore.getWatchlist())
    }

    @Test fun aFailedSaveRevertsTheFlagAndShowsNoSuccess() {
        val vm = viewModel(kids = false)
        val block = File(RuntimeEnvironment.getApplication().filesDir, "hub_watchlist.json.tmp")
        assertTrue(block.mkdirs())
        File(block, "keep").writeText("x")
        vm.open(rated)
        val job = vm.tap(rated)
        assertTrue("the early flip", vm.detailState.value.isInWatchlist)
        finish(job)
        await { !vm.detailState.value.isInWatchlist }
        assertFalse(vm.toastMessage.value == text(R.string.home_toast_list_added))
        assertEquals(emptyList<WatchlistItem>(), vm.watchProgressStore.getWatchlist())
        assertTrue(block.deleteRecursively())
    }
}
