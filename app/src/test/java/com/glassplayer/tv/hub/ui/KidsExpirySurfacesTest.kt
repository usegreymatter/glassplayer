package com.glassplayer.tv.hub.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.glassplayer.tv.ComposeHostActivityRule
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RatingEvidence
import com.glassplayer.tv.hub.data.TmdbClient
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** What a Kids viewer still sees once the rating evidence for a title has run out. Running playback stays. */
@RunWith(RobolectricTestRunner::class)
class KidsExpirySurfacesTest {

    @get:Rule(order = 0)
    val hostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private lateinit var harness: KidsSliceHarness
    private val latches = mutableListOf<CountDownLatch>()
    private val openAiCalls = CopyOnWriteArrayList<String>()

    private val gone = MediaItemMeta(tmdbId = 902, mediaType = "movie", title = "Gone")
    private val stays = MediaItemMeta(tmdbId = 901, mediaType = "movie", title = "Stays")
    private val recap = VoiceSessionState.ResolvedRecap("Film", listOf("a"))
    private val answer = VoiceSessionState.ResolvedMovieAnswer("Film", "why?", "Because.", "1:00")

    @Before fun setUp() {
        harness = KidsSliceHarness()
        harness.answers = { request ->
            if (request.url.host.contains("openai")) openAiCalls += request.url.encodedPath
            null
        }
    }

    @After fun tearDown() {
        latches.forEach { it.countDown() }
        harness.close()
    }

    private fun viewModel(kids: Boolean = true): HubViewModel = harness.viewModel().also {
        if (kids) it.turnKidsOnForSlice()
    }

    private fun HubViewModel.admit(vararg items: MediaItemMeta) =
        items.forEach { kidsRatings.store.put(it.mediaType, it.tmdbId, RatingEvidence("PG", emptyList())) }

    /** What the expiry timer runs once the evidence no longer admits [item]. */
    private fun HubViewModel.expire(item: MediaItemMeta) {
        kidsRatings.store.put(item.mediaType, item.tmdbId, RatingEvidence(null, emptyList()))
        dropUnadmitted()
    }

    /**
     * A later Back press. Turning Kids on in setup cancels any playback start, which opens the window in which Back
     * is swallowed as a double press; a new start closes it, so these tests need not wait it out.
     */
    private fun HubViewModel.pressBackLater(): Boolean {
        startSession.begin()
        return navigateBack()
    }

    @Suppress("UNCHECKED_CAST")
    private fun HubViewModel.showVoice(state: VoiceSessionState) {
        val field = VoiceSessionController::class.java.getDeclaredField("_state").apply { isAccessible = true }
        (field.get(voiceController) as MutableStateFlow<VoiceSessionState>).value = state
    }

    // Voice cards and messages

    @Test fun expiryClosesTitleCardsAndMessagesAndDropsAPendingRequest() {
        val vm = viewModel()
        listOf(recap, answer, VoiceSessionState.Clarifying("Film?", Long.MAX_VALUE), VoiceSessionState.Processing("film"))
            .forEach { shown ->
                vm.showVoice(shown)
                vm.expire(gone)
                assertEquals(VoiceSessionState.Idle, vm.voiceController.state.value)
            }
    }

    @Test fun anAdultKeepsTheCard() {
        val vm = viewModel(kids = false)
        vm.showVoice(recap)

        vm.expire(gone)

        assertEquals(recap, vm.voiceController.state.value)
        assertEquals(0, vm.kidsRatings.expiries.value)
    }

    // Detail

    @Test fun anOpenDetailIsLeftWithTheNeutralRefusal() {
        val vm = viewModel()
        vm.admit(gone)
        vm.navigateTo(HubRoute.Detail(gone))

        vm.expire(gone)

        assertEquals(HubRoute.Home, vm.currentRoute.value)
        assertNull(vm.detailState.value.meta)
        assertEquals(vm.str(R.string.viewer_title_unavailable), vm.toastMessage.value)
    }

    @Test fun anAdmittedDetailStays() {
        val vm = viewModel()
        vm.admit(stays, gone)
        vm.navigateTo(HubRoute.Detail(stays))

        vm.expire(gone)

        assertEquals(HubRoute.Detail(stays), vm.currentRoute.value)
        assertEquals(stays.tmdbId, vm.detailState.value.meta?.tmdbId)
    }

    @Test fun leavingOnePageShowsTheAdmittedPageUnderIt() {
        val vm = viewModel()
        vm.admit(stays, gone)
        vm.navigateTo(HubRoute.Detail(stays))
        vm.navigateTo(HubRoute.Detail(gone))

        vm.expire(gone)

        assertEquals(HubRoute.Detail(stays), vm.currentRoute.value)
        assertEquals(stays.tmdbId, vm.detailState.value.meta?.tmdbId)
    }

    @Test fun anExpiredDetailInHistoryDoesNotComeBack() {
        val vm = viewModel()
        vm.admit(gone)
        vm.navigateTo(HubRoute.Detail(gone))
        vm.navigateTo(HubRoute.Search)

        vm.expire(gone)

        assertEquals(HubRoute.Search, vm.currentRoute.value)
        assertTrue(vm.pressBackLater())
        assertEquals(HubRoute.Home, vm.currentRoute.value)
    }

    @Test fun aPendingDetailRecapDoesNotPublish() {
        val held = CountDownLatch(1).also { latches += it }
        harness.answers = { request ->
            if (request.url.host.contains("openai")) {
                openAiCalls += request.url.encodedPath
                held.await(10, TimeUnit.SECONDS)
            }
            null
        }
        val vm = viewModel()
        vm.keyStore.setOpenAiApiKey("test-key")
        vm.admit(gone)
        vm.navigateTo(HubRoute.Detail(gone))
        vm.requestRecap(gone.title, "movie")
        pumpKidsSlice { openAiCalls.isNotEmpty() }
        val pending = vm.recapJob!!

        vm.expire(gone)
        assertTrue(pending.isCancelled)

        held.countDown()
        pumpKidsSlice { pending.isCompleted }
        assertNull(vm.detailState.value.recapBullets)
        assertNull(vm.detailState.value.recapError)
        assertFalse(vm.detailState.value.isLoadingRecap)
    }

