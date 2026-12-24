package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.OnlineSubtitleOption
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.DebridProvider
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.OnlineSubtitleCandidate
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.ResolvedStreamResult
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
