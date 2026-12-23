package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.ui.HubRoute
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.smartPlay
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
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

/** Replacing a play request is not an exit: Back still works while the new one reads its keys. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair2Test {

    /** Holds the credential read until the test releases it. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            held.add(block)
        }
        fun release() {
            while (held.isNotEmpty()) held.removeFirst().run()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val io = HeldDispatcher()
    private lateinit var vm: HubViewModel
    private val movie = MediaItemMeta(tmdbId = 0, mediaType = "movie", title = "Film")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = io
        vm.navigateTo(HubRoute.Search)
    }

    @After
    fun tearDown() = vm.close()

    private fun play() {
        vm.smartPlay(movie)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun assertBackLeavesAndNothingOpensLater() {
        assertTrue(vm.navigateBack())
        assertEquals(HubRoute.Home, vm.currentRoute.value)
        io.release()
        assertEquals(HubRoute.Home, vm.currentRoute.value) // a live start would have opened Settings
    }

    @Test
    fun backWorksAfterASecondPlayPress() {
        play()
        play()
        assertBackLeavesAndNothingOpensLater()
    }

    @Test
    fun aPlayRightAfterAnExitTakesTheSessionBeforeItsKeyRead() {
        play()
        assertTrue(vm.navigateBack())
        vm.navigateTo(HubRoute.Search)
        play()
        assertBackLeavesAndNothingOpensLater()
    }

    @Test
    fun aRealDoubleBackAfterAnExitIsStillSwallowed() {
        play()
        assertTrue(vm.navigateBack())
        assertTrue(vm.navigateBack()) // Home is the root: only the swallow answers true here
        io.release()
        assertEquals(HubRoute.Home, vm.currentRoute.value)
    }
}
