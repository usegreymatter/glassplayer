package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.LivePlayerBridge
import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.OnlineSubtitleOption
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.MediaDetailsResult
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.NowPlayingSnapshot
import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ResolvedStreamResult
import com.glassplayer.tv.hub.data.TvEpisodeMeta
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Detail streams are reused only for the same title, and late subtitle and provider messages stay with the viewer
 * who asked for them.
 */
@RunWith(RobolectricTestRunner::class)
class KidsLedgerGapsTest {

    private lateinit var harness: KidsSliceHarness
    private val releaseDownload = CountDownLatch(1)

    /** A show that happens to carry the film's TMDB number. */
    private val showWithTheFilmsId = MediaItemMeta(
        tmdbId = kidsSliceFilm.tmdbId, imdbId = "tt0000099", mediaType = "tv", title = "Show"
    )

    @Before fun setUp() {
        harness = KidsSliceHarness()
    }

    @After fun tearDown() {
        releaseDownload.countDown()
        harness.close()
    }

    private fun viewModel(debrid: DebridProvider = KidsSliceDebrid()): HubViewModel = harness.viewModel().also {
        it.keyStore.saveTorBoxApiKey("test-key")
        it.keyStore.setPreferredSubtitleLang("off")
        it.debridProvider = debrid
    }

    private val HubViewModel.playing: HubPlaybackSession? get() = (currentRoute.value as? HubRoute.Player)?.session

    // Reusing Detail streams

    private fun HubViewModel.showDetail(meta: MediaItemMeta, stream: RankedStream) {
        _detailState.value = HubDetailUiState(meta = meta, rankedStreams = listOf(stream))
    }

    @Test fun smartPlayOfAFilmDoesNotPlayTheStreamsOfAShowWithTheSameId() {
        val vm = viewModel()
        vm.showDetail(showWithTheFilmsId, kidsSliceSecond)

        vm.smartPlay(kidsSliceFilm, forceInstant = true)
        pumpKidsSlice { vm.playing != null || vm.detailState.value.errorMessage != null }

        assertNull(vm.playing)
    }

    @Test fun aPickedVersionDoesNotCarryTheStreamsOfAShowWithTheSameId() {
        val vm = viewModel()
        vm.showDetail(showWithTheFilmsId, kidsSliceSecond)

        vm.playManualStream(kidsSliceFilm, kidsSliceFirst)
        pumpKidsSlice { vm.playing != null }

        assertEquals(listOf(kidsSliceFirst), vm.playing?.rankedCandidates)
    }

    @Test fun aPickedVersionKeepsTheStreamsOfItsOwnTitle() {
        val vm = viewModel()
        vm._detailState.value =
            HubDetailUiState(meta = kidsSliceFilm, rankedStreams = listOf(kidsSliceFirst, kidsSliceSecond))

        vm.playManualStream(kidsSliceFilm, kidsSliceFirst)
        pumpKidsSlice { vm.playing != null }

        assertEquals(listOf(kidsSliceFirst, kidsSliceSecond), vm.playing?.rankedCandidates)
    }

    @Test fun goingBackToAShowDoesNotKeepTheFilmWithTheSameId() {
        val vm = viewModel()
        vm.navigateTo(HubRoute.Detail(showWithTheFilmsId))
        vm.navigateTo(HubRoute.Detail(kidsSliceFilm))

        vm.navigateBack()

        assertEquals("tv", vm.detailState.value.meta?.mediaType)
    }

    // Subtitle download failure

