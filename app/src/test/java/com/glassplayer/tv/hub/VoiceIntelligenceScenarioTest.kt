package com.glassplayer.tv.hub

import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.data.StreamScraperClient
import com.glassplayer.tv.hub.ui.isNaturalLanguageVoiceQuery
import com.glassplayer.tv.hub.ui.selectBestSceneCandidate
import com.glassplayer.tv.hub.ui.shouldAutoChooseBestStream
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.CuratedTitleQuery
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import com.glassplayer.tv.hub.voice.RecommendationFilters
import com.glassplayer.tv.hub.voice.SceneCandidate
import com.glassplayer.tv.hub.voice.SceneJumpResolver
import com.glassplayer.tv.hub.voice.SceneMatcherClient
import com.glassplayer.tv.hub.voice.SceneSource
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end "How Smart Is GlassPlayer?" 12-scenario voice & AI stress test.
 * Mimics real living-room mic requests across blockbusters, behind-the-scenes traps,
 * remakes, post-scene jumps, zero-spoiler questions, curated franchises, and drift alignment.
 */
class VoiceIntelligenceScenarioTest {

    private class ScriptedIntentClient(
        private val responder: (String, List<ConversationTurn>, ActiveMovieContext?, List<VoiceMediaCandidate>) -> VoiceIntent
    ) : VoiceIntentClient {
        override suspend fun parseIntent(
            transcript: String,
            conversationHistory: List<ConversationTurn>,
            activeMovieContext: ActiveMovieContext?,
            candidates: List<VoiceMediaCandidate>
        ): VoiceIntent = responder(transcript, conversationHistory, activeMovieContext, candidates)
    }

    private class FakeDelegate(
        private val searchResponder: (String) -> List<VoiceMediaCandidate> = { emptyList() },
        private val sceneResponder: (String, ActiveMovieContext) -> List<SceneCandidate> = { _, _ -> emptyList() },
        private val askSoFarResponder: (String, ActiveMovieContext?) -> VoiceSessionState.ResolvedMovieAnswer? = { _, _ -> null },
        private val onWhatDidTheySay: () -> Boolean = { true }
    ) : VoiceHubDelegate {
        var whatDidTheySayCalled = false

        override suspend fun searchTitles(
            query: String,
            mediaType: MediaKind,
            yearHint: Int?,
            animatedHint: Boolean?
        ): List<VoiceMediaCandidate> = searchResponder(query)

        override suspend fun findSimilar(
            referenceTitle: String,
            filters: RecommendationFilters,
            curatedTitles: List<String>
        ): List<VoiceMediaCandidate> = searchResponder(referenceTitle)

        override suspend fun discoverByProvider(
            providerName: String,
            genre: String?,
            maxRuntimeMin: Int?,
            minYear: Int?,
            mediaType: MediaKind
        ): List<VoiceMediaCandidate> = emptyList()

        override suspend fun resolveCuratedList(
            heading: String,
            titles: List<CuratedTitleQuery>,
            onlyInCloud: Boolean
        ): List<MediaItemMeta> = titles.mapIndexed { idx, t ->
            MediaItemMeta(tmdbId = 1000 + idx, mediaType = "movie", title = t.title, year = t.year ?: (2001 + idx))
        }

        override suspend fun resolveSceneInActiveMovie(
            sceneQuery: String,
            activeMovie: ActiveMovieContext
        ): List<SceneCandidate> = sceneResponder(sceneQuery, activeMovie)

        override suspend fun answerMovieQuestionSoFar(
            question: String,
            activeMovie: ActiveMovieContext?
        ): VoiceSessionState.ResolvedMovieAnswer? = askSoFarResponder(question, activeMovie)

        override suspend fun triggerWhatDidTheySay(): Boolean {
            whatDidTheySayCalled = true
            return onWhatDidTheySay()
        }
    }

