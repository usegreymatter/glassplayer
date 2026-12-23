package com.glassplayer.tv.hub.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.io.File
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A handoff keeps the viewer's subtitle, and late work only acts while it still owns the screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HandoffAndLateResultTest {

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

    private lateinit var vm: HubViewModel
    private val movie = MediaItemMeta(tmdbId = 7, mediaType = "movie", title = "Film")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
    }

    private fun onScreen() = (vm.currentRoute.value as HubRoute.Player).session

    @Test
    fun aSourceSwitchKeepsTheDownloadedSubtitleOverTheInheritedOne() {
        val english = File.createTempFile("english", ".srt")
        val arabic = File.createTempFile("arabic", ".srt")
        val request = MediaRequest(
            url = "https://cdn.example/a.mkv",
            title = "Film",
            externalSubtitles = listOf(Uri.fromFile(english).toString())
        )
        vm.navigateTo(HubRoute.Player(HubPlaybackSession(request, meta = movie, subtitleSrtFilePath = english.absolutePath)))
        val first = onScreen()
        vm.activePlayerSrtPath = ForPlayback(first.playbackId, PlayerSrt(arabic.absolutePath, first.titleIdentity()))

        val switched = first.copy(request = first.request.copy(url = "https://cdn.example/b.mkv"), inheritsSubtitle = true)
        vm.navigateTo(HubRoute.Player(switched))

        assertEquals(arabic.absolutePath, onScreen().subtitleSrtFilePath)
        assertEquals(listOf(Uri.fromFile(arabic).toString()), onScreen().request.externalSubtitles)
    }

    @Test
    fun aReadSurvivesDataFillingInOnTheSameScreen() {
        val io = HeldDispatcher()
        vm.offMain.io = io
        val request = MediaRequest(url = "https://cdn.example/a.mkv", title = "Film")
        vm.navigateTo(HubRoute.Player(HubPlaybackSession(request, meta = movie)))
        var read: String? = null
        vm.scope.launch { read = vm.readWhileHere { "key" } }

        vm._currentRoute.value = HubRoute.Player(onScreen().copy(episodeTitle = "filled in later"))
        io.release()

        assertEquals("key", read)
    }

    @Test
    fun aReplacedLanServerDoesNotOverwriteTheNewLink() {
        val old = LanConfigServer(keyStore = vm.keyStore, port = 0)
        old.start()
        try {
            // The ViewModel's own server publishes from another thread; stopped, it can no longer touch the link.
            vm.stopLanConfigServer()
            vm._settingsState.update { it.copy(lanServerUrl = "http://new-server") }
            val job = vm.scope.launch { vm.keepPhoneLinkFresh(old) } // vm.lanConfigServer is not `old`
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
            job.cancel()

            assertEquals("http://new-server", vm.settingsState.value.lanServerUrl)
        } finally {
            old.stop()
        }
    }
}
