package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.onPhoneSetupSaved
import com.glassplayer.tv.hub.ui.startCloudPollingIfNeeded
import com.glassplayer.tv.hub.ui.startLanConfigServerImpl
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A tracked cloud order belongs to the profile and provider account it was made under. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair24Test {

    private lateinit var vm: HubViewModel
    private val collector = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val announced = mutableListOf<String>()
    private val lookups = mutableListOf<String>()
    private val locale = Locale.getDefault()
    private val id = "order-1"
    private var listAnswer: suspend () -> List<RdTorrent> = { emptyList() }
    private var detailAnswer: suspend (String) -> Result<RdTorrentDetails> = { details(it, "downloading") }
    private val order = CompletableDeferred<Result<RdTorrent>>()

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test", torBoxApiKey = "tb"))
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> =
                listAnswer()

            override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> {
                lookups.add(torrentId)
                return detailAnswer(torrentId)
            }

            override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> =
                withContext(NonCancellable) { order.await() }
        }
        collector.launch { vm.toastMessage.collect { if (it != null) announced.add(it) } }
    }

    @After
    fun tearDown() {
        Locale.setDefault(locale)
        collector.cancel()
        vm.close()
    }

    private fun details(id: String, status: String) =
        Result.success(RdTorrentDetails(id, "Old Film", status, 0, emptyList(), emptyList()))

    private fun row(status: String) = RdTorrent(id, "Old Film", "hash", 1L, status)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun track() {
        vm.trackedOrderingIds.add(id)
        vm.startCloudPollingIfNeeded()
    }

    private fun pollOnce() = shadowOf(Looper.getMainLooper()).idleFor(21, TimeUnit.SECONDS)

    private fun switchToB() {
        val b = vm.createProfile("B", 0xFF112233L, false)
        assertTrue(vm.switchProfile(b.id))
        idle()
    }

    private fun mentions() = announced.count { it.contains("Old Film") }

    private fun assertNothingCarriedOver() {
        assertEquals(0, mentions())
        assertTrue(vm.trackedOrderingIds.isEmpty())
        assertFalse(vm.cloudOrderPollJob?.isActive == true)
    }

    @Test
    fun aLookupAnsweredAfterAProfileSwitchIsDropped() {
        val held = CompletableDeferred<Result<RdTorrentDetails>>()
        detailAnswer = { withContext(NonCancellable) { held.await() } }
        track()
        pollOnce()
        assertEquals(listOf(id), lookups)

        switchToB()
        held.complete(details(id, "downloaded"))
        idle()
        assertNothingCarriedOver()
    }

    @Test
    fun aListAnsweredAfterAProfileSwitchIsDropped() {
        val held = CompletableDeferred<List<RdTorrent>>()
        listAnswer = { withContext(NonCancellable) { held.await() } }
        track()
        pollOnce()

        switchToB()
        held.complete(listOf(row("downloaded")))
        idle()
        assertNothingCarriedOver()
        assertTrue(vm.cloudState.value.torrents.isEmpty())
    }

    @Test
    fun detailsAnsweredAfterAProfileSwitchAreDropped() {
        val held = CompletableDeferred<Result<RdTorrentDetails>>()
        detailAnswer = { withContext(NonCancellable) { held.await() } }
        vm.loadTorrentDetails(row("downloaded"))
        idle()
        assertEquals(listOf(id), lookups)

        switchToB()
        held.complete(details(id, "downloaded"))
        idle()
        assertEquals(null, vm.cloudState.value.activeDetailsTorrent)
        assertEquals(null, vm.cloudState.value.activeTorrentDetails)
    }

    @Test
    fun torBoxIsNeverAskedForARealDebridOrderAfterDisconnect() {
        track()
        pollOnce()
        lookups.clear()

        vm.disconnectRd()
        vm.keyStore.seedCredentials(HubCredentials(torBoxApiKey = "tb"))
        idle()
        vm.onAppBackground()
        vm.onAppResumed()
        pollOnce()
        pollOnce()
        assertEquals(emptyList<String>(), lookups)
    }

    @Test
    fun aTvOrderAnsweredAfterAProfileSwitchIsDropped() {
        vm.orderUncachedStream(RankedStream(ScraperStream(infoHash = "abc", title = "Old Film"), score = 1))
        idle()

        switchToB()
        order.complete(Result.success(row("queued")))
        idle()
        assertNothingCarriedOver()
    }

    @Test
    fun aPhoneOrderAnsweredAfterAProfileSwitchIsDroppedButStillReplied() {
        vm.startLanConfigServerImpl()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (synchronized(vm.lanLock) { vm.lanConfigServer } == null && System.nanoTime() < deadline) Thread.yield()
        val server = synchronized(vm.lanLock) { vm.lanConfigServer }
        assertNotNull(server)

        @Suppress("UNCHECKED_CAST")
        val phoneOrder = LanConfigServer::class.java.getDeclaredField("onOrderMagnet")
            .apply { isAccessible = true }
            .get(server) as suspend (String, String?) -> Result<String>
        var reply: Result<String>? = null
        collector.launch { reply = phoneOrder("magnet:?xt=urn:btih:abc", null) }
        idle()

        switchToB()
        order.complete(Result.success(row("queued")))
        idle()
        assertTrue(reply?.isSuccess == true)
        assertNothingCarriedOver()
    }

    @Test
    fun aLanguageChangeKeepsThePendingOrder() {
        track()
        pollOnce()

        Locale.setDefault(if (locale.language == "ar") Locale.US else Locale("ar"))
        vm.onContentLanguageChanged()
        idle()
        listAnswer = { listOf(row("downloaded")) }
        pollOnce()
        pollOnce()
        assertEquals(1, mentions())
    }

    @Test
    fun savingAnUnrelatedKeyKeepsThePendingOrder() {
        track()
        pollOnce()

        val updated = HubCredentials(rdAccessToken = "test", torBoxApiKey = "tb", watchRegion = "GB")
        vm.keyStore.seedCredentials(updated)
        vm.onPhoneSetupSaved(updated)
        idle()
        assertTrue(id in vm.trackedOrderingIds)

        listAnswer = { listOf(row("downloaded")) }
        pollOnce()
        pollOnce()
        assertEquals(1, mentions())
    }
}
