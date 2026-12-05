package com.glassplayer.tv

import com.glassplayer.tv.hub.data.RdTorrentFile
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HardeningEdgeCaseTest {

    @Test
    fun rdFileSelectionPrefersExactFileIdxOverOnePercentSizeCollision() {
        val files = listOf(
            RdTorrentFile(id = 1, path = "/Show.S01/Show.S01E01.2160p.mkv", bytes = 5_000_000_000L),
            RdTorrentFile(id = 2, path = "/Show.S01/Show.S01E02.2160p.mkv", bytes = 5_010_000_000L),
            RdTorrentFile(id = 3, path = "/Show.S01/Show.S01E03.2160p.mkv", bytes = 5_005_000_000L)
        )
        // Stremio fileIdx=1 (0-based) -> RD file id 2, even though file 1 is closer to targetSizeBytes
        val picked = RealDebridClient.matchTargetFileId(
            files = files,
            targetFilename = null,
            targetSizeBytes = 5_000_000_000L,
            stremioFileIdx = 1,
            season = 1,
            episode = 2
        )
        assertEquals(2, picked)
    }

    @Test
    fun rdFileSelectionFallsBackToSeasonEpisodeRegexInSeasonPack() {
        val files = listOf(
            RdTorrentFile(id = 1, path = "/Pack/Series.S02E01.2160p.HDR10+.mkv", bytes = 8_000_000_000L),
            RdTorrentFile(id = 2, path = "/Pack/Series.S02E05.2160p.HDR10+.mkv", bytes = 6_200_000_000L),
            RdTorrentFile(id = 3, path = "/Pack/Series.S02E06.2160p.HDR10+.mkv", bytes = 7_500_000_000L)
        )
        val picked = RealDebridClient.matchTargetFileId(
            files = files,
            targetFilename = "Series.Season.2.Complete.Pack",
            targetSizeBytes = null,
            stremioFileIdx = null,
            season = 2,
            episode = 5
        )
        assertEquals(2, picked)
    }

    @Test
    fun rdErrorParserHandlesBomAndLeadingWhitespaceForSingleIpError() {
        val raw = "\uFEFF  \n {\"error\":\"permission_denied\",\"error_code\":9}"
        val ex = RealDebridClient.parseRdError(403, raw)
        assertTrue(ex.isSingleIpError)
        assertEquals(9, ex.errorCode)
        assertTrue(ex.userMessage.contains("error_code: 9"))
    }

    @Test
    fun parseSrtHandlesHourlessWebVttAndNoBlankLineSeparators() {
        val vtt = """
            WEBVTT

            01:05.500 --> 01:08.000
            First line of dialogue
            2
            02:10.000 --> 02:12.250
            Second line without blank line
        """.trimIndent()

        val cues = SceneJumpResolver.parseSrt(vtt)
        assertEquals(2, cues.size)
        assertEquals(65.5, cues[0].startSec, 0.01)
        assertEquals("First line of dialogue", cues[0].text)
        assertEquals(130.0, cues[1].startSec, 0.01)
        assertEquals("Second line without blank line", cues[1].text)
    }

    @Test
    fun sceneJumpResolverFallsThroughWhenTier1AndTier2Throw() = runBlocking {
        val failingTier1And2 = object : SceneMatcherClient {
            override suspend fun matchSceneFromChapters(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                chapters: List<MediaChapter>
            ): List<SceneCandidate> = throw IOException("Tier 1 transient error")

            override suspend fun matchSceneFromTranscript(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                compactTranscript: String,
                durationSec: Double
            ): List<SceneCandidate> = throw IOException("Tier 2 transient error")

            override suspend fun estimateSceneFromStructure(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                durationSec: Double
            ): List<SceneCandidate> = listOf(
                SceneCandidate("Docking Scene", 3600.0, 0.85, SceneSource.ESTIMATE, "Act 2 climax")
            )
        }

        val resolver = SceneJumpResolver(matcherClient = failingTier1And2)
        val result = resolver.resolve(
            movieTitle = "Interstellar",
            year = 2014,
            tmdbId = 157336,
            sceneQuery = "docking scene",
            durationMs = 10_140_000L,
            chapters = listOf(MediaChapter(0, "Endurance Docking", 3500.0)),
            srtProvider = { "1\n00:01:00,000 --> 00:01:04,000\nHello\n" }
        )

        assertEquals(1, result.size)
        assertEquals(SceneSource.ESTIMATE, result.first().source)
        assertEquals(3595.0, result.first().timestampSec, 0.01) // 5s pre-roll applied
        assertTrue(result.first().confidence <= SceneJumpResolver.ESTIMATE_CONFIDENCE_CAP)
    }

    @Test
    fun voiceSessionControllerCatchesDelegateExceptionsAndDropsStaleReset() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val intentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent {
                if (transcript == "hang") {
                    gate.await()
                }
                return VoiceIntent.PlayTitle(query = transcript)
            }
        }
        val failingDelegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(
                query: String,
                mediaType: MediaKind,
                yearHint: Int?,
                animatedHint: Boolean?
            ): List<VoiceMediaCandidate> = throw IOException("TMDB unreachable")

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
        }

        val controller = VoiceSessionController(intentClient, failingDelegate)

        // 1. Delegate failure emits Error instead of throwing / sticking in Processing
        val errState = controller.handleTranscript("Interstellar")
        assertTrue(errState is VoiceSessionState.Error)
        assertTrue(controller.state.value is VoiceSessionState.Error)

        // 2. Reset while in-flight drops stale completion
        val inFlight = async { controller.handleTranscript("hang") }
        yield()
        controller.reset()
        gate.complete(Unit)
        inFlight.await()
        assertEquals(VoiceSessionState.Idle, controller.state.value)

        // 3. presentSceneCandidates surfaces ResolvedSceneJump directly
        controller.presentSceneCandidates(
            "docking",
            listOf(SceneCandidate("Docking", 4200.0, 0.9, SceneSource.CHAPTER))
        )
        assertTrue(controller.state.value is VoiceSessionState.ResolvedSceneJump)
    }

    @Test
    fun openAiErrorMapperSanitizesRawJsonAndRejectsShortWav() = runBlocking {
        assertEquals(
            "Invalid OpenAI API key: Incorrect API key",
            OpenAiVoiceClient.mapErrorMessage(401, """{"error":{"message":"Incorrect API key","type":"invalid_request_error"}}""")
        )
        assertEquals(
            "Invalid OpenAI API key. Check your key in Settings.",
            OpenAiVoiceClient.mapErrorMessage(401, "")
        )
        assertEquals(
            "OpenAI rate limit reached. Please try again in a moment.",
            OpenAiVoiceClient.mapErrorMessage(429, """{"error":{"message":"Rate limit"}}""")
        )
        val badReq = OpenAiVoiceClient.mapErrorMessage(400, """{"error":{"message":"Audio file is too short"}}""")
        assertEquals("Audio file is too short", badReq)
        assertFalse(badReq.contains("{"))

        val client = OpenAiVoiceClient(apiKeyProvider = { "sk-test" })
        var threw = false
        try {
            client.transcribeAudio(ByteArray(100))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Short WAV should be rejected before upload", threw)
    }
}
