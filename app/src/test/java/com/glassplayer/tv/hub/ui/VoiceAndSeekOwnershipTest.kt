package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.FakeAndroidKeyStore
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import com.glassplayer.tv.hub.voice.RecommendationFilters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Invariant: a pending voice or player action reaches only the viewer and playback it was made for. */
@RunWith(RobolectricTestRunner::class)
class VoiceAndSeekOwnershipTest {

    private val opened = mutableListOf<HubViewModel>()
    private val film = MediaItemMeta(tmdbId = 77, mediaType = "movie", title = "Film")
    private val movie = ActiveMovieContext(title = "Film", currentPositionSec = 60.0)

    @Before fun setUp() {
        FakeAndroidKeyStore.install()
    }

    @After fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        FakeAndroidKeyStore.uninstall()
    }

    private fun viewModel(): HubViewModel = HubViewModel(RuntimeEnvironment.getApplication()).also { opened += it }

    private fun HubViewModel.play(source: String = "s1"): HubPlaybackSession {
        val session = HubPlaybackSession(
            request = MediaRequest(url = "http://127.0.0.1:1/$source.mkv", title = "Film"),
            meta = film,
            activeSourceId = source
        )
        navigateTo(HubRoute.Player(session))
        return (currentRoute.value as HubRoute.Player).session
    }

    private fun HubViewModel.toggleKids() = assertTrue(toggleProfileKidsMode(activeProfile.value.id))

    @Test fun aPermissionAnswerAfterAKidsToggleStartsNothing() {
        val vm = viewModel()
        vm.play()
        vm.stampMicRequest(movie, emptyList())
        vm.toggleKids()
        assertNull(vm.takeMicRequest())
    }

    @Test fun aPermissionAnswerForTheSameViewerKeepsTheMovieOnce() {
        val vm = viewModel()
        vm.play()
        vm.stampMicRequest(movie, emptyList())
        assertEquals(movie, vm.takeMicRequest()?.first)
        assertNull(vm.takeMicRequest())
    }

    @Test fun aPermissionAnswerOverAReplacementForgetsTheMovie() {
        val vm = viewModel()
        vm.play()
        vm.stampMicRequest(movie, emptyList())
        vm.play("s2")
        val taken = vm.takeMicRequest()!!
        assertNull(taken.first)
    }

    @Test fun thePlaybackThatAskedGetsItsSeekOnce() {
        val vm = viewModel()
        val session = vm.play()
        vm.offerSceneSeek(120.0)
        assertTrue(vm.playerActions.takeSeek(session.playbackId))
        assertFalse(vm.playerActions.takeSeek(session.playbackId))
    }

    @Test fun aReplacementPlaybackGetsNoSeekAndNoReplay() {
        val vm = viewModel()
        vm.play()
        vm.offerSceneSeek(120.0)
        vm.offerReplay()
        val next = vm.play("s2")
        assertNull(vm.pendingSceneSeekSec.value)
        assertFalse(vm.playerActions.takeSeek(next.playbackId))
        assertFalse(vm.playerActions.takeReplay(next.playbackId))
    }

    @Test fun aKidsToggleDropsPendingActionsOfTheKeptPlayer() {
        val vm = viewModel()
        val session = vm.play()
        vm.offerSceneSeek(120.0)
        vm.offerReplay()
        vm.toggleKids()
        assertEquals(session.playbackId, (vm.currentRoute.value as HubRoute.Player).session.playbackId)
        assertNull(vm.pendingSceneSeekSec.value)
        assertFalse(vm.playerActions.takeSeek(session.playbackId))
        assertFalse(vm.playerActions.takeReplay(session.playbackId))
    }

    @Test fun aRequestedSourceSwitchIsHandedOverOnce() {
        val vm = viewModel()
        val origin = vm.play()
        vm.playerActions.requestSwitch(origin.playbackId, "s2")
        val next = vm.play("s2")
        assertTrue(vm.playerActions.takeSwitch(next.playbackId))
        assertFalse(vm.playerActions.takeSwitch(next.playbackId))
    }

    @Test fun aCancelledSourceSwitchReachesNoLaterPlayback() {
        val vm = viewModel()
        val origin = vm.play()
        vm.playerActions.requestSwitch(origin.playbackId, "s2")
        vm.cancelSmartPlay()
        val next = vm.play("s2")
        assertFalse(vm.playerActions.takeSwitch(next.playbackId))
    }

    @Test fun anotherReplacementDropsTheSourceSwitch() {
        val vm = viewModel()
        val origin = vm.play()
        vm.playerActions.requestSwitch(origin.playbackId, "s2")
        vm.play("s3")
        val later = vm.play("s2")
        assertFalse(vm.playerActions.takeSwitch(later.playbackId))
    }

    /** A controller whose delegate waits on [gate], as a slow lookup would. */
    private fun controller(
        intent: VoiceIntent,
        gate: CompletableDeferred<Unit>,
        refusal: String? = null
    ): VoiceSessionController {
        val client = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = intent
        }
        val delegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(
                query: String,
                mediaType: MediaKind,
                yearHint: Int?,
                animatedHint: Boolean?
            ): List<VoiceMediaCandidate> = emptyList()

            override suspend fun findSimilar(
                referenceTitle: String,
                filters: RecommendationFilters,
                curatedTitles: List<String>
            ): List<VoiceMediaCandidate> = emptyList()

            override suspend fun discoverByProvider(
                providerName: String,
                genre: String?,
                maxRuntimeMin: Int?,
                minYear: Int?,
                mediaType: MediaKind
            ): List<VoiceMediaCandidate> = emptyList()

            override suspend fun answerMovieQuestionSoFar(
                question: String,
                activeMovie: ActiveMovieContext?
            ): VoiceSessionState.ResolvedMovieAnswer {
                gate.await()
                return VoiceSessionState.ResolvedMovieAnswer("Film", question, "Because.", "1:00")
            }

            override suspend fun generateRecap(
                title: String,
                mediaType: MediaKind,
                season: Int?,
                episode: Int?
            ): List<String> {
                gate.await()
                return emptyList()
            }
        }
        return VoiceSessionController(client, delegate).also { it.refusal = { refusal } }
    }

    private fun assertLateResultLeavesNoHistory(intent: VoiceIntent) = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val controller = controller(intent, gate)
        val request = async(start = CoroutineStart.UNDISPATCHED) { controller.handleTranscript("why did he leave", movie) }
        controller.reset() // the viewer changed while the lookup was out
        gate.complete(Unit)
        assertEquals(VoiceSessionState.Superseded, request.await())
        assertTrue(controller.history.isEmpty())
    }

    @Test fun aDelayedAnswerIsNotAddedToHistory() {
        assertLateResultLeavesNoHistory(VoiceIntent.AskMovieSoFar("why did he leave"))
    }

    @Test fun aDelayedFailureMessageIsNotAddedToHistory() {
        assertLateResultLeavesNoHistory(VoiceIntent.Recap(title = "Rejected"))
    }

    @Test fun aRefusedRecapDoesNotNameTheTitle() = runBlocking {
        val gate = CompletableDeferred(Unit)
        val controller = controller(VoiceIntent.Recap(title = "Rejected"), gate, refusal = "Not here.")
        val state = controller.handleTranscript("recap rejected", null) as VoiceSessionState.Clarifying
        assertEquals("Not here.", state.message)
        assertFalse(controller.history.any { it.role == "assistant" && "Rejected" in it.text })
    }
}
