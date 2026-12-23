package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.ui.HubRoute
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.showRoute
import com.glassplayer.tv.hub.ui.startCloudPollingIfNeeded
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The order poller never gives up on a torrent because of a list older than the order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair14Test {

    private lateinit var vm: HubViewModel
    private val calls = mutableListOf<Pair<Int, Boolean>>() // limit to forceRefresh
    private var held: CompletableDeferred<List<RdTorrent>>? = null
    private val ordered = RdTorrent("order-1", "Film", "hash", 1L, "downloading")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test"))
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> {
                calls.add(limit to forceRefresh)
                // The cached list predates the order
                return held?.await() ?: if (forceRefresh) listOf(ordered) else emptyList()
            }
        }
    }

    @After
    fun tearDown() = vm.close()

    private fun pollOnce() = shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS)

    @Test
    fun aTrackedOrderIsPolledFreshAndKept() {
        vm.trackedOrderingIds.add(ordered.id)
        vm.startCloudPollingIfNeeded()
        pollOnce()
        assertTrue(calls.toString(), 20 to true in calls)
        assertTrue(ordered.id in vm.trackedOrderingIds)
    }

    @Test
    fun anOrderPlacedWhileACachedRequestIsInFlightIsKept() {
        val answer = CompletableDeferred<List<RdTorrent>>()
        held = answer
        vm.startCloudPollingIfNeeded()
        pollOnce()
        assertTrue(calls.toString(), 20 to false in calls)
        vm.trackedOrderingIds.add(ordered.id)
        answer.complete(emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(ordered.id in vm.trackedOrderingIds)
    }

    @Test
    fun theRouteIsReadAfterTheWait() {
        vm.startCloudPollingIfNeeded()
        vm.showRoute(HubRoute.Cloud)
        pollOnce()
        assertTrue(calls.toString(), 50 to true in calls)
    }
}
