package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.startCloudPollingIfNeeded
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Listed rows and single-id lookups agree on what has failed; an answer without a status is inconclusive. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair22Test {

    private lateinit var vm: HubViewModel
    private var rows: List<RdTorrent> = emptyList()
    private var status = "downloading"
    private val id = "order-1"

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test"))
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = rows

            override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> =
                Result.success(RdTorrentDetails(torrentId, "Old Film", status, 0, emptyList(), emptyList()))
        }
    }

    @After
    fun tearDown() = vm.close()

    private fun track() {
        vm.trackedOrderingIds.add(id)
        vm.startCloudPollingIfNeeded()
    }

    private fun pollOnce() = shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS)

    @Test
    fun aListedMagnetErrorEndsTracking() {
        rows = listOf(RdTorrent(id, "Old Film", "hash", 1L, "magnet_error"))
        track()
        pollOnce()
        assertFalse(id in vm.trackedOrderingIds)
    }

    @Test
    fun aLookedUpMagnetErrorEndsTracking() {
        status = "magnet_error"
        track()
        pollOnce()
        assertFalse(id in vm.trackedOrderingIds)
    }

    @Test
    fun answersWithoutAStatusEndAfterTheLimit() {
        status = ""
        track()
        repeat(35) { pollOnce() }
        assertFalse(id in vm.trackedOrderingIds)
    }
}
