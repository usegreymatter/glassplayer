package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RdTorrent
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

/** A listed row with a failed status is no longer tracked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair22Test {

    private lateinit var vm: HubViewModel
    private var rows: List<RdTorrent> = emptyList()
    private val id = "order-1"

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test"))
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = rows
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
}
