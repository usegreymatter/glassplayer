package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.startCloudPollingIfNeeded
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
import org.robolectric.annotation.Config

/** A tracked order pushed off the listed page is asked for by itself instead of being treated as gone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair19Test {

    private lateinit var vm: HubViewModel
    private val collector = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val announced = mutableListOf<String>()
    private val lookups = mutableListOf<String>()
    private var rows: List<RdTorrent> = (1..20).map { RdTorrent("new-$it", "Newer $it", "h$it", 1L, "downloaded") }
    private var answer: suspend (String) -> Result<RdTorrentDetails> = { details(it, "downloading") }
    private val id = "order-1"

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test"))
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> = rows

            override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> {
                lookups.add(torrentId)
                return answer(torrentId)
            }
        }
        collector.launch { vm.toastMessage.collect { if (it != null) announced.add(it) } }
    }

    @After
    fun tearDown() {
        collector.cancel()
        vm.close()
    }

    private fun details(id: String, status: String) =
        Result.success(RdTorrentDetails(id, "Old Film", status, 0, emptyList(), emptyList()))

    private fun track() {
        vm.trackedOrderingIds.add(id)
        vm.startCloudPollingIfNeeded()
    }

    private fun pollOnce() = shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS)

    private fun readyCount() = announced.count { it.contains("Old Film") }

    @Test
    fun anOrderBehindTwentyNewerRowsIsKeptAndAnnouncedOnceWhenDone() {
        track()
        pollOnce()
        assertEquals(listOf(id), lookups)
        assertTrue(id in vm.trackedOrderingIds)

        answer = { details(it, "downloaded") }
        pollOnce()
        pollOnce()
        assertEquals(1, readyCount())
        assertFalse(id in vm.trackedOrderingIds)
        assertEquals(listOf(id, id), lookups)
    }

    @Test
    fun anOrderTheProviderDoesNotKnowIsDropped() {
        answer = { Result.failure(DebridException(404, false, "not found")) }
        track()
        pollOnce()
        pollOnce()
        assertEquals(listOf(id), lookups)
        assertFalse(id in vm.trackedOrderingIds)
        assertEquals(0, readyCount())
    }

    @Test
    fun aNetworkErrorKeepsTheOrderForTheNextRound() {
        answer = { Result.failure(IOException("offline")) }
        track()
        pollOnce()
        assertTrue(id in vm.trackedOrderingIds)

        answer = { details(it, "downloaded") }
        pollOnce()
        assertEquals(listOf(id, id), lookups)
        assertEquals(1, readyCount())
        assertFalse(id in vm.trackedOrderingIds)
    }

    @Test
    fun lookupsThatKeepFailingEndAfterTheLimit() {
        answer = { Result.failure(DebridException(200, false, "invalid id")) }
        track()
        repeat(35) { pollOnce() }
        assertEquals(30, lookups.size)
        assertFalse(id in vm.trackedOrderingIds)
    }

    @Test
    fun aListedOrderNeedsNoLookupUntilItLeavesThePage() {
        val newer = rows
        rows = newer + RdTorrent(id, "Old Film", "hash", 1L, "downloading")
        track()
        pollOnce()
        assertEquals(emptyList<String>(), lookups)

        rows = newer
        pollOnce()
        assertEquals(listOf(id), lookups)
        assertTrue(id in vm.trackedOrderingIds)
    }

    @Test
    fun anOrderDeletedWhileItsLookupIsOutIsNotAnnounced() {
        val held = CompletableDeferred<Result<RdTorrentDetails>>()
        answer = { held.await() }
        track()
        pollOnce()
        assertEquals(listOf(id), lookups)

        vm.deletedCloudIds.add(id)
        held.complete(details(id, "downloaded"))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, readyCount())
    }
}