    @Test
    fun scenario01_lotrReturnOfTheKingRightAfterGandalfHitsDenethor_autoPlaysAndJumpsPostMoment() = runBlocking {
        val lotrCandidates = listOf(
            VoiceMediaCandidate(tmdbId = 122, title = "The Lord of the Rings: The Return of the King", year = 2003, mediaType = MediaKind.MOVIE, popularity = 140.0, voteCount = 24_000),
            VoiceMediaCandidate(tmdbId = 1362, title = "The Return of the King", year = 1980, mediaType = MediaKind.MOVIE, isAnimated = true, popularity = 18.0, voteCount = 240),
            VoiceMediaCandidate(tmdbId = 9001, title = "Making of The Lord of the Rings: The Return of the King", year = 2003, mediaType = MediaKind.MOVIE, popularity = 95.0, voteCount = 12)
        )
        val controller = VoiceSessionController(
            intentClient = ScriptedIntentClient { _, _, _, _ ->
                VoiceIntent.PlayTitle(
                    query = "Lord of the Rings: The Return of the King",
                    sceneQuery = "right after Gandalf hits Lord Denethor"
                )
            },
            delegate = FakeDelegate(searchResponder = { lotrCandidates })
        )

        val state = controller.handleTranscript("Play Lord of the Rings: The Return of the King right after Gandalf hits Lord Denethor")
        assertTrue("Expected instant AutoPlay without disambiguation, got $state", state is VoiceSessionState.ResolvedPlay)
        val resolved = state as VoiceSessionState.ResolvedPlay
        assertEquals(122, resolved.candidate.tmdbId)
        assertEquals("right after Gandalf hits Lord Denethor", resolved.sceneQuery)
        assertTrue(shouldAutoChooseBestStream(alwaysChooseSource = true, forceInstant = false, pendingSceneQuery = resolved.sceneQuery))

        // Verify SceneJumpResolver prefers Tier 2 (SRT) over coarse chapter for "right after" and skips -5s pre-roll
        val fakeSrt = """
            1
            02:18:10,000 --> 02:18:14,000
            Authority is not given to you to deny the return of the King, Steward!

            2
            02:18:18,000 --> 02:18:22,000
            The rule of Gondor is mine! And no other's!

            3
            04:20:00,000 --> 04:20:05,000
            Well, I'm back.
        """.trimIndent()
        var subtitleMatcherCalled = false
        val resolver = SceneJumpResolver(
            matcherClient = object : SceneMatcherClient {
                override suspend fun matchSceneFromChapters(
                    movieTitle: String, year: Int?, sceneQuery: String, chapters: List<MediaChapter>
                ): List<SceneCandidate> = listOf(SceneCandidate("The Pyre of Denethor", 7800.0, 0.90, SceneSource.CHAPTER))

                override suspend fun matchSceneFromTranscript(
                    movieTitle: String, year: Int?, sceneQuery: String, compactTranscript: String, durationSec: Double
                ): List<SceneCandidate> {
                    subtitleMatcherCalled = true
                    return listOf(SceneCandidate("After Gandalf strikes Denethor", 8305.0, 0.94, SceneSource.SUBTITLE))
                }

                override suspend fun estimateSceneFromStructure(
                    movieTitle: String, year: Int?, sceneQuery: String, durationSec: Double
                ): List<SceneCandidate> = emptyList()
            }
        )
        val hits = resolver.resolve(
            movieTitle = "The Lord of the Rings: The Return of the King",
            year = 2003,
            tmdbId = 122,
            sceneQuery = "right after Gandalf hits Lord Denethor",
            durationMs = 15_797_000L,
            chapters = listOf(MediaChapter(0, "The Pyre of Denethor", 7800.0)),
            srtProvider = { fakeSrt }
        )
        assertTrue("Expected Tier 2 SRT transcript to run first for 'right after' query", subtitleMatcherCalled)
        val best = selectBestSceneCandidate(hits)
        assertNotNull(best)
        assertEquals(SceneSource.SUBTITLE, best!!.source)
        assertEquals(8305.0, best.timestampSec, 0.01)
    }

