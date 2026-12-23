package com.glassplayer.tv.hub

import android.app.Application
import android.os.Looper
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.ui.HubViewModel
import com.glassplayer.tv.hub.ui.smartPlay
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A resolve that finishes without ever suspending still clears its own spinner. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Repair18Test {

    private lateinit var vm: HubViewModel
    private val movie = MediaItemMeta(tmdbId = 0, mediaType = "movie", title = "Film")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = Dispatchers.Unconfined
        vm.keyStore.seedCredentials(HubCredentials()) // no debrid: the early return
    }

    @After
    fun tearDown() = vm.close()

    private fun play() {
        vm.smartPlay(movie)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aSecondPressThatEndsAtOnceLeavesNoSpinner() {
        play()
        assertFalse(vm.detailState.value.isResolvingStream)
        play() // the first press's finished job is still held while this one runs
        assertFalse(vm.detailState.value.isResolvingStream)
    }
}
