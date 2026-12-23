package com.glassplayer.tv.hub.ui

import android.app.Application
import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.SkipSegmentKind
import com.glassplayer.tv.SkippableSegment
import com.glassplayer.tv.hub.data.MediaItemMeta
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What one playback started or stored must not survive into the next one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackHandoffTest {

    private lateinit var vm: HubViewModel

    private val chapters = listOf(MediaChapter(index = 0, title = "One", timeSec = 1.0))
    private val segments = listOf(
        SkippableSegment(chapterIndex = -1, title = "Intro", kind = SkipSegmentKind.INTRO, startMs = 0L, endMs = 1_000L)
    )

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() = vm.close()

    private fun play(url: String, tmdb: Int) = vm.navigateTo(
        HubRoute.Player(
            HubPlaybackSession(
                request = MediaRequest(url = url, title = "Title"),
                meta = MediaItemMeta(tmdbId = tmdb, mediaType = "movie", title = "Title")
            )
        )
    )

    private class Running(val perPlayback: List<Job>, val titleLevel: List<Job>)

    private fun startPlayerWork(): Running {
        fun job(): Job = vm.scope.launch { awaitCancellation() }
        val perPlayback = List(4) { job() }
        vm.sceneJumpJob = perPlayback[0]
        vm.onlineSubtitlesJob = perPlayback[1]
        vm.autoRescueSubJob = perPlayback[2]
        vm.aiChaptersJob = perPlayback[3]
        val titleLevel = List(2) { job() }
        vm.introDbJob = titleLevel[0]
        vm.playerMetadataJob = titleLevel[1]
        vm.activePlayerChapters = chapters
        vm._aiChapters.value = chapters
        vm._isGeneratingAiChapters.value = true
        vm._externalSkipSegments.value = segments
        return Running(perPlayback, titleLevel)
    }

    @Test
    fun aHandoffToAnotherTitleDropsEverythingOfTheReplacedPlayback() {
        play("https://example.test/a.mkv", tmdb = 100)
        val work = startPlayerWork()

        play("https://example.test/b.mkv", tmdb = 200)

        assertTrue((work.perPlayback + work.titleLevel).all { it.isCancelled })
        assertTrue(vm.activePlayerChapters.isEmpty())
        assertTrue(vm.aiChapters.value.isEmpty())
        assertTrue(vm.externalSkipSegments.value.isEmpty())
        assertFalse(vm.isGeneratingAiChapters.value)
    }

    @Test
    fun aReconnectOfTheSameTitleKeepsTitleDataNothingWouldReload() {
        play("https://example.test/a.mkv", tmdb = 100)
        val work = startPlayerWork()

        play("https://example.test/a-reconnect.mkv", tmdb = 100)

        assertTrue(work.perPlayback.all { it.isCancelled })
        assertTrue(work.titleLevel.none { it.isCancelled })
        assertTrue(vm.activePlayerChapters.isEmpty())
        assertEquals(chapters, vm.aiChapters.value)
        assertEquals(segments, vm.externalSkipSegments.value)
        assertFalse(vm.isGeneratingAiChapters.value)
    }

    @Test
    fun leavingThePlayerClearsItsChapters() {
        play("https://example.test/a.mkv", tmdb = 100)
        startPlayerWork()

        vm.navigateTo(HubRoute.Home)

        assertTrue(vm.activePlayerChapters.isEmpty())
        assertTrue(vm.aiChapters.value.isEmpty())
        assertFalse(vm.isGeneratingAiChapters.value)
    }
}