    // Kept playback

    @Test fun theRunningPlayerAndItsSubtitleStayAndTheDetailUnderItGoes() {
        val vm = viewModel()
        vm.admit(kidsSliceFilm)
        vm.navigateTo(HubRoute.Detail(kidsSliceFilm))
        val session = vm.playTwoSources()
        vm.activePlayerSrtPath = ForPlayback(session.playbackId, "/kept.srt")

        vm.expire(kidsSliceFilm)

        assertEquals(session, (vm.currentRoute.value as HubRoute.Player).session)
        assertEquals("/kept.srt", vm.activePlayerSrtPath?.value)
        assertTrue(vm.backStack.none { it is HubRoute.Detail })
        assertTrue(vm.pressBackLater())
        assertEquals(HubRoute.Home, vm.currentRoute.value)
    }

    private fun HubViewModel.ask(): VoiceSessionState.ResolvedMovieAnswer? = runBlocking {
        voiceDelegate.answerMovieQuestionSoFar(
            "why?", ActiveMovieContext(title = kidsSliceFilm.title, currentPositionSec = 60.0)
        )
    }

    @Test fun noAnswerCardNamesAKeptUnadmittedPlayback() {
        val vm = viewModel()
        vm.keyStore.setOpenAiApiKey("test-key")
        vm.keyStore.setPreferredSubtitleLang("off")
        val session = vm.playTwoSources()
        vm.expire(kidsSliceFilm)

        assertNull(vm.ask())
        assertTrue(openAiCalls.isEmpty())
        assertEquals(session, (vm.currentRoute.value as HubRoute.Player).session)
    }

    @Test fun anAdmittedPlaybackIsStillAskedAbout() {
        val vm = viewModel()
        vm.keyStore.setOpenAiApiKey("test-key")
        vm.keyStore.setPreferredSubtitleLang("off")
        vm.playTwoSources()

        runCatching { vm.ask() } // offline: only the request matters

        assertFalse(openAiCalls.isEmpty())
    }

    @Test fun aRefusedAnswerNamesNoTitle() {
        val intents = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = VoiceIntent.AskMovieSoFar(transcript)
        }
        val delegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) =
                emptyList<VoiceMediaCandidate>()

            override suspend fun findSimilar(
                referenceTitle: String,
                filters: com.glassplayer.tv.hub.voice.RecommendationFilters,
                curatedTitles: List<String>
            ) = emptyList<VoiceMediaCandidate>()

            override suspend fun discoverByProvider(
                providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind
            ) = emptyList<VoiceMediaCandidate>()
        }
        val controller = VoiceSessionController(intents, delegate)
        controller.refusal = { "Not available" }

        val state = runBlocking { controller.handleTranscript("why?", ActiveMovieContext(title = "Film")) }

        assertEquals("Not available", (state as VoiceSessionState.Clarifying).message)
    }

    /** A recap asked for by the playing title's name must not be admitted through a namesake. */
    private fun recapOfThePlayingName(expired: Boolean) {
        val vm = viewModel()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            val body = when {
                path.endsWith("/search/multi") ->
                    """{"results":[{"id":888,"media_type":"movie","title":"Film","genre_ids":[10751],""" +
                        """"release_date":"2010-01-01","poster_path":"/p.jpg","popularity":50,"vote_count":500}]}"""
                path.endsWith("/movie/888") ->
                    """{"id":888,"genres":[],"release_dates":{"results":[""" +
                        """{"iso_3166_1":"US","release_dates":[{"certification":"PG"}]}]}}"""
                else -> """{"results":[],"genres":[]}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val tmdb = TmdbClient(apiKeyProvider = { "test" }, baseUrl = "http://tmdb.invalid", httpClient = http)
        vm.javaClass.getDeclaredField("tmdbClient").apply { isAccessible = true }.set(vm, tmdb)
        vm.keyStore.setOpenAiApiKey("test-key")
        vm.playTwoSources()
        if (expired) vm.expire(kidsSliceFilm)

        val bullets = runCatching {
            runBlocking { vm.voiceDelegate.generateRecap(kidsSliceFilm.title, MediaKind.MOVIE, null, null) }
        }

        if (expired) {
            assertEquals(emptyList<String>(), bullets.getOrThrow())
            assertTrue(openAiCalls.isEmpty())
        } else {
            assertFalse(openAiCalls.isEmpty())
        }
    }

    @Test fun noRecapCardNamesAKeptUnadmittedPlayback() = recapOfThePlayingName(expired = true)

    @Test fun anAdmittedPlaybackStillGetsItsRecapAsked() = recapOfThePlayingName(expired = false)

    // Menus held by a screen

    @Test fun aScreensTitleMenuClosesWhenEvidenceExpires() {
        var expiries by mutableIntStateOf(0)
        var closed = 0
        compose.setContent {
            CompositionLocalProvider(LocalKidsExpiries provides expiries) { CloseOnKidsExpiry { closed++ } }
        }
        compose.waitForIdle()
        val atFirst = closed

        compose.runOnIdle { expiries = 1 }
        compose.waitForIdle()

        assertEquals(atFirst + 1, closed)
    }

    @Test fun expiryMovesTheSignalTheScreensWatch() {
        val vm = viewModel()

        vm.expire(gone)

        assertEquals(1, vm.kidsRatings.expiries.value)
    }
}
