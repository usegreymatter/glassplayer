package com.glassplayer.tv.hub.ui

import android.os.Looper
import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.DebridException
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.MediaDetailsResult
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RadarTargetQuality
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.RdTorrentDetails
import com.glassplayer.tv.hub.data.RdTorrentFile
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.WatchPartyClient
import com.glassplayer.tv.hub.data.WatchPartyState
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Invariant: a Kids viewer reaching an off feature causes no call, toast, state write or navigation. */
@RunWith(RobolectricTestRunner::class)
class KidsFeatureRuleTest {

    private val opened = mutableListOf<HubViewModel>()
    private val relays = mutableListOf<FakeRelay>()
    private lateinit var originalLocale: Locale
    // Rated, so that the Kids tests below reach the feature they are about instead of the title gate.
    private val film = MediaItemMeta(tmdbId = 77, imdbId = "tt0000077", mediaType = "movie", title = "Film", year = 2000, certification = "G")
    private val ranked = RankedStream(stream = ScraperStream(infoHash = "abc123", title = "Film"), score = 0)
    private val file = RdTorrentFile(id = 1, path = "/Film.mkv", bytes = 1L, linkIndex = 0)
    private val torrent = RdTorrent(
        id = "t1", filename = "Film.2000.1080p.mkv", hash = "abc123", bytes = 1L, status = "downloaded",
        links = listOf("https://hoster.invalid/1"), files = listOf(file)
    )
    private val details = RdTorrentDetails("t1", torrent.filename, "downloaded", 100, listOf(file), torrent.links)

    @Before fun setUp() {
        originalLocale = Locale.getDefault()
        Locale.setDefault(Locale.US)
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        relays.forEach { it.shutdown.countDown() } // after close: the subscriptions are already cancelled
        relays.clear()
        FakeAndroidKeyStore.uninstall()
        Locale.setDefault(originalLocale)
    }

    private class FakeDebrid(private val listed: List<RdTorrent>) : DebridProvider {
        val calls = CopyOnWriteArrayList<String>()
        val order = CompletableDeferred<Result<RdTorrent>>()

        override suspend fun resolveBestCachedStream(
            rankedStreams: List<RankedStream>,
            maxAttempts: Int,
            season: Int?,
            episode: Int?,
            onProgress: ((String) -> Unit)?
        ): ResolvedStreamResult {
            calls += "resolve"
            throw DebridException(404, false, "none cached")
        }

        override suspend fun orderMagnet(magnetOrHash: String): Result<RdTorrent> {
            calls += "order"
            return order.await()
        }

        override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> {
            calls += "list"
            return listed
        }

        override suspend fun getTorrentDetails(torrentId: String): Result<RdTorrentDetails> {
            calls += "details"
            return Result.failure(IOException("no details"))
        }

        override suspend fun unrestrictDirectLink(link: String): Result<String> {
            calls += "unrestrict"
            return Result.failure(IOException("no link"))
        }

        override suspend fun deleteTorrent(torrentId: String) {
            calls += "delete"
        }

        override fun clearAllCaches() = Unit
    }

    /** A relay that never touches the network. The room's events are handed out when [release] opens. */
    private class FakeRelay(private vararg val actions: String) {
        val requests = AtomicInteger()
        val release = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val shutdown = CountDownLatch(1)
        private val subscribed = AtomicBoolean()

        val client = WatchPartyClient(
            OkHttpClient.Builder().addInterceptor { chain ->
                requests.incrementAndGet()
                val reply = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                if (chain.request().method == "POST") return@addInterceptor reply.body("".toResponseBody()).build()
                if (!subscribed.compareAndSet(false, true)) {
                    shutdown.await(30, TimeUnit.SECONDS)
                    throw IOException("closed")
                }
                reply.body(events().buffer().asResponseBody()).build()
            }.build()
        )