    /** Holds a download that will fail, runs [meanwhile], then lets it finish and returns the view model. */
    private fun failedDownload(meanwhile: (HubViewModel) -> Unit): HubViewModel {
        val entered = CountDownLatch(1)
        harness.answers = { request ->
            if (request.url.host == "dl.subdl.com") {
                entered.countDown()
                releaseDownload.await(10, TimeUnit.SECONDS)
                404 to ""
            } else {
                null
            }
        }
        val vm = viewModel()
        val session = vm.playTwoSources()
        val candidate = OnlineSubtitleCandidate(
            id = "s1", releaseName = "Sub", language = "en", source = "SubDL",
            downloadUrl = "https://dl.subdl.com/subtitle/s1.zip"
        )
        vm.onlineSubtitleCandidates = ForPlayback(session.playbackId, listOf(candidate))
        val jobs = vm.scope.coroutineContext[Job]!!
        val before = jobs.children.toSet()
        vm.downloadOnlineSubtitleImpl(OnlineSubtitleOption("s1", "Sub", "en", "SubDL")) { _, _, _ -> }
        // The toast timer is a child too; the download is the one started first.
        val download = (jobs.children.toList() - before).first()
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        meanwhile(vm)
        releaseDownload.countDown()
        pumpKidsSlice { download.isCompleted }
        return vm
    }

    private val failure: String
        get() = RuntimeEnvironment.getApplication().getString(R.string.home_toast_sub_download_failed)

    @Test fun aSubtitleFailureAfterKidsIsSwitchedOnSaysNothing() {
        val vm = failedDownload { it.turnKidsOnForSlice() }

        assertNotEquals(failure, vm.toastMessage.value)
    }

    @Test fun aSubtitleFailureAfterThePlayerIsClosedSaysNothing() {
        val vm = failedDownload { it.navigateBack() }

        assertNotEquals(failure, vm.toastMessage.value)
    }

    @Test fun aSubtitleFailureIsReportedToTheViewerWhoAsked() {
        val vm = failedDownload { }

        assertEquals(failure, vm.toastMessage.value)
    }

    // Subtitle download success

    private class Download(val vm: HubViewModel, val loaded: List<String>)

    /** Holds a download that will succeed, runs [meanwhile], then lets it finish. */
    private fun successfulDownload(meanwhile: (HubViewModel) -> Unit): Download {
        val entered = CountDownLatch(1)
        harness.answers = { request ->
            if (request.url.host == "dl.subdl.com") {
                entered.countDown()
                releaseDownload.await(10, TimeUnit.SECONDS)
                200 to "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
            } else {
                null
            }
        }
        val vm = viewModel()
        val session = vm.playTwoSources()
        val candidate = OnlineSubtitleCandidate(
            id = "s2", releaseName = "Sub", language = "en", source = "SubDL",
            downloadUrl = "https://dl.subdl.com/subtitle/s2.srt"
        )
        vm.onlineSubtitleCandidates = ForPlayback(session.playbackId, listOf(candidate))
        val jobs = vm.scope.coroutineContext[Job]!!
        val before = jobs.children.toSet()
        val loaded = mutableListOf<String>()
        vm.downloadOnlineSubtitleImpl(OnlineSubtitleOption("s2", "Sub", "en", "SubDL")) { uri, _, _ -> loaded += uri }
        val download = (jobs.children.toList() - before).first()
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        meanwhile(vm)
        releaseDownload.countDown()
        pumpKidsSlice { download.isCompleted }
        return Download(vm, loaded)
    }

    private val success: String
        get() = RuntimeEnvironment.getApplication().getString(
            R.string.home_toast_sub_loaded,
            com.glassplayer.tv.languageDisplayName(
                "en", RuntimeEnvironment.getApplication().resources.configuration.locales[0]
            )
        )

    @Test fun aLoadedSubtitleIsReportedToTheViewerWhoAsked() {
        val download = successfulDownload { }

        assertEquals(1, download.loaded.size)
        assertEquals(success, download.vm.toastMessage.value)
    }

    @Test fun aSubtitleLoadedAfterKidsIsSwitchedOnStaysOnTheRunningPlaybackAndSaysNothing() {
        val download = successfulDownload { it.turnKidsOnForSlice() }

        assertEquals(1, download.loaded.size)
        assertNotEquals(success, download.vm.toastMessage.value)
    }

    @Test fun aClosedPlayerGetsNoSubtitle() {
        val download = successfulDownload { it.navigateBack() }

        assertTrue(download.loaded.isEmpty())
        assertNotEquals(success, download.vm.toastMessage.value)
    }

