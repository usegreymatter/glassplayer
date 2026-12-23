package com.glassplayer.tv.hub.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.TraktDeviceCode
import java.io.File
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A subtitle choice and a late read belong to where the work began, not to a value that can repeat. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarriedOwnershipTest {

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

    @get:Rule
    val folder = TemporaryFolder()

    private val io = HeldDispatcher()
    private lateinit var vm: HubViewModel
    private val movie = MediaItemMeta(tmdbId = 7, mediaType = "movie", title = "Film")

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
        vm.offMain.io = io
    }

    private fun file(name: String): File = File(folder.root, name).apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nx\n") }

    private fun onScreen(): HubPlaybackSession = (vm.currentRoute.value as HubRoute.Player).session

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private val copy = RankedStream(
        ScraperStream(infoHash = "abc", title = "Copy", source = LOCAL_CACHE_SOURCE_LABEL, directUrl = "http://lan/film.mkv"),
        score = 1
    )

    private fun launched(url: String, english: File) = HubPlaybackSession(
        request = MediaRequest(url = url, title = "Film", externalSubtitles = listOf(Uri.fromFile(english).toString())),
        meta = movie,
        subtitleSrtFilePath = english.absolutePath,
        rankedCandidates = listOf(copy)
    )

    /** Plays with the cached English file, then the viewer downloads an Arabic one. */
    private fun playEnglishThenDownloadArabic(english: File): File {
        vm.navigateTo(HubRoute.Player(launched("https://cdn.example/a.mkv", english)))
        val arabic = file("arabic.srt")
        assertTrue(runBlocking { vm.keepPlayerSubtitle(arabic.absolutePath, onScreen().playbackId) })
        return arabic
    }

    private fun assertPlays(subtitle: File) {
        assertEquals(subtitle.absolutePath, onScreen().subtitleSrtFilePath)
        assertEquals(listOf(Uri.fromFile(subtitle).toString()), onScreen().request.externalSubtitles)
        assertEquals(subtitle.absolutePath, vm.playerSubtitlePath(onScreen().playbackId))
    }

    @Test
    fun aFreshLaunchOfTheSameTitlePlaysItsOwnCachedSubtitle() {
        val english = file("english.srt")
        playEnglishThenDownloadArabic(english)

        vm.navigateTo(HubRoute.Player(launched("https://cdn.example/again.mkv", english)))

        assertPlays(english)
    }

    @Test
    fun aFreshLaunchWithIdenticalFieldsIsStillProcessed() {
        val english = file("english.srt")
        playEnglishThenDownloadArabic(english)
        val before = onScreen()

        vm.navigateTo(HubRoute.Player(launched("https://cdn.example/a.mkv", english)))

        assertTrue("the launch was bound", onScreen().playbackId != before.playbackId)
        assertPlays(english)
    }

    @Test
    fun voiceHandingBackTheLaunchSubtitleLeavesTheDownloadedOne() {
        val arabic = playEnglishThenDownloadArabic(file("english.srt"))

        vm.startVoiceCapture(srtPath = onScreen().subtitleSrtFilePath) // what the nav host passes
        idle()

        assertEquals(arabic.absolutePath, vm.playerSubtitlePath(onScreen().playbackId))
        vm.switchPlaybackSource(copy.toSwitchableSource(false), 5_000L)
        idle()
        assertPlays(arabic)
    }

    @Test
    fun leavingAfterPressingWaitingAgainDoesNotStrandTheOldTraktCode() {
        vm.navigateTo(HubRoute.Settings)
        vm._settingsState.value = vm._settingsState.value.copy(
            isPollingTrakt = true,
            traktDeviceCode = TraktDeviceCode("device", "USER", "https://trakt.tv/activate", 600, 5)
        )

        vm.startTraktDeviceAuth() // the Waiting button: cancels the poll, then reads the keys
        idle()
        vm.navigateTo(HubRoute.Search)
        io.release()

        assertEquals(false, vm.settingsState.value.isPollingTrakt)
        assertNull(vm.settingsState.value.traktDeviceCode)
    }

    @Test
    fun aReconnectKeepsTheDownloadedSubtitle() {
        // No other candidate to resolve, so the reconnect replays the same URL without leaving Main.
        val english = file("english.srt")
        vm.navigateTo(HubRoute.Player(launched("https://cdn.example/a.mkv", english).copy(rankedCandidates = emptyList())))
        val arabic = file("arabic.srt")
        assertTrue(runBlocking { vm.keepPlayerSubtitle(arabic.absolutePath, onScreen().playbackId) })
        val before = onScreen()

        vm.onPlaybackNetworkErrorImpl(before.playbackId, before.request.url, 2001, 5_000L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))

        assertTrue("the reconnect replayed", onScreen().playbackId != before.playbackId)
        assertPlays(arabic)
    }

    @Test
    fun aSourceSwitchKeepsTheDownloadedSubtitle() {
        val arabic = playEnglishThenDownloadArabic(file("english.srt"))

        vm.switchPlaybackSource(copy.toSwitchableSource(false), 5_000L)
        idle()

        assertEquals("http://lan/film.mkv", onScreen().request.url)
        assertPlays(arabic)
    }

    private fun grid(item: String) = HubRoute.PosterGrid(
        title = "Similar to Film",
        subtitle = "",
        items = listOf(MediaItemMeta(tmdbId = item.length, mediaType = "movie", title = item))
    )

    @Test
    fun aLateReadDoesNotActOnAnotherGridWithTheSameHeading() {
        vm.navigateTo(grid("One"))
        vm.smartPlay(movie)
        val second = grid("Another")
        vm.navigateTo(second)

        io.release()

        assertEquals(second, vm.currentRoute.value) // acting would have opened Settings: no debrid account here
    }

    @Test
    fun postersFillingInDuringAReadDoNotDropThePress() {
        vm.navigateTo(grid("One"))
        vm.smartPlay(movie)
        vm.updateCurrentPosterGrid { it.copy(inCloudKeys = setOf("movie_3")) }

        io.release()

        assertEquals(HubRoute.Settings, vm.currentRoute.value)
    }

    @Test
    fun leavingAndReturningToAnEqualRouteDropsTheLateRead() {
        val first = grid("One")
        vm.navigateTo(first)
        var read: String? = null
        vm.scope.launch { read = vm.readWhileHere { "key" } }
        idle()
        vm.navigateTo(HubRoute.Search)
        assertTrue(vm.navigateBack())
        assertEquals(first, vm.currentRoute.value)

        io.release()

        assertNull(read)
    }
}
