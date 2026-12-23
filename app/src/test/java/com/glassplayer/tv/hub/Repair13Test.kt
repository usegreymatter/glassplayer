package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.GPStartup
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.ui.HubRoute
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.smartPlay
import com.glassplayer.tv.hub.versions.VersionsBack
import com.glassplayer.tv.hub.versions.versionsBack
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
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
import org.robolectric.shadows.ShadowLog

/** A Play press is a cancellable start from the press on, including while the keys are read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair13Test {

    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held.add(block)
        }
        fun releaseOne() {
            held.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
        }
        fun release() {
            while (held.isNotEmpty()) releaseOne()
        }
    }

    private val io = HeldDispatcher()
    private lateinit var vm: HubViewModel
    private val movie = MediaItemMeta(tmdbId = 0, mediaType = "movie", title = "Film")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = io
        GPStartup.finish("reset")
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        try {
            io.release()
        } finally {
            vm.close()
        }
    }

    private fun resolving() = vm.detailState.value.isResolvingStream

    private fun timing(stage: String) =
        ShadowLog.getLogsForTag(GPStartup.TAG).count { it.msg.contains("ms $stage") }

    @Test
    fun backDuringTheKeyReadCancelsThePlayEvenWithVersionsOpen() {
        vm.smartPlay(movie)
        // What the Detail screen's Back handlers read: Versions yields to a resolve in flight
        assertEquals(VersionsBack.CLOSE_AND_FOCUS_PILL, versionsBack(true, false, false))
        assertTrue(resolving())
        vm.cancelSmartPlay() // what its resolving Back handler calls
        assertFalse(resolving())
        io.release()
        assertEquals(HubRoute.Home, vm.currentRoute.value)
        assertFalse(resolving())
        assertEquals(1, timing("cancelled"))
    }

    @Test
    fun aReadAbandonedByLeavingClearsTheSpinnerAndEndsItsTiming() {
        vm.smartPlay(movie)
        vm.navigateTo(HubRoute.Search)
        io.release()
        assertFalse(resolving())
        assertEquals(1, timing("aborted"))
    }

    @Test
    fun theOlderPressLeavesTheNewerOnesStateAndTimingAlone() {
        vm.smartPlay(movie)
        vm.smartPlay(movie)
        io.releaseOne() // only the older read
        assertTrue(resolving())
        assertEquals(0, timing("cancelled"))
        io.release()
        assertFalse(resolving())
        assertEquals(1, timing("aborted"))
    }
}