        private fun events(): Source = object : Source {
            private var sent = false
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (!sent) {
                    release.await(30, TimeUnit.SECONDS)
                    sent = true
                    val before = sink.size
                    actions.forEach { action ->
                        val body = JSONObject().put("action", action).put("sender", "friend").put("tmdbId", 77)
                        sink.writeUtf8(JSONObject().put("event", "message").put("message", body.toString()).toString() + "\n")
                    }
                    return sink.size - before
                }
                delivered.countDown() // asked for more: every event above has been handed to the room callback
                shutdown.await(30, TimeUnit.SECONDS)
                return -1L
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
    }

    private fun relay(vararg actions: String) = FakeRelay(*actions).also { relays += it }

    /** A debrid key that is not Real-Debrid, so no account request can leave the machine. */
    private fun viewModel(debrid: FakeDebrid = FakeDebrid(listOf(torrent))): HubViewModel =
        HubViewModel(RuntimeEnvironment.getApplication()).also {
            opened += it
            it.keyStore.saveTorBoxApiKey("test-key")
            it.keyStore.setPreferredSubtitleLang("off")
            it.debridProvider = debrid
        }

    private fun HubViewModel.kids() {
        kidsRatings.store.put("movie", film.tmdbId, RatingEvidence("PG", emptyList()))
        assertTrue(toggleProfileKidsMode(activeProfile.value.id))
        _toastMessage.value = null
    }

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    /** [call] starts no work at all (so no request), shows nothing, and writes no screen state. */
    private fun HubViewModel.assertInert(call: HubViewModel.() -> Unit) {
        val job = scope.coroutineContext[Job]!!
        _toastMessage.value = null
        val route = currentRoute.value
        val cloud = cloudState.value
        val detail = detailState.value
        val party = watchPartyState.value
        val before = job.children.toSet()
        call()
        assertTrue("work was started", (job.children.toSet() - before).isEmpty())
        assertNull(toastMessage.value)
        assertEquals(route, currentRoute.value)
        assertEquals(cloud, cloudState.value)
        assertEquals(detail, detailState.value)
        assertEquals(party, watchPartyState.value)
    }

    @Test fun theRuleTable() {
        val on = setOf(KidsFeature.PHONE_PLAYER_CONTROLS, KidsFeature.PHONE_SETUP_SAVE, KidsFeature.TV_ORDER_ADMITTED)
        KidsFeature.entries.forEach { assertEquals(it.name, it in on, kidsAllows(it)) }
        val vm = viewModel()
        KidsFeature.entries.forEach { assertTrue("adult ${it.name}", vm.viewerAllows(it)) }
        vm.kids()
        KidsFeature.entries.forEach { assertEquals(it.name, it in on, vm.viewerAllows(it)) }
    }

    @Test fun kidsHaveNoCloud() {
        val debrid = FakeDebrid(listOf(torrent))
        val vm = viewModel(debrid)
        vm.kids()
        vm.assertInert {
            refreshCloudTorrents()
            refreshCloudTorrents(silent = true)
            loadTorrentDetails(torrent)
            playTorrentFile(torrent, file, details)
            playRdTorrent(torrent)
            deleteRdTorrent(torrent)
            trackedOrderingIds.add("order-1")
            startCloudPollingIfNeeded()
            navigateTo(HubRoute.Cloud)
        }
        assertNull(vm.cloudOrderPollJob)
        assertTrue(debrid.calls.isEmpty())
    }

    @Test fun adultCloudIsUnchanged() {
        val debrid = FakeDebrid(listOf(torrent))
        val vm = viewModel(debrid)
        vm.navigateTo(HubRoute.Cloud)
        assertEquals(HubRoute.Cloud, vm.currentRoute.value)
        pumpUntil { "list" in debrid.calls }
        vm.loadTorrentDetails(torrent)
        pumpUntil { "details" in debrid.calls }
        vm.deleteRdTorrent(torrent)
        pumpUntil { "delete" in debrid.calls }
    }