    @Test fun aReplacedPlaybackGetsNoSubtitle() {
        val download = successfulDownload {
            it.navigateTo(
                HubRoute.Player(
                    HubPlaybackSession(
                        request = MediaRequest(url = KidsSliceDebrid.NEXT_URL, title = kidsSliceFilm.title),
                        meta = kidsSliceFilm
                    )
                )
            )
        }

        assertTrue(download.loaded.isEmpty())
        assertNotEquals(success, download.vm.toastMessage.value)
    }

    // IMDb id written into Detail

    @Test fun aFilmsStreamLookupDoesNotGiveItsImdbIdToAShowWithTheSameId() {
        val vm = viewModel()
        vm._detailState.value = HubDetailUiState(meta = showWithTheFilmsId.copy(imdbId = null))

        vm.loadStreamsForMovie(kidsSliceFilm)
        pumpKidsSlice { vm.streamsJob?.isCompleted == true }

        assertNull(vm.detailState.value.meta?.imdbId)
    }

    // Cast and next episode read from Detail

    /** Without an IMDb id, so no intro lookup is made for it. */
    private val show = showWithTheFilmsId.copy(imdbId = null)

    private fun detailsOf(meta: MediaItemMeta, actor: String) = MediaDetailsResult(
        meta = meta,
        recommendations = emptyList(),
        similar = emptyList(),
        director = null,
        cast = listOf(CastMember(personId = 1, name = actor, character = null, profilePath = null)),
        trailerYoutubeKey = null
    )

    private fun episode(number: Int, title: String) = TvEpisodeMeta(
        tmdbId = number, seasonNumber = 1, episodeNumber = number, title = title, overview = "",
        stillPath = null, airDate = null, runtimeMin = null, rating = 0.0
    )

    private fun HubViewModel.playShowOverDetail(detail: HubDetailUiState) {
        _detailState.value = detail
        playManualStream(show, kidsSliceFirst, season = 1, episode = 1)
        pumpKidsSlice { playing != null }
    }

    @Test fun aShowDoesNotTakeTheCastOfAFilmWithTheSameId() {
        val vm = viewModel()

        vm.playShowOverDetail(HubDetailUiState(meta = kidsSliceFilm, details = detailsOf(kidsSliceFilm, "Film actor")))

        assertEquals(emptyList<String>(), vm.playing?.castMembers?.map { it.name })
    }

    @Test fun aShowTakesItsOwnCastFromDetail() {
        val vm = viewModel()

        vm.playShowOverDetail(HubDetailUiState(meta = show, details = detailsOf(show, "Show actor")))

        assertEquals(listOf("Show actor"), vm.playing?.castMembers?.map { it.name })
    }

    private fun answerTmdb(bodies: Map<String, String>) {
        harness.answers = { request ->
            bodies.entries.firstOrNull { request.url.encodedPath.endsWith(it.key) }?.let { 200 to it.value }
        }
    }

    @Test fun theNextEpisodeIsNotReadFromAFilmWithTheSameId() {
        answerTmdb(
            mapOf("/tv/77/season/1" to """{"episodes":[{"season_number":1,"episode_number":2,"name":"Show two"}]}""")
        )
        val vm = viewModel()
        vm.keyStore.updateFromLanConfig(tmdbKey = "test-tmdb")

        vm.playShowOverDetail(HubDetailUiState(meta = kidsSliceFilm, seasonEpisodes = listOf(episode(2, "Film two"))))
        pumpKidsSlice { vm.playing?.nextEpisode != null }

        assertEquals("Show two", vm.playing?.nextEpisode?.title)
    }

    @Test fun theNextSeasonIsNotReadFromAFilmWithTheSameId() {
        answerTmdb(
            mapOf(
                "/tv/77/season/1" to """{"episodes":[{"season_number":1,"episode_number":1,"name":"Only"}]}""",
                "/tv/77/season/2" to """{"episodes":[{"season_number":2,"episode_number":1,"name":"Next season"}]}""",
                "/tv/77" to """{"id":77,"name":"Show","seasons":[{"season_number":1,"episode_count":1},""" +
                    """{"season_number":2,"episode_count":1}]}"""
            )
        )
        val vm = viewModel()
        vm.keyStore.updateFromLanConfig(tmdbKey = "test-tmdb")

        vm.playShowOverDetail(HubDetailUiState(meta = kidsSliceFilm, details = detailsOf(kidsSliceFilm, "Film actor")))
        pumpKidsSlice { vm.playing?.nextEpisode != null }

        assertEquals("Next season", vm.playing?.nextEpisode?.title)
    }