    @Test
    fun scenario02_twoTowersGoPastHelmsDeep_detectedAsNaturalLanguageAndAfterQuery() {
        val q = "Play Lord of the Rings: The Two Towers and go past the Battle of Helm's Deep"
        assertTrue(isNaturalLanguageVoiceQuery(q))
        assertTrue(SceneJumpResolver.isAfterSceneQuery("go past the Battle of Helm's Deep"))
    }

    @Test
    fun scenario03_realRemakeMoana2016Vs2026_disambiguatesThenPreservesSceneQuery() = runBlocking {
        val moanaCandidates = listOf(
            VoiceMediaCandidate(tmdbId = 277834, title = "Moana", year = 2016, mediaType = MediaKind.MOVIE, isAnimated = true, popularity = 90.0, voteCount = 12_000),
            VoiceMediaCandidate(tmdbId = 1100099, title = "Moana", year = 2026, mediaType = MediaKind.MOVIE, isAnimated = false, popularity = 75.0, voteCount = 45)
        )
        var turn = 0
        val controller = VoiceSessionController(
            intentClient = ScriptedIntentClient { _, _, _, _ ->
                turn++
                if (turn == 1) {
                    VoiceIntent.PlayTitle(query = "Moana", sceneQuery = "You're Welcome song")
                } else {
                    VoiceIntent.DisambiguateChoice(refinement = "the animated one")
                }
            },
            delegate = FakeDelegate(searchResponder = { moanaCandidates })
        )

        val first = controller.handleTranscript("Play Moana at the You're Welcome song")
        assertTrue("Real remake collision should disambiguate, got $first", first is VoiceSessionState.Disambiguating)

        val second = controller.handleTranscript("the animated one")
        assertTrue("Refinement should resolve immediately, got $second", second is VoiceSessionState.ResolvedPlay)
        val resolved = second as VoiceSessionState.ResolvedPlay
        assertEquals(277834, resolved.candidate.tmdbId)
        assertEquals("You're Welcome song", resolved.sceneQuery)
    }

    @Test
    fun scenario04_explicitMakingOfRequest_doesNotFilterOutDocumentary() {
        val candidates = listOf(
            VoiceMediaCandidate(tmdbId = 122, title = "The Lord of the Rings: The Return of the King", year = 2003, mediaType = MediaKind.MOVIE, popularity = 140.0, voteCount = 24_000),
            VoiceMediaCandidate(tmdbId = 9001, title = "Making of The Lord of the Rings", year = 2003, mediaType = MediaKind.MOVIE, popularity = 40.0, voteCount = 30)
        )
        val decision = VoiceSessionController.evaluateAmbiguityGate(
            query = "Making of The Lord of the Rings",
            candidates = candidates
        )
        assertTrue(decision is VoiceSessionController.GateDecision.AutoPlay)
        assertEquals(9001, (decision as VoiceSessionController.GateDecision.AutoPlay).winner.tmdbId)
    }

    @Test
    fun scenario05_multiFranchiseCuratedList_resolvesAllSixMiddleEarthFilms() = runBlocking {
        val titles = listOf(
            CuratedTitleQuery("The Hobbit: An Unexpected Journey", 2012),
            CuratedTitleQuery("The Hobbit: The Desolation of Smaug", 2013),
            CuratedTitleQuery("The Hobbit: The Battle of the Five Armies", 2014),
            CuratedTitleQuery("The Lord of the Rings: The Fellowship of the Ring", 2001),
            CuratedTitleQuery("The Lord of the Rings: The Two Towers", 2002),
            CuratedTitleQuery("The Lord of the Rings: The Return of the King", 2003)
        )
        val controller = VoiceSessionController(
            intentClient = ScriptedIntentClient { _, _, _, _ ->
                VoiceIntent.CuratedList(heading = "Middle-earth Saga", titles = titles)
            },
            delegate = FakeDelegate()
        )
        val state = controller.handleTranscript("Show me the Hobbit movies along with Lord of the Rings")
        assertTrue("Expected ResolvedCuratedList, got $state", state is VoiceSessionState.ResolvedCuratedList)
        assertEquals(6, (state as VoiceSessionState.ResolvedCuratedList).items.size)
    }

