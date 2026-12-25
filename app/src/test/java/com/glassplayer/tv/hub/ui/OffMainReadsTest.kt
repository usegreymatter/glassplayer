package com.glassplayer.tv.hub.ui

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdUnrestrictedLink
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Store reads leave Main, and a late result only acts if the viewer is still there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OffMainReadsTest {

    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held.add(block)
        }
        fun pendingCount(): Int = held.size
        fun release() {
            while (held.isNotEmpty()) held.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val io = HeldDispatcher()
    private lateinit var vm: HubViewModel
    private val movie = MediaItemMeta(tmdbId = 0, mediaType = "movie", title = "Film")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = io
    }

    @After
    fun tearDown() = vm.close()

    @Test
    fun traktConnectWaitsForTheKeyRead() {
        val before = vm.settingsState.value.traktStatusMessage
        vm.startTraktDeviceAuth()
        assertEquals(before, vm.settingsState.value.traktStatusMessage)
        io.release()
        assertNotEquals(before, vm.settingsState.value.traktStatusMessage)
    }

    @Test
    fun traktConnectSecondPressReplacesTheFirst() {
        vm.startTraktDeviceAuth()
        val first = vm.traktPollJob!!
        vm.startTraktDeviceAuth()
        assertTrue(first.isCancelled)
        io.release()
    }

    @Test
    fun traktConnectDoesNothingAfterTheViewerLeft() {
        val before = vm.settingsState.value.traktStatusMessage
        vm.startTraktDeviceAuth()
        vm.navigateTo(HubRoute.Search)
        io.release()
        assertEquals(before, vm.settingsState.value.traktStatusMessage)
    }

    @Test
    fun smartPlayWaitsForTheKeyRead() {
        vm.smartPlay(movie)
        assertEquals(HubRoute.Home, vm.currentRoute.value)
        io.release()
        assertEquals(HubRoute.Settings, vm.currentRoute.value) // no debrid account in this test
    }

    @Test
    fun smartPlaySecondPressReplacesTheFirst() {
        vm.smartPlay(movie)
        val first = vm.resolveJob!!
        vm.smartPlay(movie)
        assertTrue(first.isCancelled)
        io.release()
    }

    @Test
    fun smartPlayDoesNothingAfterTheViewerLeft() {
        vm.smartPlay(movie)
        vm.navigateTo(HubRoute.Search)
        io.release()
        assertEquals(HubRoute.Search, vm.currentRoute.value)
    }

    @Test
    fun profilePickerLoadsOffMain() {
        vm.profileStore.createProfile("Second", 0xFF000000L, false)
        val before = vm.profiles.value
        vm.navigateTo(HubRoute.Profiles)
        assertEquals(before, vm.profiles.value)
        io.release()
        assertEquals(vm.profileStore.getProfiles(), vm.profiles.value)
        assertNotEquals(before, vm.profiles.value)
    }

    @Test
    fun profileReadIsDroppedAfterTheViewerLeft() {
        vm.profileStore.createProfile("Second", 0xFF000000L, false)
        val before = vm.profiles.value
        vm.navigateTo(HubRoute.Profiles)
        vm.navigateTo(HubRoute.Search)
        io.release()
        assertEquals(before, vm.profiles.value)
    }

    @Test
    fun playManualStreamWaitsForKeyReadOffMain() {
        val ranked = RankedStream(ScraperStream(infoHash = "hash1", title = "Film"), score = 10)
        vm.playManualStream(movie, ranked)
        assertEquals(HubRoute.Home, vm.currentRoute.value)
        assertFalse(vm.detailState.value.isResolvingStream)
        assertTrue("Expected playManualStream key read to dispatch onto offMain.io", io.pendingCount() > 0)
        io.release()
        assertEquals(HubRoute.Settings, vm.currentRoute.value)
        assertFalse(vm.detailState.value.isResolvingStream)
    }

    @Test
    fun playManualStreamDoesNothingAfterTheViewerLeft() {
        val ranked = RankedStream(ScraperStream(infoHash = "hash1", title = "Film"), score = 10)
        vm.playManualStream(movie, ranked)
        vm.navigateTo(HubRoute.Search)
        io.release()
        assertEquals(HubRoute.Search, vm.currentRoute.value)
        assertFalse(vm.detailState.value.isResolvingStream)
    }

    @Test
    fun resolveAndLaunchReadsSubtitlePrefOffMain() {
        val ranked = RankedStream(ScraperStream(infoHash = "hash2", title = "Film"), score = 10)
        val resolved = ResolvedStreamResult(
            rankedStream = ranked,
            unrestrictedLink = RdUnrestrictedLink(
                id = "id1",
                filename = "Film.mkv",
                downloadUrl = "http://127.0.0.1:1/film.mkv"
            )
        )
        val job = kotlinx.coroutines.CoroutineScope(Dispatchers.Main.immediate).launch {
            vm.resolveAndLaunch(
                meta = movie,
                candidates = listOf(ranked),
                allRankedForSwitching = listOf(ranked),
                season = null,
                episode = null,
                episodeTitle = null,
                pendingSceneQuery = null,
                preResolvedStream = resolved
            )
        }
        try {
            assertTrue(
                "Expected subtitleFetchLangOrNull in resolveAndLaunch to dispatch onto offMain.io",
                io.pendingCount() > 0
            )
            assertEquals(HubRoute.Home, vm.currentRoute.value)
        } finally {
            job.cancel()
            io.release()
        }
    }
}
