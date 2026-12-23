package com.glassplayer.tv.hub.ui

import android.app.Application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Disconnect cancels a sync the viewer started, and the next one still runs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TraktSyncCancelTest {

    private val built = mutableListOf<HubViewModel>()

    @After
    fun tearDown() = built.forEach { it.close() }

    @Test
    fun disconnectCancelsARunningManualSync() = runBlocking {
        val vm = HubViewModel(RuntimeEnvironment.getApplication()).also { built.add(it) }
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

        vm.disconnectTraktImpl()

        withTimeout(10_000) {
            cancelled.await()
            tap.join() // the button's spinner ends with the call
        }
        var ranAgain = false
        withTimeout(10_000) { vm.trackTraktSync { ranAgain = true } }
        assertTrue(ranAgain)
    }
}