    @Test fun kidsHaveNoRadar() {
        val vm = viewModel()
        vm.kids()
        vm.radarCheckJob = null
        vm.assertInert {
            toggleQualityRadar(MediaDetailsResult(meta = film), RadarTargetQuality.FOUR_K)
            removeRadarItem(film.tmdbId, film.mediaType)
            checkQualityRadar()
        }
        assertNull(vm.radarCheckJob)
        assertTrue(vm.watchProgressStore.getRadarItems().isEmpty())
    }

    @Test fun adultRadarWorksAndIsNotRestoredForKids() {
        val vm = viewModel()
        vm.toggleQualityRadar(MediaDetailsResult(meta = film), RadarTargetQuality.FOUR_K)
        pumpUntil { vm.radarItems.value.any { it.tmdbId == film.tmdbId } }
        vm.kids()

        val job = vm.scope.coroutineContext[Job]!!
        val before = job.children.toSet()
        vm.refreshContinueWatchingAndCreds()
        val started = job.children.toSet() - before
        pumpUntil { started.none { it.isActive } }

        assertTrue(vm.radarItems.value.isEmpty())
        assertFalse(vm.watchProgressStore.getRadarItems().isEmpty()) // hidden, not deleted
    }

    @Test fun kidsHaveNoTasteDna() {
        val creds = HubCredentials(openAiApiKey = "test", tmdbApiKey = "test")
        val vm = viewModel()
        vm.kids()
        vm.tasteDnaJob = null
        vm.assertInert { refreshTasteDnaAsync(creds) }
        assertNull(vm.tasteDnaJob)
        assertTrue(vm.tasteDnaItems.value.isEmpty())
    }

    @Test fun adultTasteDnaStillStarts() {
        val vm = viewModel()
        vm.tasteDnaJob = null
        // No watch history: the job ends before any request.
        vm.refreshTasteDnaAsync(HubCredentials(openAiApiKey = "test", tmdbApiKey = "test"))
        assertNotNull(vm.tasteDnaJob)
    }

    @Test fun kidsStartNoHomeServerPreload() {
        val vm = viewModel()
        vm.keyStore.setHomeCacheServerUrl("http://127.0.0.1:1")
        vm.kids()
        vm.preloadJob = null
        vm.assertInert { preloadBestToHomeServer(film) }
        assertNull(vm.preloadJob)
    }

    @Test fun kidsCannotHostJoinOrSend() {
        val relay = relay()
        val vm = viewModel()
        vm.watchPartyClient = relay.client
        vm.kids()
        vm.assertInert {
            assertEquals("", hostWatchParty(null))
            assertEquals("", hostWatchParty("GP-ABCD-EFGH"))
            broadcastWatchPartyPlayback("seek", 5.0)
            leaveWatchParty()
        }
        assertEquals(WatchPartyState(), vm.watchPartyState.value)
        assertNull(vm.watchPartyRoom)
        assertEquals(0, relay.requests.get())
    }

    /** Every required bridge member records its name into [calls] and returns a neutral value. */
    private fun bridge(calls: MutableList<String>): LivePlayerBridge = LivePlayerBridge(
        getPositionMs = { calls += "getPositionMs"; 0L },
        getDurationMs = { calls += "getDurationMs"; 0L },
        isPaused = { calls += "isPaused"; false },
        isNightMode = { calls += "isNightMode"; false },
        getChapters = { calls += "getChapters"; emptyList() },
        togglePause = { calls += "togglePause" },
        seekRelativeMs = { calls += "seekRelativeMs" },
        toggleNightMode = { calls += "toggleNightMode" },
        triggerWhatDidTheySay = { calls += "triggerWhatDidTheySay" },
    )

    /** Hosts as an adult and leaves the room's "pause" and "open" events queued for Main. */
    private fun partyWithQueuedEvents(calls: MutableList<String>): HubViewModel {
        val relay = relay("pause", "open")
        val vm = viewModel()
        vm.watchPartyClient = relay.client
        vm.livePlayerBridge = bridge(calls)
        assertTrue(vm.hostWatchParty(null).isNotEmpty())
        relay.release.countDown()
        assertTrue(relay.delivered.await(10, TimeUnit.SECONDS))
        return vm
    }