    @Test
    fun scenario06_midMovieZeroSpoilerQuestion_passesExactTimestampContext() = runBlocking {
        var receivedPos: Double? = null
        val controller = VoiceSessionController(
            intentClient = ScriptedIntentClient { _, _, _, _ ->
                VoiceIntent.AskMovieSoFar(question = "Who is that guy talking to Aragorn?")
            },
            delegate = FakeDelegate(
                askSoFarResponder = { q, ctx ->
                    receivedPos = ctx?.currentPositionSec
                    VoiceSessionState.ResolvedMovieAnswer(
                        title = ctx?.title.orEmpty(),
                        question = q,
                        answer = "That is King Théoden of Rohan.",
                        cutoffLabel = "42:00"
                    )
                }
            )
        )
        val ctx = ActiveMovieContext(
            title = "The Lord of the Rings: The Return of the King",
            year = 2003,
            tmdbId = 122,
            durationSec = 15797.0,
            currentPositionSec = 2520.0
        )
        val state = controller.handleTranscript("Who is that guy talking to Aragorn right now?", activeMovieContext = ctx)
        assertTrue(state is VoiceSessionState.ResolvedMovieAnswer)
        assertEquals(2520.0, receivedPos!!, 0.01)
    }

    @Test
    fun scenario07_whatDidTheyJustSay_triggersInstantRewindWithSubs() = runBlocking {
        val delegate = FakeDelegate()
        val controller = VoiceSessionController(
            intentClient = ScriptedIntentClient { _, _, _, _ -> VoiceIntent.WhatDidTheySay },
            delegate = delegate
        )
        val state = controller.handleTranscript("What did they just say?")
        assertTrue(delegate.whatDidTheySayCalled)
        assertEquals(VoiceSessionState.Idle, state)
    }

