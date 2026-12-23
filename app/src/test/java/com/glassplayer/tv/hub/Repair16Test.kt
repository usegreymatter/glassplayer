package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.refreshCloudTorrents
import com.glassplayer.tv.hub.ui.startCloudPollingIfNeeded
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A torrent deleted while a list request is out is neither announced nor shown, by the poller or a manual refresh. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair16Test {

    private lateinit var vm: HubViewModel
    private val collector = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val announced = mutableListOf<String>() // every non-null toast the ViewModel showed
    private val deleted = mutableListOf<String>()
    private var held: CompletableDeferred<List<RdTorrent>>? = null
    private var requested = CompletableDeferred<Unit>() // completed when a list request reaches the provider
    private val gone = RdTorrent("order-1", "Deleted Film", "hash1", 1L, "downloaded")
    private val kept = RdTorrent("order-2", "Kept Film", "hash2", 1L, "downloaded")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test"))
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> {
                requested.complete(Unit)
                // The response still shows the deleted download as downloaded
                return held?.await() ?: listOf(gone, kept)
            }

            override suspend fun deleteTorrent(torrentId: String) {
                deleted.add(torrentId)
            }
        }
        collector.launch { vm.toastMessage.collect { if (it != null) announced.add(it) } }
    }

    @After
    fun tearDown() {
        collector.cancel()
        vm.close()
    }

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    /** Pumps the main looper until the provider has been asked; the IO hop back to main needs the looper running. */
    private fun awaitRequest() {
        var spins = 0
        while (!requested.isCompleted) {
            idleMain()
            check(++spins < 1_000_000) { "the list request never reached the provider" }
        }
    }

    @Test
    fun aDeleteWhilePollerListIsOutIsNeitherAnnouncedNorShown() {
        val answer = CompletableDeferred<List<RdTorrent>>()
        held = answer
        vm.trackedOrderingIds.addAll(listOf(gone.id, kept.id))
        vm.startCloudPollingIfNeeded()
        shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS) // the poller wakes and asks the provider
        assertTrue("poller never asked", requested.isCompleted)

        vm.deleteRdTorrent(gone)
        idleMain()
        answer.complete(listOf(gone, kept))
        idleMain()

        assertEquals(listOf(gone.id), deleted)
        assertEquals(listOf(kept.id), vm.cloudState.value.torrents.map { it.id })
        assertTrue("deleted download announced: $announced", announced.none { it.contains(gone.filename) })
        assertEquals(1, announced.count { it.contains(kept.filename) })
    }

    @Test
    fun aListRequestStartedAfterTheDeleteStillShowsTheRow() {
        vm.deleteRdTorrent(gone)
        idleMain()
        assertEquals(listOf(gone.id), deleted)

        vm.refreshCloudTorrents(silent = false) // started after the delete; the provider still lists the item
        awaitRequest()
        idleMain()

        assertEquals(listOf(gone.id, kept.id), vm.cloudState.value.torrents.map { it.id })
    }

    @Test
    fun aDeleteWhileManualRefreshIsOutIsNotShown() {
        val answer = CompletableDeferred<List<RdTorrent>>()
        held = answer
        vm.refreshCloudTorrents(silent = false)
        awaitRequest()

        vm.deleteRdTorrent(gone)
        idleMain()
        answer.complete(listOf(gone, kept))
        idleMain()

        assertEquals(listOf(gone.id), deleted)
        assertEquals(listOf(kept.id), vm.cloudState.value.torrents.map { it.id })
    }
}