    @Test fun theNextEpisodeIsReadFromTheShowsOwnDetail() {
        val vm = viewModel()

        vm.playShowOverDetail(HubDetailUiState(meta = show, seasonEpisodes = listOf(episode(2, "Show two"))))

        assertEquals("Show two", vm.playing?.nextEpisode?.title)
    }

    // Cast sent to the phone

    /** What the phone is told while the show plays and [detail] is the last Detail state. */
    @Suppress("UNCHECKED_CAST")
    private fun phoneCast(detail: HubDetailUiState): List<String> {
        val vm = viewModel()
        pumpKidsSlice { vm.lanConfigServer != null }
        vm.navigateTo(
            HubRoute.Player(
                HubPlaybackSession(request = MediaRequest(url = KidsSliceDebrid.FIRST_URL, title = "Show"), meta = show)
            )
        )
        vm._detailState.value = detail
        // An idle player.
        vm.livePlayerBridge = LivePlayerBridge(
            getPositionMs = { 0L },
            getDurationMs = { 0L },
            isPaused = { false },
            isNightMode = { false },
            getChapters = { emptyList() },
            togglePause = {},
            seekRelativeMs = {},
            toggleNightMode = {},
            triggerWhatDidTheySay = {}
        )
        val field = LanConfigServer::class.java.getDeclaredField("nowPlayingProvider").apply { isAccessible = true }
        val nowPlaying = field.get(vm.lanConfigServer) as () -> NowPlayingSnapshot?
        return nowPlaying()!!.cast.map { it.name }
    }

    @Test fun thePhoneIsNotSentTheCastOfAFilmWithTheSameId() {
        val cast = phoneCast(HubDetailUiState(meta = kidsSliceFilm, details = detailsOf(kidsSliceFilm, "Film actor")))

        assertEquals(emptyList<String>(), cast)
    }

    @Test fun thePhoneIsSentTheShowsOwnCast() {
        val cast = phoneCast(HubDetailUiState(meta = show, details = detailsOf(show, "Show actor")))

        assertEquals(listOf("Show actor"), cast)
    }

    // Provider progress text

    /** Keeps the progress callback and never answers, like a provider still working on its own thread. */
    private class ProgressDebrid(base: DebridProvider = KidsSliceDebrid()) : DebridProvider by base {
        @Volatile var progress: ((String) -> Unit)? = null

        override suspend fun resolveBestCachedStream(
            rankedStreams: List<RankedStream>,
            maxAttempts: Int,
            season: Int?,
            episode: Int?,
            onProgress: ((String) -> Unit)?
        ): ResolvedStreamResult {
            progress = onProgress
            awaitCancellation()
        }
    }

    private fun resolving(debrid: ProgressDebrid): HubViewModel {
        val vm = viewModel(debrid)
        vm.playManualStream(kidsSliceFilm, kidsSliceFirst)
        pumpKidsSlice { debrid.progress != null }
        return vm
    }

    @Test fun providerProgressReachesTheViewerWhoAsked() {
        val debrid = ProgressDebrid()
        val vm = resolving(debrid)

        debrid.progress!!.invoke("Trying TorBox…")

        assertEquals(
            RuntimeEnvironment.getApplication().providerProgressText("Trying TorBox…"),
            vm.detailState.value.resolvingStatus
        )
    }

    @Test fun lateProviderProgressIsDroppedAfterAViewerChange() {
        val debrid = ProgressDebrid()
        val vm = resolving(debrid)
        vm.turnKidsOnForSlice()

        debrid.progress!!.invoke("Trying TorBox…")

        assertNull(vm.detailState.value.resolvingStatus)
    }
}