    @Test
    fun scenario08_breakingBadEpisode_picksNative4KOverSampleAndUpscale() {
        val streams = listOf(
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ | BluRay",
                title = "📦 3 GB • ✨ Upscaled",
                filename = "Breaking.Bad.S05E14.2160p.(Upscale).BluRay.mkv",
                infoHash = "",
                directUrl = "https://ex/upscale"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ | WEB-DL",
                title = "📦 41 GB",
                filename = "breaking.bad.s05e14.2160p.web.h265.sample.mkv",
                infoHash = "",
                directUrl = "https://ex/sample"
            ),
            StreamScraperClient.parseStreamMetadata(
                name = "4K ⚡ | WEB-DL",
                title = "📦 8 GB • ✨ HDR10\n🔊 DD+ Atmos",
                filename = "Breaking.Bad.S05E14.Ozymandias.2160p.WEB-DL.HDR10.H265.mkv",
                infoHash = "",
                directUrl = "https://ex/clean"
            )
        )
        val ranked = StreamRanker.rank(streams, tvSupportsDolbyVision = false, hideCamStreams = true)
        assertEquals("https://ex/clean", ranked.first().stream.directUrl)
        assertEquals("https://ex/sample", ranked.last().stream.directUrl)
    }

    @Test
    fun scenario09_emptyOrBlankMicInput_gracefullyClarifiesWithoutCrashing() = runBlocking {
        val controller = VoiceSessionController(
            intentClient = ScriptedIntentClient { _, _, _, _ -> error("Should not call OpenAI on blank transcript") },
            delegate = FakeDelegate()
        )
        val state = controller.handleTranscript("   ")
        assertTrue(state is VoiceSessionState.Clarifying)
    }

    @Test
    fun scenario10_extendedEditionDriftAlignment_scalesTheatricalSubtitleTimestampSafely() {
        val aligned = SceneJumpResolver.alignRuntimeDrift(
            timestampSec = 6000.0,
            subtitleMaxSec = 12000.0,
            actualDurationSec = 15797.0,
            confidence = 0.92
        )
        assertTrue(aligned.wasScaled)
        assertTrue("Scaled timestamp should move proportionally (~7898s)", aligned.timestampSec in 7800.0..8000.0)
        assertTrue("Confidence should be capped <= 0.70 on drift", aligned.confidence <= 0.70)
    }

    @Test
    fun scenario11_ordinalDisambiguationChoice_selectsSecondRemakeCleanly() = runBlocking {
        val duneCandidates = listOf(
            VoiceMediaCandidate(tmdbId = 438631, title = "Dune", year = 2021, mediaType = MediaKind.MOVIE, popularity = 130.0, voteCount = 12_000),
            VoiceMediaCandidate(tmdbId = 841, title = "Dune", year = 1984, mediaType = MediaKind.MOVIE, popularity = 45.0, voteCount = 3_000)
        )
        var turn = 0
        val controller = VoiceSessionController(
            intentClient = ScriptedIntentClient { _, _, _, _ ->
                turn++
                if (turn == 1) VoiceIntent.PlayTitle(query = "Dune")
                else VoiceIntent.DisambiguateChoice(refinement = "the second one")
            },
            delegate = FakeDelegate(searchResponder = { duneCandidates })
        )
        val first = controller.handleTranscript("Play Dune")
        assertTrue(first is VoiceSessionState.Disambiguating)
        val second = controller.handleTranscript("the second one")
        assertTrue(second is VoiceSessionState.ResolvedPlay)
        assertEquals(841, (second as VoiceSessionState.ResolvedPlay).candidate.tmdbId)
    }

    @Test
    fun scenario12_leadingTheOmittedOnExactTitle_doesNotTriggerDisambiguation() {
        val candidates = listOf(
            VoiceMediaCandidate(tmdbId = 238, title = "The Godfather", year = 1972, mediaType = MediaKind.MOVIE, popularity = 120.0, voteCount = 19_000),
            VoiceMediaCandidate(tmdbId = 240, title = "The Godfather Part II", year = 1974, mediaType = MediaKind.MOVIE, popularity = 95.0, voteCount = 12_000)
        )
        val decision = VoiceSessionController.evaluateAmbiguityGate(
            query = "Godfather",
            candidates = candidates
        )
        assertTrue("Saying 'Godfather' should auto-play 'The Godfather' (1972), got $decision", decision is VoiceSessionController.GateDecision.AutoPlay)
        assertEquals(238, (decision as VoiceSessionController.GateDecision.AutoPlay).winner.tmdbId)
    }

    @Test
    fun scenario13_franchiseColonSubtitleOnly_returnOfTheKingAutoPlays2003Blockbuster() {
        val candidates = listOf(
            VoiceMediaCandidate(tmdbId = 1362, title = "The Return of the King", year = 1980, mediaType = MediaKind.MOVIE, isAnimated = true, popularity = 18.0, voteCount = 240),
            VoiceMediaCandidate(tmdbId = 122, title = "The Lord of the Rings: The Return of the King", year = 2003, mediaType = MediaKind.MOVIE, popularity = 140.0, voteCount = 24_000),
            VoiceMediaCandidate(tmdbId = 9001, title = "Making of The Lord of the Rings: The Return of the King", year = 2003, mediaType = MediaKind.MOVIE, popularity = 95.0, voteCount = 12)
        )
        val decision = VoiceSessionController.evaluateAmbiguityGate(
            query = "Return of the King",
            candidates = candidates
        )
        assertTrue(
            "Saying 'Return of the King' should auto-play LOTR 2003 over 1980 special, got $decision",
            decision is VoiceSessionController.GateDecision.AutoPlay
        )
        assertEquals(122, (decision as VoiceSessionController.GateDecision.AutoPlay).winner.tmdbId)
    }

    @Test
    fun scenario14_beforeSceneQuery_applies25SecondLeadIn() = runBlocking {
        assertTrue(SceneJumpResolver.isBeforeSceneQuery("right before the docking scene"))
        assertTrue(SceneJumpResolver.isBeforeSceneQuery("leading up to the final battle"))

        val fakeSrt = """
            1
            01:45:00,000 --> 01:45:04,000
            It's not possible. No, it's necessary.

            2
            02:48:00,000 --> 02:48:04,000
            End line.
        """.trimIndent()
        val resolver = SceneJumpResolver(
            matcherClient = object : SceneMatcherClient {
                override suspend fun matchSceneFromChapters(
                    movieTitle: String, year: Int?, sceneQuery: String, chapters: List<MediaChapter>
                ): List<SceneCandidate> = emptyList()

                override suspend fun matchSceneFromTranscript(
                    movieTitle: String, year: Int?, sceneQuery: String, compactTranscript: String, durationSec: Double
                ): List<SceneCandidate> = listOf(
                    SceneCandidate("Docking scene", 6300.0, 0.95, SceneSource.SUBTITLE)
                )

                override suspend fun estimateSceneFromStructure(
                    movieTitle: String, year: Int?, sceneQuery: String, durationSec: Double
                ): List<SceneCandidate> = emptyList()
            }
        )
        val hits = resolver.resolve(
            movieTitle = "Interstellar",
            year = 2014,
            tmdbId = 157336,
            sceneQuery = "right before the docking scene",
            durationMs = 10_140_000L,
            srtProvider = { fakeSrt }
        )
        assertEquals(1, hits.size)
        assertEquals(6275.0, hits.first().timestampSec, 0.01)
    }

    @Test
    fun scenario15_directTimeQueries_resolveDeterministicallyInZeroMs() = runBlocking {
        val durationSec = 7200.0

        val start = SceneJumpResolver.resolveDirectTimeQuery("from the beginning", durationSec)
        assertNotNull(start)
        assertEquals(0.0, start!!.timestampSec, 0.01)
        assertEquals(1.0, start.confidence, 0.001)
        assertEquals(SceneSource.CHAPTER, start.source)
        assertEquals("Start of movie", start.label)

        val halfway = SceneJumpResolver.resolveDirectTimeQuery("halfway through", durationSec)
        assertNotNull(halfway)
        assertEquals(3600.0, halfway!!.timestampSec, 0.01)

        val explicitHoursMins = SceneJumpResolver.resolveDirectTimeQuery("1 hour 20 minutes in", durationSec)
        assertNotNull(explicitHoursMins)
        assertEquals(4800.0, explicitHoursMins!!.timestampSec, 0.01)

        val beforeEnd = SceneJumpResolver.resolveDirectTimeQuery("10 minutes before the end", durationSec)
        assertNotNull(beforeEnd)
        assertEquals(6600.0, beforeEnd!!.timestampSec, 0.01)

        val colonTime = SceneJumpResolver.resolveDirectTimeQuery("to 1:15:00", durationSec)
        assertNotNull(colonTime)
        assertEquals(4500.0, colonTime!!.timestampSec, 0.01)

        // Verify resolve() short-circuits before calling OpenAI matcher
        val resolver = SceneJumpResolver(
            matcherClient = object : SceneMatcherClient {
                override suspend fun matchSceneFromChapters(
                    movieTitle: String, year: Int?, sceneQuery: String, chapters: List<MediaChapter>
                ): List<SceneCandidate> = error("Should not call matcher for direct time query")

                override suspend fun matchSceneFromTranscript(
                    movieTitle: String, year: Int?, sceneQuery: String, compactTranscript: String, durationSec: Double
                ): List<SceneCandidate> = error("Should not call matcher for direct time query")

                override suspend fun estimateSceneFromStructure(
                    movieTitle: String, year: Int?, sceneQuery: String, durationSec: Double
                ): List<SceneCandidate> = error("Should not call matcher for direct time query")
            }
        )
        val directHits = resolver.resolve(
            movieTitle = "Interstellar",
            year = 2014,
            tmdbId = 157336,
            sceneQuery = "1 hour 20 minutes in",
            durationMs = 7_200_000L
        )
        assertEquals(1, directHits.size)
        assertEquals(4800.0, directHits.first().timestampSec, 0.01)
    }
}
