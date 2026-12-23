package com.glassplayer.tv.hub

import android.app.Application
import com.glassplayer.tv.hub.data.FakeTrakt
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LoginSnapshot
import com.glassplayer.tv.hub.data.TraktLoginState
import com.glassplayer.tv.hub.data.WatchProgressEntry
import com.glassplayer.tv.hub.data.WatchProgressStore
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.syncTraktNowImpl
import com.glassplayer.tv.hub.ui.trackTraktSync
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A manual sync of one profile never publishes on another profile's Home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair4Test {

    /** Runs nothing until the test says so, one resumption at a time. */
    private class Steps : CoroutineDispatcher() {
        private val queue = LinkedBlockingQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.put(block)
        }
        fun next(): Runnable = requireNotNull(queue.poll(20, TimeUnit.SECONDS)) { "nothing resumed" }
    }

    private val trakt = FakeTrakt()
    private lateinit var vm: HubViewModel

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        TraktLoginState.PROCESS.snapshot = null // shared by every ViewModel of the process
    }

    /** A signed-in login whose progress pull goes to [trakt]. */
    private fun signIn() {
        WatchProgressStore::class.java.getDeclaredField("trakt").apply { isAccessible = true }
            .set(vm.watchProgressStore, trakt.client)
        // Robolectric has no AndroidKeyStore, so nothing encrypted can be saved: seed the store's read cache.
        vm.keyStore.javaClass.getDeclaredField("cachedCredentials").apply { isAccessible = true }
            .set(vm.keyStore, HubCredentials(traktClientId = "cid"))
        assertEquals("cid", vm.keyStore.getCredentials().traktClientId)
        TraktLoginState.PROCESS.snapshot = LoginSnapshot("a1", "r1", System.currentTimeMillis() + 86_400_000L)
    }

    @Test
    fun aReadHeldAcrossAProfileSwitchIsNotPublished() {
        signIn()
        vm.watchProgressStore.upsertProgress(
            WatchProgressEntry(tmdbId = 603, mediaType = "movie", title = "A's film", positionMs = 600_000L, durationMs = 3_600_000L)
        )
        val pulling = CountDownLatch(1)
        val release = CountDownLatch(1)
        trakt.before = {
            if (it == "GET /sync/playback") {
                pulling.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
        }
        val steps = Steps()
        val scope = CoroutineScope(Job())
        scope.launch(steps) { vm.syncTraktNowImpl() }

        steps.next().run() // up to the pull
        assertTrue(pulling.await(20, TimeUnit.SECONDS))
        release.countDown()
        val afterPull = steps.next()
        synchronized(vm.watchProgressStore) { afterPull.run() } // the read cannot finish before this returns
        val publish = steps.next() // A's Continue Watching is read and not yet published

        val other = vm.createProfile("B", 0xFF000000L, false)
        assertTrue(vm.switchProfile(other.id))
        publish.run()

        assertTrue(vm.homeState.value.continueWatching.none { it.tmdbId == 603 })
        scope.cancel()
    }

    @Test
    fun aProfileSwitchCancelsARunningManualSync() = runBlocking {
        val other = vm.createProfile("B", 0xFF000000L, false)
        val cancelled = CompletableDeferred<Unit>()
        val tap = launch(start = CoroutineStart.UNDISPATCHED) {
            vm.trackTraktSync {
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
        }

        assertTrue(vm.switchProfile(other.id))

        withTimeout(10_000) {
            cancelled.await()
            tap.join()
        }
    }
}
