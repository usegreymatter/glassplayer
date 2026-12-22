package com.glassplayer.tv.hub.ui

import com.glassplayer.tv.MediaRequest
import com.glassplayer.tv.hub.data.parseGenreBrowse
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.LocalVoiceCommand
import com.glassplayer.tv.hub.voice.LocalVoiceCommandParser
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThirdReviewFindingsTest {

    private fun source(name: String): String {
        val relative = "src/main/java/com/glassplayer/tv/hub/ui/$name"
        return listOf(File(relative), File("app/$relative")).first { it.exists() }.readText()
    }

    // ── R1. Next Episode never waits past its deadline ──────────────────────

    @Test
    fun aSpentBudgetDoesNotWaitForASubtitleAndCancelsIt() = runBlocking {
        var now = 0L
        val deadline = ResolveDeadline(timeoutMs = 15_000L, nanoTime = { now })
        now = 15_000L * 1_000_000L
        val pending = CompletableDeferred<String?>()
        assertNull(awaitWithinBudget(pending, deadline, maxWaitMs = 60_000L))
        assertTrue(pending.isCancelled)
    }

    @Test
    fun aSubtitleThatAlreadyArrivedIsKeptOnASpentBudget() = runBlocking {
        var now = 0L
        val deadline = ResolveDeadline(timeoutMs = 15_000L, nanoTime = { now })
        now = 15_000L * 1_000_000L
        assertEquals("sub", awaitWithinBudget(CompletableDeferred<String?>("sub"), deadline, maxWaitMs = 1_500L))
    }

    @Test
    fun theWaitIsCappedWithoutADeadline() = runBlocking {
        val pending = CompletableDeferred<String?>()
        assertNull(awaitWithinBudget(pending, null, maxWaitMs = 20L))
        assertTrue(pending.isCancelled)
    }

    @Test
    fun cloudAndPrefetchedBranchesKeepTheDeadline() {
        val playback = source("HubViewModelPlayback.kt")
        listOf("cloudFallback", "preResolved").forEach {
            assertTrue(it, Regex("""preResolvedStream = $it,\s+deadline = deadline""").containsMatchIn(playback))
        }
        assertTrue(playback.contains("awaitWithinBudget(it, budget, SUBTITLE_WAIT_MS)"))
    }

    // ── R2. A player control never becomes a title ──────────────────────────

    private val controls = listOf(
        "play it louder", "louder", "a bit quieter please", "volume up", "turn the volume down",
        "mute it", "pause it", "resume the movie", "skip the intro", "rewind a bit",
        "can you play that again faster", "turn on arabic subtitles"
    )

    @Test
    fun controlPhrasesAreHintedInThePlayerWithOrWithoutOpenAi() {
        listOf(true, false).forEach { hasKey ->
            controls.forEach {
                assertEquals(
                    it,
                    LocalVoiceCommand.UnsupportedInPlayer,
                    LocalVoiceCommandParser.parse(it, isInPlayer = true, hasOpenAiKey = hasKey)
                )
            }
        }
    }

    @Test
    fun withNothingPlayingAControlWordIsStillATitle() = runBlocking {
        assertEquals(
            LocalVoiceCommand.PlayTitle("Mute"),
            LocalVoiceCommandParser.parse("Play Mute", isInPlayer = false, hasOpenAiKey = false)
        )
        assertEquals(TranscriptRoute.SmartBrain, planTranscriptRoute("Play Mute", false, false, false, true, true))
        val state = controller(listOf(candidate("Mute"))) {}.handleTranscript("Play Mute", playerLive = false)
        assertEquals("Mute", (state as VoiceSessionState.ResolvedPlay).candidate.title)
    }

    @Test
    fun intensifiersDoNotTurnAControlIntoATitle() {
        listOf(
            "play it even louder", "play it a bit louder", "play it much quieter", "make it way louder",
            "play it a little more quieter", "turn the volume down a lot", "play it even more slower"
        ).forEach { phrase ->
            listOf(true, false).forEach { hasKey ->
                assertEquals(
                    phrase,
                    LocalVoiceCommand.UnsupportedInPlayer,
                    LocalVoiceCommandParser.parse(phrase, isInPlayer = true, hasOpenAiKey = hasKey)
                )
            }
        }
    }

    private fun answering(
        searched: MutableList<String> = mutableListOf(),
        parse: suspend (String) -> VoiceIntent
    ): VoiceSessionController {
        val intentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = parse(transcript)
        }
        val delegate = Proxy.newProxyInstance(
            VoiceHubDelegate::class.java.classLoader,
            arrayOf(VoiceHubDelegate::class.java)
        ) { _, method, args ->
            check(method.name == "searchTitles") { method.name }
            val query = args!![0] as String
            searched += query
            listOf(candidate(query))
        } as VoiceHubDelegate
        return VoiceSessionController(intentClient, delegate)
    }

    @Test
    fun aControlReturnedByTheIntentModelIsNeverLookedUpOverAPlayer() = runBlocking {
        val searched = mutableListOf<String>()
        val controller = answering(searched) { VoiceIntent.PlayTitle(query = "it even louder") }
        val state = controller.handleTranscript("crank it up", playerLive = true)
        assertEquals(VoiceSessionController.CONTROL_HINT, (state as VoiceSessionState.Clarifying).message)
        assertEquals(state, controller.state.value)
        assertTrue(searched.isEmpty())
    }

    @Test
    fun anOvertakenRequestNeverResetsTheNewerOne() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val controller = answering {
            if (it == "play Arrival") slow.await()
            VoiceIntent.PlayTitle(query = it.removePrefix("play "))
        }
        val a = async(start = CoroutineStart.UNDISPATCHED) { controller.handleTranscript("play Arrival") }
        val b = controller.handleTranscript("play Dune")
        slow.complete(Unit)
        val stale = a.await()
        assertEquals(VoiceSessionState.Superseded, stale)
        listOf(true, false).forEach { gone ->
            var handled = false
            deliverVoiceAnswer(stale, gone, controller) { handled = true }
            assertFalse(handled)
            assertEquals(b, controller.state.value)
        }
        // B's own answer is still dropped, and cleared, if its playback is gone
        deliverVoiceAnswer(b, true, controller) { throw AssertionError("handled") }
        assertEquals(VoiceSessionState.Idle, controller.state.value)
    }

    @Test
    fun replacingThePlayerCancelsEveryPendingVoiceJob() = runBlocking {
        val answer = CompletableDeferred<Unit>()
        var opened = 0
        val jobs = List(3) {
            launch(start = CoroutineStart.UNDISPATCHED) {
                answer.await()
                opened++
            }
        }
        var abandoned = 0
        cancelVoiceWork(jobs, VoiceSessionState.Processing("play Dune")) { abandoned++ }
        answer.complete(Unit)
        jobs.forEach { it.join() }
        assertEquals(0, opened)
        assertEquals(1, abandoned)
        cancelVoiceWork(listOf(null), VoiceSessionState.Listening()) { abandoned++ }
        cancelVoiceWork(listOf(null), VoiceSessionState.ResolvedRecap("Show", listOf("a"))) { abandoned++ }
        assertEquals(2, abandoned)
    }

    @Test
    fun titlesAndSceneJumpsAreNotControlPhrases() {
        listOf(
            "play Louder Than Bombs", "play Dune", "play Stop Making Sense", "play It Follows",
            "Guardians of the Galaxy Volume 2", "skip to the fight scene", "jump to the part where he wakes up",
            "play Up"
        ).forEach { assertFalse(it, LocalVoiceCommandParser.isPlayerControlPhrase(it)) }
        assertEquals(
            LocalVoiceCommand.PlayTitle("Louder Than Bombs"),
            LocalVoiceCommandParser.parse("play Louder Than Bombs", isInPlayer = true, hasOpenAiKey = false)
        )
    }

    private fun controller(results: List<VoiceMediaCandidate>, onParse: () -> Unit): VoiceSessionController {
        val intentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent {
                onParse()
                throw IOException("offline")
            }
        }
        val delegate = Proxy.newProxyInstance(
            VoiceHubDelegate::class.java.classLoader,
            arrayOf(VoiceHubDelegate::class.java)
        ) { _, method, _ ->
            check(method.name == "searchTitles") { method.name }
            results
        } as VoiceHubDelegate
        return VoiceSessionController(intentClient, delegate)
    }

    private fun candidate(title: String) = VoiceMediaCandidate(tmdbId = 1, title = title)

    @Test
    fun smartBrainNeverSeesAControlPhrase() = runBlocking {
        var parsed = 0
        val controller = controller(listOf(candidate("It Louder"))) { parsed++ }
        val state = controller.handleTranscript("play it louder", playerLive = true)
        assertTrue(state is VoiceSessionState.Clarifying)
        assertEquals(VoiceSessionController.CONTROL_HINT, (state as VoiceSessionState.Clarifying).message)
        assertEquals(0, parsed)
    }

    @Test
    fun aFailedIntentParseAutoPlaysOnlyTheTitleAskedFor() = runBlocking {
        val unrelated = controller(listOf(candidate("Louder Than Bombs"))) {}
            .handleTranscript("play the thing with the dog")
        assertTrue(unrelated is VoiceSessionState.Error)
        val asked = controller(listOf(candidate("Arrival"))) {}.handleTranscript("play Arrival")
        assertTrue(asked is VoiceSessionState.ResolvedPlay)
    }

    // ── R3. "recommend ..." is still a genre request ────────────────────────

    @Test
    fun recommendGenreRequestsGoToFilteredDiscovery() {
        listOf(
            "recommend horror movies from the 1990s",
            "recommend me some horror movies from the 90s",
            "can you suggest horror movies from the 1990s"
        ).forEach { query ->
            val browse = parseGenreBrowse(query)!!
            assertEquals(query, "Horror", browse.genreName)
            assertEquals(query, 1990, browse.minYear)
            assertEquals(query, 1999, browse.maxYear)
            assertFalse(query, usesSmartBrainFirst(query, smartBrain = true, hasTmdbKey = true))
            assertEquals(
                TranscriptRoute.Search(query, query),
                planTranscriptRoute(query, false, false, false, openAiUsable = true, hasTmdbKey = true)
            )
            // Over a player it is a search command, which opens Search only on results
            listOf(true to true, false to true, true to false).forEach { (live, inPlayer) ->
                assertEquals(
                    TranscriptRoute.Command(LocalVoiceCommand.SearchQuery(query)),
                    planTranscriptRoute(query, live, inPlayer, false, openAiUsable = true, hasTmdbKey = true)
                )
            }
        }
        assertNull(parseGenreBrowse("recommend movies like Interstellar"))
    }

    @Test
    fun anEmptyDiscoveryIsAnAnswerNotASmartBrainRequest() {
        val query = "horror movies from the 1890s"
        assertFalse(fallsBackToSmartBrain(query, noResults = true, smartBrain = true, wasDiscovery = true))
        assertTrue(fallsBackToSmartBrain("that heist one", noResults = true, smartBrain = true, wasDiscovery = false))
        assertFalse(fallsBackToSmartBrain("Dune", noResults = true, smartBrain = true, wasDiscovery = false))
    }

    // ── R4. A late voice answer cannot start over a new playback ────────────

    @Test
    fun aLookupMadeOverEpisodeAIsDroppedOnceEpisodeBPlays() = runBlocking {
        val playback = PlaybackGeneration()
        fun episode(url: String) = HubPlaybackSession(request = MediaRequest(url = url, title = "Show"))
        val a = playback.bind(null, episode("https://cdn.example/a.mkv"))
        var onScreen = a
        var opened = false
        var hinted = false
        openOnlyOnMatch(
            lookup = {
                onScreen = playback.bind(a, episode("https://cdn.example/b.mkv"))
                "Dune"
            },
            stillPlaying = { !playbackReplaced(a.playbackId, onScreen) },
            open = { opened = true },
            reject = { hinted = true }
        )
        assertFalse(opened)
        assertFalse(hinted)
        // Later details keep the playback; a request made outside the player is never stale
        assertFalse(playbackReplaced(onScreen.playbackId, onScreen.copy(episodeTitle = "Pilot")))
        assertTrue(playbackReplaced(a.playbackId, null))
        assertFalse(playbackReplaced(null, onScreen))
    }

    @Test
    fun aSupersededSearchRequestNeverStartsPlayback() = runBlocking {
        val answer = CompletableDeferred<Unit>()
        var played = 0
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            answer.await()
            played++
        }
        assertNull(supersede(pending))
        answer.complete(Unit)
        pending.join()
        assertTrue(pending.isCancelled)
        assertEquals(0, played)
        assertNull(supersede(null))
    }

    @Test
    fun aNewVoiceCaptureSupersedesThePendingSearch() {
        val voice = source("HubViewModelVoiceAndAi.kt")
        val start = voice.substringAfter("fun HubViewModel.startVoiceCapture(")
            .substringBefore("launchHeadlessSpeechFallback()")
        assertTrue(start.contains("supersedeSearchRequest()"))
        val retry = voice.substringAfter("fun HubViewModel.retryVoiceCapture()").substringBefore("startVoiceCapture(")
        assertTrue(retry.contains("supersedeSearchRequest()"))
        assertTrue(voice.contains("searchJob = supersede(searchJob)"))
    }

    @Test
    fun nextEpisodeAndReplacementCancelThePendingLookup() {
        val nextEpisode = source("HubViewModelPlayback.kt")
            .substringAfter("fun HubViewModel.playNextEpisode(")
            .substringBefore("val preResolvedDeferred")
        assertTrue(nextEpisode.contains("cancelPendingVoiceLookups()"))
        assertTrue(source("HubViewModel.kt").contains("if (previous != null) cancelPendingVoiceLookups()"))
        val voice = source("HubViewModelVoiceAndAi.kt")
        assertTrue(voice.contains("listOf(searchJob, voiceTranscriptJob)"))
        assertTrue(voice.contains("voiceAttempts.end(\"cancelled\")"))
        assertTrue(voice.contains("voiceTranscriptJob = scope.launch {"))
        assertEquals(2, Regex("""playbackReplaced\(boundTo, onScreenSession\(\)\)""").findAll(voice).count())
    }
}
