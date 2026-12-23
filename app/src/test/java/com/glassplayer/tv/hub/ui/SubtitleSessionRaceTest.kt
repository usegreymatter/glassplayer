package com.glassplayer.tv.hub.ui

import android.app.Application
import android.net.Uri
import android.os.Looper
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.MediaItemMeta
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * The player's subtitle is tied to its playback. Robolectric's paused main looper is the controlled Main:
 * a store that comes from another thread waits there until the test idles it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SubtitleSessionRaceTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var vm: HubViewModel

    @Before
    fun setUp() {
        vm = HubViewModel(RuntimeEnvironment.getApplication())
    }

    private fun session(
        url: String,
        subtitle: String? = null,
        season: Int? = null,
        episode: Int? = null,
        tmdb: Int = 100,
        imdb: String? = "tt0100",
        mediaType: String = if (season != null) "tv" else "movie"
    ) = HubPlaybackSession(
        request = MediaRequest(url = url, title = "Title"),
        meta = MediaItemMeta(tmdbId = tmdb, imdbId = imdb, mediaType = mediaType, title = "Title"),
        season = season,
        episode = episode,
        subtitleSrtFilePath = subtitle
    )

    private fun file(name: String): File = File(folder.root, name).apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nx\n") }

    private fun onScreen(): HubPlaybackSession = (vm.currentRoute.value as HubRoute.Player).session

    /** Stores [path] for [playbackId] as a fetch would, from the test's Main thread. */
    private fun keepOnMain(path: String, playbackId: Long): Boolean = runBlocking { vm.keepPlayerSubtitle(path, playbackId) }

    // ---- E2: the check and the store run on Main --------------------------------------------------

    @Test
    fun aSubtitleFetchedOffMainIsStoredOnMainNotOnTheCallersThread() {
        vm.navigateTo(HubRoute.Player(session("https://example.test/a.mkv")))
        val playbackId = onScreen().playbackId
        val fetched = file("a.ar.srt")
        val finished = CountDownLatch(1)
        Thread {
            runBlocking { vm.keepPlayerSubtitle(fetched.absolutePath, playbackId) }
            finished.countDown()
        }.start()
        // The store is queued for Main, so the worker cannot finish until Main runs and nothing is stored yet.
        assertFalse("the store must not run on the caller's thread", finished.await(2, TimeUnit.SECONDS))
        assertNull(vm.playerSubtitle(playbackId))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertEquals(fetched.absolutePath, vm.playerSubtitlePath(playbackId))
    }

    @Test
    fun aFetchThatLandsAfterAHandoffIsDroppedAndTheNewPlaybackStartsClean() {
        vm.navigateTo(HubRoute.Player(session("https://example.test/a.mkv")))
        val playbackA = onScreen().playbackId
        val late = file("a-late.ar.srt")
        val finished = CountDownLatch(1)
        var kept: Boolean? = null
        Thread {
            kept = runBlocking { vm.keepPlayerSubtitle(late.absolutePath, playbackA) }
            finished.countDown()
        }.start()
        assertFalse(finished.await(2, TimeUnit.SECONDS))
        vm.navigateTo(HubRoute.Player(session("https://example.test/b.mkv", season = 1, episode = 2, tmdb = 200)))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertEquals(false, kept)
        assertNull(vm.playerSubtitlePath(playbackA))
        assertNull(vm.playerSubtitlePath(onScreen().playbackId))
    }

    // ---- E3: a fetched subtitle of the same title is carried into the new session -----------------

    @Test
    fun aFetchedSubtitleOfTheSameTitleReachesTheNewSessionsPlayerRequest() {
        vm.navigateTo(HubRoute.Player(session("https://example.test/a.mkv")))
        val fetched = file("a.ar.srt")
        assertTrue(keepOnMain(fetched.absolutePath, onScreen().playbackId))

        vm.navigateTo(HubRoute.Player(session("https://example.test/a-reconnect.mkv")))

        val next = onScreen()
        assertEquals(fetched.absolutePath, next.subtitleSrtFilePath)
        assertEquals(listOf(Uri.fromFile(fetched).toString()), next.request.externalSubtitles)
        assertEquals(fetched.absolutePath, vm.playerSubtitlePath(next.playbackId))
    }

    @Test
    fun aSubtitleFromTheOldSourceIsNeverCarriedIntoTheNewSession() {
        val extracted = file("extracted.en.srt")
        vm.navigateTo(HubRoute.Player(session("https://example.test/a.mkv", subtitle = extracted.absolutePath)))
        assertTrue(keepOnMain(extracted.absolutePath, onScreen().playbackId))

        vm.navigateTo(HubRoute.Player(session("https://example.test/b.mkv")))

        assertNull(onScreen().subtitleSrtFilePath)
        assertNull(vm.playerSubtitlePath(onScreen().playbackId))
    }

    @Test
    fun aFetchedSubtitleIsNotCarriedIntoAnotherEpisode() {
        vm.navigateTo(HubRoute.Player(session("https://example.test/s1e1.mkv", season = 1, episode = 1, tmdb = 200)))
        assertTrue(keepOnMain(file("s1e1.ar.srt").absolutePath, onScreen().playbackId))

        vm.navigateTo(HubRoute.Player(session("https://example.test/s1e2.mkv", season = 1, episode = 2, tmdb = 200)))

        assertNull(onScreen().subtitleSrtFilePath)
    }

    @Test
    fun anExplicitSubtitleOfTheNewSessionWins() {
        vm.navigateTo(HubRoute.Player(session("https://example.test/a.mkv")))
        assertTrue(keepOnMain(file("a.ar.srt").absolutePath, onScreen().playbackId))
        val chosen = file("chosen.en.srt")

        vm.navigateTo(HubRoute.Player(session("https://example.test/b.mkv", subtitle = chosen.absolutePath)))

        assertEquals(chosen.absolutePath, onScreen().subtitleSrtFilePath)
        assertEquals(chosen.absolutePath, vm.playerSubtitlePath(onScreen().playbackId))
    }

    // ---- E6: a handoff cancels an in-flight translation and clears its spinner ---------------------

    @Test
    fun aHandoffCancelsAnInFlightTranslationAndClearsItsSpinner() {
        vm.navigateTo(HubRoute.Player(session("https://example.test/a.mkv")))
        val translation: Job = vm.scope.launch { awaitCancellation() }
        vm.translateSubtitlesJob = translation
        vm._isTranslatingSubtitles.value = true

        vm.navigateTo(HubRoute.Player(session("https://example.test/b.mkv", tmdb = 300)))

        assertTrue("the stale translation must be cancelled", translation.isCancelled)
        assertFalse(vm.isTranslatingSubtitles.value)
        assertNull(vm.translateSubtitlesJob)
    }

    // ---- A superseded fetch leaves the newer fetch's spinner alone ---------------------------------

    @Test
    fun aSupersededSubtitleSearchLeavesTheNewerSpinnerOn() {
        val held = ArrayDeque<Runnable>()
        vm.offMain.io = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                held.add(block)
            }
        }
        vm.navigateTo(HubRoute.Player(session("https://example.test/a.mkv")))
        vm.searchOnlineSubtitlesForActiveSession("en")
        shadowOf(Looper.getMainLooper()).idle()
        val older = vm.onlineSubtitlesJob!!
        vm.searchOnlineSubtitlesForActiveSession("ar")
        shadowOf(Looper.getMainLooper()).idle()

        held.removeFirst().run() // only the cancelled search; the newer one stays in flight
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("the older search has finished", older.isCompleted)
        assertTrue(vm.isSearchingOnlineSubtitles.value)
    }

    // ---- Pure decisions the production path calls -------------------------------------------------

    private val tvEpisode = SubtitleTitle(mediaType = "tv", tmdbId = 200, imdbId = "tt0200", season = 1, episode = 1)
    private val storedEpisodeFetch = PlayerSrt("/cache/s1e1.ar.srt", fetchedFor = tvEpisode)

    @Test
    fun everyTitleFieldMustMatchToCarryOver() {
        val keep = { next: SubtitleTitle -> carryOverSubtitle(storedEpisodeFetch, next, nextHasOwnSubtitle = false) { true } }
        assertEquals(storedEpisodeFetch, keep(tvEpisode))
        assertNull(keep(tvEpisode.copy(episode = 2)))
        assertNull(keep(tvEpisode.copy(season = 2)))
        assertNull(keep(tvEpisode.copy(mediaType = "movie", season = null, episode = null)))
    }

    @Test
    fun aTitleWithoutAnIdIsNeverCarried() {
        val anonymous = SubtitleTitle(mediaType = "tv", tmdbId = null, imdbId = null, season = 1, episode = 1)
        assertNull(carryOverSubtitle(PlayerSrt("/cache/x.srt", anonymous), anonymous, false) { true })
    }

    @Test
    fun aMissingFileIsNotCarried() {
        assertNull(carryOverSubtitle(storedEpisodeFetch, tvEpisode, nextHasOwnSubtitle = false) { false })
    }
}
