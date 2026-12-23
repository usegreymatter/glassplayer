package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.refreshCloudTorrents
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A refresh that finishes in the background starts no poller; the return does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair6Test {

    private fun pumpUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done()) {
            check(System.nanoTime() < deadline) { "condition never held" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.yield()
        }
    }

    @Test
    fun aRefreshFinishingInTheBackgroundStartsNoPollUntilReturn() {
        val vm = HubViewModel(RuntimeEnvironment.getApplication())
        val entered = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<List<RdTorrent>>()
        vm.debridProvider = object : DebridProvider by vm.realDebridClient {
            override suspend fun getTorrents(limit: Int, page: Int, forceRefresh: Boolean): List<RdTorrent> {
                entered.complete(Unit)
                return answer.await()
            }
        }
        vm.keyStore.seedCredentials(HubCredentials(rdAccessToken = "test-token"))
        try {
            vm.refreshCloudTorrents(silent = true)
            pumpUntil { entered.isCompleted }

            vm.onAppBackground()
            answer.complete(listOf(RdTorrent("1", "Film", "hash", 1L, "downloading")))
            pumpUntil { vm.cloudState.value.torrents.isNotEmpty() }
            assertFalse(vm.cloudOrderPollJob?.isActive == true)

            vm.onAppResumed()
            assertTrue(vm.cloudOrderPollJob?.isActive == true)
        } finally {
            vm.close()
        }
    }
}
