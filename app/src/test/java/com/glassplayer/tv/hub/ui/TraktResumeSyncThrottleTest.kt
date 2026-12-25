package com.glassplayer.tv.hub.ui

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.FakeTrakt
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LoginSnapshot
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.TraktClient
import com.glassplayer.tv.hub.data.TraktLoginState
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.seedCredentials
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** ON_RESUME Trakt sync is throttled, and background syncs refresh an open Detail screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TraktResumeSyncThrottleTest {

    private val opened = mutableListOf<HubViewModel>()
    private val trakt = FakeTrakt()
    private var now = 0L

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        trakt.before = {}
        TraktLoginState.PROCESS.snapshot = null // shared by every ViewModel of the process
    }

    private fun throttle() = TraktResumeSyncThrottle(TRAKT_RESUME_COOLDOWN_MS) { now }

    private fun newViewModel(): HubViewModel =
        HubViewModel(RuntimeEnvironment.getApplication()).also { vm ->
            // Stop the constructor's home refresh so its background Trakt pull cannot race the test.
            HubViewModel::class.java.getDeclaredField("homeRefreshJob").apply { isAccessible = true }
                .get(vm).let { (it as? Job)?.cancel() }
            vm.traktSyncJob?.cancel()
            opened += vm
        }

    /** A signed-in login whose Trakt calls go to [client]. */
    private fun signIn(vm: HubViewModel, client: TraktClient = trakt.client) {
        runCatching { vm.keyStore.traktSignedOut.clear() }
        WatchProgressStore::class.java.getDeclaredField("trakt").apply { isAccessible = true }
            .set(vm.watchProgressStore, client)
        vm.keyStore.seedCredentials(HubCredentials(traktClientId = "cid"))
        TraktLoginState.PROCESS.snapshot = LoginSnapshot("a1", "r1", System.currentTimeMillis() + 86_400_000L)
        vm._settingsState.value = vm._settingsState.value.copy(
            credentials = HubCredentials(traktAccessToken = "a1", traktClientId = "cid")
        )
    }

    private fun await(done: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (true) {
            main.idle()
            if (done()) return
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.yield()
        }
    }

    // --- Pure throttle policy ---

    @Test
    fun firstAcquireSucceedsAndSecondWhileInFlightFails() {
        val throttle = throttle()
        assertTrue(throttle.tryAcquire())
        assertFalse(throttle.tryAcquire()) // concurrent resume while the first is in flight
        throttle.release(true)
        assertEquals(30_000L, TRAKT_RESUME_COOLDOWN_MS)
        assertEquals(30_000L, TraktResumeSyncThrottle.TRAKT_RESUME_COOLDOWN_MS)
    }

    @Test
    fun releaseStartsCooldownForZeroAndJustBeforeThirtySeconds() {
        val throttle = throttle()
        assertTrue(throttle.tryAcquire())
        throttle.release(false) // failed sync must still respect the cooldown
        now = 0L
        assertFalse(throttle.tryAcquire())
        now = 29_999L
        assertFalse(throttle.tryAcquire())
        now = 30_000L
        assertTrue(throttle.tryAcquire())
        throttle.release(true)
    }

    @Test
    fun resetAllowsImmediateReacquire() {
        val throttle = throttle()
        assertTrue(throttle.tryAcquire())
        throttle.release(true)
        now = 1L
        assertFalse(throttle.tryAcquire())
        throttle.reset()
        assertTrue(throttle.tryAcquire())
        throttle.release(true)
    }

    @Test
    fun releaseFromCancelledSyncAfterResetDoesNotThrottleTheNextOne() {
        val throttle = throttle()
        val staleLease = throttle.tryAcquireLease()
        assertNotNull(staleLease)
        throttle.reset()
        assertTrue(throttle.tryAcquire())
        throttle.release(staleLease!!, false) // late finally of the cancelled job
        assertFalse(throttle.tryAcquire()) // the new sync is still in flight
        throttle.release(true)
    }

    @Test
    fun concurrentAcquireHasOneWinner() {
        val throttle = throttle()
        val start = CountDownLatch(1)
        val done = CountDownLatch(8)
        val winners = AtomicInteger(0)
        val workers = List(8) {
            thread {
                start.await()
                if (throttle.tryAcquire()) winners.incrementAndGet()
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(20, TimeUnit.SECONDS))
        workers.forEach { it.join() }
        assertEquals(1, winners.get())
        throttle.release(true)
    }

    // --- Open Detail screen follows background syncs ---

    @Test
    fun syncWatchlistRefreshesOpenDetailWatchlistBadge() {
        val vm = newViewModel()
        signIn(vm)
        trakt.watchlist += "movie:603"
        vm._detailState.value = HubDetailUiState(
            meta = MediaItemMeta(tmdbId = 603, mediaType = "movie", title = "Film")
        )
        assertFalse(vm.detailState.value.isInWatchlist)

        val job = vm.scope.launch { vm.syncWatchlist(vm.traktLogin.generation) }
        await { job.isCompleted }
        await { vm.detailState.value.isInWatchlist }
        assertTrue(vm.detailState.value.isInWatchlist)
    }

    @Test
    fun syncTraktNowRefreshesOpenDetailResumeEntry() {
        val payload = """[{"type":"movie","progress":40.0,"paused_at":"2026-01-01T00:00:00.000Z",""" +
            """"movie":{"title":"Film","ids":{"tmdb":603}}}]"""
        val client = playbackClient(payload)
        val vm = newViewModel()
        signIn(vm, client)
        vm._detailState.value = HubDetailUiState(
            meta = MediaItemMeta(tmdbId = 603, mediaType = "movie", title = "Film")
        )
        assertNull(vm.detailState.value.resumeEntry)

        val done = CompletableDeferred<Unit>()
        vm.scope.launch {
            try {
                vm.syncTraktNowImpl()
            } finally {
                done.complete(Unit)
            }
        }
        await { done.isCompleted }
        await { vm.detailState.value.resumeEntry != null }
        assertEquals(603, vm.detailState.value.resumeEntry!!.tmdbId)
        assertTrue(vm.homeState.value.continueWatching.any { it.tmdbId == 603 })
    }

    @Test
    fun onAppResumedSyncRefreshesDetailAndThrottlesTheNextResume() {
        val payload = """[{"type":"movie","progress":40.0,"paused_at":"2026-01-01T00:00:00.000Z",""" +
            """"movie":{"title":"Film","ids":{"tmdb":603}}}]"""
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val client = playbackClient(payload, paths) {
            entered.countDown()
            release.await(20, TimeUnit.SECONDS)
        }
        val vm = newViewModel()
        signIn(vm, client)
        vm._detailState.value = HubDetailUiState(
            meta = MediaItemMeta(tmdbId = 603, mediaType = "movie", title = "Film")
        )

        try {
            vm.onAppResumedTraktSync()
            assertTrue(entered.await(20, TimeUnit.SECONDS))
            val sync = vm.traktSyncs.children.single()
            release.countDown()
            await { sync.isCompleted }
            await { vm.detailState.value.resumeEntry != null }
            assertEquals(603, vm.detailState.value.resumeEntry!!.tmdbId)
            assertEquals(1, paths.count { it == "GET /sync/playback" })

            vm.onAppResumedTraktSync()
            assertTrue(vm.traktSyncs.children.none { it.isActive })
            assertEquals(1, paths.count { it == "GET /sync/playback" })
        } finally {
            release.countDown()
        }
    }

    @Test
    fun disconnectCancelsResumeSyncAndResetsThrottle() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        trakt.before = { line ->
            if (line == "GET /sync/playback") {
                started.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
        }
        val vm = newViewModel()
        signIn(vm)
        try {
            vm.onAppResumedTraktSync()
            assertTrue(started.await(20, TimeUnit.SECONDS))
            val sync = vm.traktSyncs.children.single()

            vm.disconnectTraktImpl()
            assertTrue(sync.isCancelled)
            release.countDown()
            await { sync.isCompleted }

            val throttle = vm.resumeSyncThrottle()
            assertTrue(throttle.tryAcquire())
            throttle.release(true)
        } finally {
            release.countDown()
        }
    }

    private fun playbackClient(
        playback: String,
        paths: MutableList<String> = Collections.synchronizedList(mutableListOf()),
        onPlayback: () -> Unit = {}
    ): TraktClient = TraktClient(
        httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            paths += "${request.method} $path"
            if (path == "/sync/playback") onPlayback()
            val reply = if (path == "/sync/playback") playback else "[]"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("x")
                .body(reply.toResponseBody("application/json".toMediaType())).build()
        }.build()
    )
}