    @Test fun adultRoomEventsDriveThePlayer() {
        val calls = mutableListOf<String>()
        val vm = partyWithQueuedEvents(calls)
        pumpUntil { vm.currentRoute.value is HubRoute.Detail }
        assertTrue("togglePause" in calls)
    }

    @Test fun aLateRoomEventAfterKidsOnDoesNothing() {
        val calls = mutableListOf<String>()
        val vm = partyWithQueuedEvents(calls) // nothing has run on Main yet
        vm.kids()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(calls.isEmpty())
        assertNull(vm.toastMessage.value)
        assertFalse(vm.backStack.any { it is HubRoute.Detail })
        assertEquals(WatchPartyState(), vm.watchPartyState.value)
    }

    @Test fun anOrderHeldAcrossKidsOnSaysNothingAndTracksNothing() {
        val debrid = FakeDebrid(emptyList())
        val vm = viewModel(debrid)
        vm.orderUncachedStream(ranked)
        pumpUntil { "order" in debrid.calls }
        vm.kids()
        debrid.order.complete(Result.success(torrent.copy(status = "downloading")))
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(vm.toastMessage.value)
        assertTrue(vm.trackedOrderingIds.isEmpty())
        assertNull(vm.cloudOrderPollJob)
    }

    @Test fun aKidsOrderIsNeutralAndUntracked() {
        val debrid = FakeDebrid(emptyList())
        val vm = viewModel(debrid)
        vm.kids()
        debrid.order.complete(Result.success(torrent.copy(status = "downloading")))
        vm.orderUncachedStream(ranked)
        pumpUntil { vm.toastMessage.value != null }

        assertEquals(vm.str(R.string.home_toast_ordered, vm.str(R.string.home_your_torrent)), vm.toastMessage.value)
        assertTrue(vm.trackedOrderingIds.isEmpty())
        assertNull(vm.cloudOrderPollJob)
        assertFalse("list" in debrid.calls)
    }

    @Test fun anAdultOrderIsNamedAndTracked() {
        val debrid = FakeDebrid(emptyList())
        val vm = viewModel(debrid)
        debrid.order.complete(Result.success(torrent.copy(status = "downloading")))
        vm.orderUncachedStream(ranked)
        pumpUntil { vm.toastMessage.value != null }

        assertEquals(vm.str(R.string.home_toast_ordered, torrent.filename), vm.toastMessage.value)
        assertTrue(torrent.id in vm.trackedOrderingIds)
    }

    /** No addon is configured, so the scrape is empty. */
    private fun playWithNoSources(vm: HubViewModel) {
        vm.smartPlay(film)
        pumpUntil { vm.detailState.value.errorMessage != null }
        assertEquals(vm.str(R.string.home_error_no_addons), vm.detailState.value.errorMessage)
    }

    /** A source exists but the provider cannot resolve it. */
    private fun playWithAFailingResolve(vm: HubViewModel) {
        val result = vm.scope.async {
            runCatching {
                vm.resolveAndLaunch(
                    meta = film, candidates = listOf(ranked), allRankedForSwitching = listOf(ranked),
                    season = null, episode = null, episodeTitle = null, pendingSceneQuery = null
                )
            }
        }
        pumpUntil { result.isCompleted }
    }

    @Test fun kidsNeverFallBackToTheCloud() {
        val debrid = FakeDebrid(listOf(torrent)) // similarly named Cloud file
        val vm = viewModel(debrid)
        vm.kids()
        playWithNoSources(vm)
        playWithAFailingResolve(vm)
        assertTrue("resolve" in debrid.calls)
        assertFalse("list" in debrid.calls)
    }

    @Test fun adultsStillFallBackToTheCloud() {
        val debrid = FakeDebrid(listOf(torrent))
        val vm = viewModel(debrid)
        playWithNoSources(vm)
        assertEquals(1, debrid.calls.count { it == "list" })
        playWithAFailingResolve(vm)
        assertEquals(2, debrid.calls.count { it == "list" })
    }
}
