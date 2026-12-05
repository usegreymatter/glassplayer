package com.glassplayer.tv

import com.glassplayer.tv.hub.data.MediaItemMeta
import com.glassplayer.tv.hub.data.RdTorrent
import com.glassplayer.tv.hub.data.matchMediaItemsInCloud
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
import com.glassplayer.tv.hub.voice.VoiceAudioCapture
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VoiceSceneTest {

    // -------------------------------------------------------------------------
    // 1. WAV Header Encoding & PCM Helpers
    // -------------------------------------------------------------------------

    @Test
    fun encodesValid16kHzMono16BitWavHeaderAndPayload() {
        val samples = shortArrayOf(0, 1000, -1000, 32767, -32768)
        val pcm = VoiceAudioCapture.shortsToLittleEndianBytes(samples)
        val wav = VoiceAudioCapture.encodeWav(pcm)

        assertEquals(44 + pcm.size, wav.size)

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        fun readAscii(len: Int): String {
            val bytes = ByteArray(len)
            buf.get(bytes)
            return String(bytes, StandardCharsets.US_ASCII)
        }

        assertEquals("RIFF", readAscii(4))
        assertEquals(36 + pcm.size, buf.int) // ChunkSize
        assertEquals("WAVE", readAscii(4))
        assertEquals("fmt ", readAscii(4))
        assertEquals(16, buf.int) // Subchunk1Size (PCM)
        assertEquals(1.toShort(), buf.short) // AudioFormat = PCM
        assertEquals(1.toShort(), buf.short) // NumChannels = 1 (mono)
        assertEquals(16_000, buf.int) // SampleRate
        assertEquals(32_000, buf.int) // ByteRate = 16000 * 1 * 2
        assertEquals(2.toShort(), buf.short) // BlockAlign = 1 * 2
        assertEquals(16.toShort(), buf.short) // BitsPerSample
        assertEquals("data", readAscii(4))
        assertEquals(pcm.size, buf.int) // Subchunk2Size

        // Verify PCM little-endian samples round-trip cleanly
        for (expected in samples) {
            assertEquals(expected, buf.short)
        }
    }

    @Test
    fun detectsZeroFramesAndComputesRmsAccurately() {
        val silence = ShortArray(320)
        assertTrue(VoiceAudioCapture.isAllZero(silence))
        assertEquals(0.0, VoiceAudioCapture.computeRms(silence), 0.001)

        val tone = ShortArray(320) { if (it % 2 == 0) 1000 else -1000 }
        assertFalse(VoiceAudioCapture.isAllZero(tone))
        assertEquals(1000.0, VoiceAudioCapture.computeRms(tone), 0.001)
    }

    // -------------------------------------------------------------------------
    // 2. SRT 30-Second Block Compression, Caching & Runtime-Drift Alignment
    // -------------------------------------------------------------------------

    @Test
    fun parsesAndCompressesSrtInto30SecondBlocks() {
        val srt = """
            1
            00:00:02,500 --> 00:00:05,000
            <i>Murph!</i> Don't let me leave!

            2
            00:00:18,000 --> 00:00:22,000
            {\an8}Stay!

            3
            00:00:31,200 --> 00:00:35,000
            It's not possible.

            4
            00:00:36,000 --> 00:00:39,500
            No, it's necessary.

            5
            01:02:05.000 --> 01:02:10.000
            Initiating spin!
        """.trimIndent()

        val cues = SceneJumpResolver.parseSrt(srt)
        assertEquals(5, cues.size)
        assertEquals("Murph! Don't let me leave!", cues[0].text)
        assertEquals("Stay!", cues[1].text)
        assertEquals(3725.0, cues[4].startSec, 0.01)

        val compressed = SceneJumpResolver.compressSrtToBlocks(cues, blockSizeSec = 30)
        assertEquals(3, compressed.blockCount)
        assertEquals(3730.0, compressed.subtitleMaxSec, 0.01)

        val lines = compressed.text.lines()
        assertEquals(3, lines.size)
        assertEquals("[00:00] Murph! Don't let me leave! Stay!", lines[0])
        assertEquals("[00:30] It's not possible. No, it's necessary.", lines[1])
        assertEquals("[1:02:00] Initiating spin!", lines[2])
    }

    @Test
    fun runtimeDriftAlignmentScalesAndCapsConfidenceAbove3PercentDrift() {
        // 2% drift (<= 3%): keep timestamp unscaled & confidence intact
        val smallDrift = SceneJumpResolver.alignRuntimeDrift(
            timestampSec = 3000.0,
            subtitleMaxSec = 5880.0,
            actualDurationSec = 6000.0,
            confidence = 0.92
        )
        assertFalse(smallDrift.wasScaled)
        assertEquals(3000.0, smallDrift.timestampSec, 0.001)
        assertEquals(0.92, smallDrift.confidence, 0.001)

        // 10% drift (> 3%): scale proportionally & cap confidence at 0.70
        val largeDrift = SceneJumpResolver.alignRuntimeDrift(
            timestampSec = 2700.0,
            subtitleMaxSec = 5400.0,
            actualDurationSec = 6000.0,
            confidence = 0.95
        )
        assertTrue(largeDrift.wasScaled)
        assertEquals(3000.0, largeDrift.timestampSec, 0.01)
        assertEquals(0.70, largeDrift.confidence, 0.001)
    }

    // -------------------------------------------------------------------------
    // 3. 5-Second Pre-Roll Clamping & 3-Tier SceneJumpResolver
    // -------------------------------------------------------------------------

    @Test
    fun preRollClampsAtZeroAndDuration() {
        assertEquals(115.0, SceneJumpResolver.applyPreRoll(120.0, 5000.0), 0.001)
        assertEquals(0.0, SceneJumpResolver.applyPreRoll(3.0, 5000.0), 0.001)
        assertEquals(0.0, SceneJumpResolver.applyPreRoll(0.0, 5000.0), 0.001)
        assertEquals(0.0, SceneJumpResolver.applyPreRoll(-2.0, 5000.0), 0.001)
        assertEquals(5000.0, SceneJumpResolver.applyPreRoll(5020.0, 5000.0), 0.001)
    }

    @Test
    fun sceneJumpResolverUsesTier1NamedChaptersAndAppliesPreRoll() = runBlocking {
        val fakeMatcher = object : SceneMatcherClient {
            override suspend fun matchSceneFromChapters(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                chapters: List<MediaChapter>
            ): List<SceneCandidate> = listOf(
                SceneCandidate("The Council of Elrond", 5220.0, 0.94, SceneSource.CHAPTER)
            )

            override suspend fun matchSceneFromTranscript(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                compactTranscript: String,
                durationSec: Double
            ): List<SceneCandidate> = error("Should not reach Tier 2 when Tier 1 matches")

            override suspend fun estimateSceneFromStructure(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                durationSec: Double
            ): List<SceneCandidate> = error("Should not reach Tier 3 when Tier 1 matches")
        }

        val resolver = SceneJumpResolver(fakeMatcher)
        val chapters = listOf(
            MediaChapter(0, "Prologue", 0.0),
            MediaChapter(1, "The Council of Elrond", 5220.0)
        )
        val results = resolver.resolve(
            movieTitle = "The Fellowship of the Ring",
            year = 2001,
            tmdbId = 120,
            sceneQuery = "Council of Elrond",
            durationMs = 10_680_000L,
            chapters = chapters
        )

        assertEquals(1, results.size)
        assertEquals(SceneSource.CHAPTER, results[0].source)
        assertEquals(5215.0, results[0].timestampSec, 0.01) // 5220 - 5s pre-roll
        assertEquals(0.94, results[0].confidence, 0.001)
    }

    @Test
    fun sceneJumpResolverSkipsGenericChaptersUsesTier2CacheAndDriftAlignment() = runBlocking {
        val tempDir: File = Files.createTempDirectory("glassplayer_scene_cache").toFile()
        try {
            var srtFetchCount = 0
            val fakeMatcher = object : SceneMatcherClient {
                override suspend fun matchSceneFromChapters(
                    movieTitle: String,
                    year: Int?,
                    sceneQuery: String,
                    chapters: List<MediaChapter>
                ): List<SceneCandidate> = error("Generic chapters should be filtered out before Tier 1")

                override suspend fun matchSceneFromTranscript(
                    movieTitle: String,
                    year: Int?,
                    sceneQuery: String,
                    compactTranscript: String,
                    durationSec: Double
                ): List<SceneCandidate> {
                    assertTrue(compactTranscript.contains("Initiating spin"))
                    return listOf(
                        SceneCandidate("Docking Scene", 2700.0, 0.91, SceneSource.SUBTITLE)
                    )
                }

                override suspend fun estimateSceneFromStructure(
                    movieTitle: String,
                    year: Int?,
                    sceneQuery: String,
                    durationSec: Double
                ): List<SceneCandidate> = emptyList()
            }

            val srt = """
                1
                00:45:00,000 --> 00:45:04,000
                Initiating spin!

                2
                01:29:55,000 --> 01:30:00,000
                End credits.
            """.trimIndent()

            val resolver = SceneJumpResolver(fakeMatcher, cacheDir = tempDir)
            val genericChapters = listOf(
                MediaChapter(0, "Chapter 1", 0.0),
                MediaChapter(1, "Chapter 02", 600.0)
            )

            // First call: parses SRT, writes cache, aligns 10% drift (5400s -> 6000s => 2700 -> 3000s), minus 5s pre-roll => 2995s
            val first = resolver.resolve(
                movieTitle = "Interstellar",
                year = 2014,
                tmdbId = 157336,
                sceneQuery = "docking scene",
                durationMs = 6_000_000L,
                chapters = genericChapters,
                srtProvider = {
                    srtFetchCount++
                    srt
                }
            )
            assertEquals(1, srtFetchCount)
            assertEquals(1, first.size)
            assertEquals(SceneSource.SUBTITLE, first[0].source)
            assertEquals(2995.0, first[0].timestampSec, 0.01)
            assertEquals(0.70, first[0].confidence, 0.001)

            // Second call for same tmdbId: reads from disk cache without re-fetching SRT
            val second = resolver.resolve(
                movieTitle = "Interstellar",
                year = 2014,
                tmdbId = 157336,
                sceneQuery = "docking scene",
                durationMs = 6_000_000L,
                chapters = genericChapters,
                srtProvider = {
                    srtFetchCount++
                    srt
                }
            )
            assertEquals(1, srtFetchCount)
            assertEquals(2995.0, second[0].timestampSec, 0.01)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun sceneJumpResolverFallsBackToTier3EstimateCappedAtPointFive() = runBlocking {
        val fakeMatcher = object : SceneMatcherClient {
            override suspend fun matchSceneFromChapters(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                chapters: List<MediaChapter>
            ): List<SceneCandidate> = emptyList()

            override suspend fun matchSceneFromTranscript(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                compactTranscript: String,
                durationSec: Double
            ): List<SceneCandidate> = emptyList()

            override suspend fun estimateSceneFromStructure(
                movieTitle: String,
                year: Int?,
                sceneQuery: String,
                durationSec: Double
            ): List<SceneCandidate> = listOf(
                // Intentionally return >0.50 to verify resolver enforces <= 0.50 cap
                SceneCandidate("Climax Estimate", 4.0, 0.85, SceneSource.ESTIMATE)
            )
        }

        val resolver = SceneJumpResolver(fakeMatcher)
        val results = resolver.resolve(
            movieTitle = "Interstellar",
            year = 2014,
            tmdbId = 157336,
            sceneQuery = "opening cornfield",
            durationMs = 10_140_000L
        )
        assertEquals(1, results.size)
        assertEquals(SceneSource.ESTIMATE, results[0].source)
        assertEquals(0.0, results[0].timestampSec, 0.001) // 4.0 - 5.0 clamped to 0.0
        assertEquals(0.50, results[0].confidence, 0.001)
    }

    // -------------------------------------------------------------------------
    // 4. Multi-Turn VoiceSessionController (Moana 2016 vs 2026, TTL, Intents)
    // -------------------------------------------------------------------------

    @Test
    fun multiTurnDisambiguationResolvesMoana2016AnimatedVs2026LiveAction() = runBlocking {
        val moana2016 = VoiceMediaCandidate(
            tmdbId = 277834,
            title = "Moana",
            year = 2016,
            mediaType = MediaKind.MOVIE,
            isAnimated = true,
            popularity = 95.0,
            voteCount = 12_000
        )
        val moana2026 = VoiceMediaCandidate(
            tmdbId = 1108427,
            title = "Moana",
            year = 2026,
            mediaType = MediaKind.MOVIE,
            isAnimated = false,
            popularity = 88.0,
            voteCount = 1_500
        )

        var now = 1_000L
        val fakeIntentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = when {
                transcript.contains("Play Moana", ignoreCase = true) ->
                    VoiceIntent.PlayTitle(query = "Moana", mediaType = MediaKind.MOVIE)
                transcript.contains("animated", ignoreCase = true) ->
                    VoiceIntent.DisambiguateChoice(index = null, refinement = "the animated one")
                else -> VoiceIntent.Clarify("Unknown")
            }
        }

        val fakeDelegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(
                query: String,
                mediaType: MediaKind,
                yearHint: Int?,
                animatedHint: Boolean?
            ): List<VoiceMediaCandidate> = listOf(moana2016, moana2026)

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

        val controller = VoiceSessionController(
            intentClient = fakeIntentClient,
            delegate = fakeDelegate,
            clockMs = { now }
        )

        // Turn 1: "Play Moana" -> ambiguity gate surfaces both 2016 Animated and 2026 Live-Action
        val turn1 = controller.handleTranscript("Play Moana")
        assertTrue(turn1 is VoiceSessionState.Disambiguating)
        val disambig = turn1 as VoiceSessionState.Disambiguating
        assertEquals(2, disambig.candidates.size)
        assertEquals(2016, disambig.candidates[0].year)
        assertEquals(2026, disambig.candidates[1].year)

        // Turn 2 (within 30s TTL): "No, the animated one" -> resolves immediately to Moana 2016
        now += 4_000L
        val turn2 = controller.handleTranscript("No, the animated one")
        assertTrue(turn2 is VoiceSessionState.ResolvedPlay)
        val resolved = turn2 as VoiceSessionState.ResolvedPlay
        assertEquals(277834, resolved.candidate.tmdbId)
        assertEquals(2016, resolved.candidate.year)
        assertTrue(resolved.candidate.isAnimated)
    }

    @Test
    fun autoPlaysClearWinnerWithoutDisambiguationAndExpiresSessionAfter30Seconds() = runBlocking {
        val interstellar = VoiceMediaCandidate(
            tmdbId = 157336,
            title = "Interstellar",
            year = 2014,
            mediaType = MediaKind.MOVIE,
            popularity = 180.0,
            voteCount = 35_000
        )
        val doc = VoiceMediaCandidate(
            tmdbId = 999999,
            title = "The Science of Interstellar",
            year = 2014,
            mediaType = MediaKind.MOVIE,
            popularity = 12.0,
            voteCount = 200
        )

        var now = 10_000L
        var lastHistorySizeSeen = -1
        val fakeIntentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent {
                lastHistorySizeSeen = conversationHistory.size
                return when {
                    transcript.contains("Interstellar") ->
                        VoiceIntent.PlayTitle(query = "Interstellar", sceneQuery = "docking scene")
                    transcript.contains("Council") ->
                        VoiceIntent.JumpToScene("Council of Elrond")
                    else -> VoiceIntent.Clarify("Say a title")
                }
            }
        }

        val fakeDelegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(
                query: String,
                mediaType: MediaKind,
                yearHint: Int?,
                animatedHint: Boolean?
            ): List<VoiceMediaCandidate> = listOf(interstellar, doc)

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

            override suspend fun resolveSceneInActiveMovie(
                sceneQuery: String,
                activeMovie: ActiveMovieContext
            ): List<SceneCandidate> = listOf(
                SceneCandidate("Council of Elrond", 5215.0, 0.92, SceneSource.CHAPTER)
            )
        }

        val controller = VoiceSessionController(
            intentClient = fakeIntentClient,
            delegate = fakeDelegate,
            clockMs = { now }
        )

        val play = controller.handleTranscript("Play Interstellar and go to the docking scene")
        assertTrue(play is VoiceSessionState.ResolvedPlay)
        val resolved = play as VoiceSessionState.ResolvedPlay
        assertEquals(157336, resolved.candidate.tmdbId)
        assertEquals("docking scene", resolved.sceneQuery)
        assertEquals(1, lastHistorySizeSeen)

        // Advance past 30s TTL -> history must reset to 1 fresh turn
        now += 31_000L
        assertTrue(controller.isSessionExpired(now))
        val jump = controller.handleTranscript(
            transcript = "Jump to the Council of Elrond",
            activeMovieContext = ActiveMovieContext("The Fellowship of the Ring", 2001, 120, 10680.0, 1200.0)
        )
        assertEquals(1, lastHistorySizeSeen)
        assertTrue(jump is VoiceSessionState.ResolvedSceneJump)
        assertEquals(5215.0, (jump as VoiceSessionState.ResolvedSceneJump).candidates[0].timestampSec, 0.01)
    }

    @Test
    fun handlesRecommendationsProviderDiscoveryAndDirectSelection() = runBlocking {
        val dune = VoiceMediaCandidate(438631, "Dune", 2021, MediaKind.MOVIE, popularity = 120.0)
        val severance = VoiceMediaCandidate(95396, "Severance", 2022, MediaKind.TV, popularity = 110.0)

        val fakeIntentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = when {
                transcript.contains("similar") -> VoiceIntent.RecommendSimilar(
                    referenceTitle = "Interstellar",
                    curatedTitles = listOf("Arrival", "Contact", "The Martian")
                )
                transcript.contains("Apple TV+") -> VoiceIntent.DiscoverProvider(
                    providerName = "Apple TV+",
                    genre = "Sci-Fi",
                    minYear = 2020
                )
                else -> VoiceIntent.Clarify("?")
            }
        }

        val fakeDelegate = object : VoiceHubDelegate {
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
            ): List<VoiceMediaCandidate> = listOf(dune)

            override suspend fun discoverByProvider(
                providerName: String,
                genre: String?,
                maxRuntimeMin: Int?,
                minYear: Int?,
                mediaType: MediaKind
            ): List<VoiceMediaCandidate> = listOf(severance)
        }

        val controller = VoiceSessionController(fakeIntentClient, fakeDelegate)

        val recs = controller.handleTranscript("Show me movies similar to Interstellar")
        assertTrue(recs is VoiceSessionState.ResolvedRecommendations)
        assertEquals("Interstellar", (recs as VoiceSessionState.ResolvedRecommendations).referenceTitle)
        assertEquals(listOf("Arrival", "Contact", "The Martian"), recs.curatedTitles)
        assertEquals(1, recs.results.size)

        val disc = controller.handleTranscript("Show me sci-fi on Apple TV+")
        assertTrue(disc is VoiceSessionState.ResolvedDiscovery)
        assertEquals("Apple TV+", (disc as VoiceSessionState.ResolvedDiscovery).providerName)
        assertEquals("Sci-Fi", disc.genre)
        assertEquals(1, disc.results.size)
    }

    // -------------------------------------------------------------------------
    // 5. Multi-Franchise Curated Lists & Real-Debrid Cloud Matching (v3.4.1)
    // -------------------------------------------------------------------------

    @Test
    fun parsesCuratedListIntentForHobbitAndLordOfTheRingsAndOnlyInCloudFlag() {
        val client = OpenAiVoiceClient(apiKeyProvider = { "test-key" })

        val middleEarthJson = JSONObject()
            .put("intentType", "curated_list")
            .put("query", JSONObject.NULL)
            .put("mediaType", "movie")
            .put("yearHint", JSONObject.NULL)
            .put("animatedHint", JSONObject.NULL)
            .put("sceneQuery", JSONObject.NULL)
            .put("providerHint", JSONObject.NULL)
            .put("choiceIndex", JSONObject.NULL)
            .put("refinement", JSONObject.NULL)
            .put("referenceTitle", JSONObject.NULL)
            .put("curatedTitles", JSONArray())
            .put("heading", "Middle-earth: The Hobbit & The Lord of the Rings")
            .put(
                "curated_titles",
                JSONArray()
                    .put(JSONObject().put("title", "The Hobbit: An Unexpected Journey").put("year", 2012).put("media_type", "movie"))
                    .put(JSONObject().put("title", "The Hobbit: The Desolation of Smaug").put("year", 2013).put("media_type", "movie"))
                    .put(JSONObject().put("title", "The Hobbit: The Battle of the Five Armies").put("year", 2014).put("media_type", "movie"))
                    .put(JSONObject().put("title", "The Lord of the Rings: The Fellowship of the Ring").put("year", 2001).put("media_type", "movie"))
                    .put(JSONObject().put("title", "The Lord of the Rings: The Two Towers").put("year", 2002).put("media_type", "movie"))
                    .put(JSONObject().put("title", "The Lord of the Rings: The Return of the King").put("year", 2003).put("media_type", "movie"))
            )
            .put("only_in_cloud", false)
            .put("genre", JSONObject.NULL)
            .put("maxRuntimeMin", JSONObject.NULL)
            .put("minYear", JSONObject.NULL)
            .put("maxYear", JSONObject.NULL)
            .put("originalLanguage", JSONObject.NULL)
            .put("season", JSONObject.NULL)
            .put("episode", JSONObject.NULL)
            .put("clarifyMessage", JSONObject.NULL)

        val intent = client.decodeVoiceIntent(middleEarthJson)
        assertTrue(intent is VoiceIntent.CuratedList)
        val curated = intent as VoiceIntent.CuratedList
        assertEquals("Middle-earth: The Hobbit & The Lord of the Rings", curated.heading)
        assertFalse(curated.onlyInCloud)
        assertEquals(6, curated.titles.size)
        assertEquals(CuratedTitleQuery("The Hobbit: An Unexpected Journey", 2012, "movie"), curated.titles[0])
        assertEquals(CuratedTitleQuery("The Hobbit: The Desolation of Smaug", 2013, "movie"), curated.titles[1])
        assertEquals(CuratedTitleQuery("The Hobbit: The Battle of the Five Armies", 2014, "movie"), curated.titles[2])
        assertEquals(CuratedTitleQuery("The Lord of the Rings: The Fellowship of the Ring", 2001, "movie"), curated.titles[3])
        assertEquals(CuratedTitleQuery("The Lord of the Rings: The Two Towers", 2002, "movie"), curated.titles[4])
        assertEquals(CuratedTitleQuery("The Lord of the Rings: The Return of the King", 2003, "movie"), curated.titles[5])

        // Cloud-only request: "Show me what I have from Lord of the Rings"
        val cloudOnlyJson = JSONObject(middleEarthJson.toString())
            .put("heading", "Your Lord of the Rings Movies")
            .put("only_in_cloud", true)
        val cloudIntent = client.decodeVoiceIntent(cloudOnlyJson) as VoiceIntent.CuratedList
        assertTrue(cloudIntent.onlyInCloud)
        assertEquals("Your Lord of the Rings Movies", cloudIntent.heading)
    }

    @Test
    fun voiceControllerRoutesCuratedListIntentToResolvedCuratedList() = runBlocking {
        val fellowship = MediaItemMeta(120, mediaType = "movie", title = "The Lord of the Rings: The Fellowship of the Ring", year = 2001)
        val hobbit1 = MediaItemMeta(49051, mediaType = "movie", title = "The Hobbit: An Unexpected Journey", year = 2012)

        val fakeIntentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = VoiceIntent.CuratedList(
                heading = "Middle-earth: The Hobbit & The Lord of the Rings",
                titles = listOf(
                    CuratedTitleQuery("The Hobbit: An Unexpected Journey", 2012, "movie"),
                    CuratedTitleQuery("The Lord of the Rings: The Fellowship of the Ring", 2001, "movie")
                ),
                onlyInCloud = false
            )
        }

        val fakeDelegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) = emptyList<VoiceMediaCandidate>()
            override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) = emptyList<VoiceMediaCandidate>()
            override suspend fun discoverByProvider(providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind) = emptyList<VoiceMediaCandidate>()
            override suspend fun resolveCuratedList(heading: String, titles: List<CuratedTitleQuery>, onlyInCloud: Boolean): List<MediaItemMeta> {
                assertEquals(2, titles.size)
                assertFalse(onlyInCloud)
                return listOf(hobbit1, fellowship)
            }
        }

        val controller = VoiceSessionController(fakeIntentClient, fakeDelegate)
        val state = controller.handleTranscript("Show me the Hobbit movies along with Lord of the Rings")
        assertTrue(state is VoiceSessionState.ResolvedCuratedList)
        val resolved = state as VoiceSessionState.ResolvedCuratedList
        assertEquals("Middle-earth: The Hobbit & The Lord of the Rings", resolved.heading)
        assertEquals(listOf(49051, 120), resolved.items.map { it.tmdbId })
    }

    @Test
    fun matchesRealDebridCloudTorrentsToCuratedMediaItemsAccurately() {
        val items = listOf(
            MediaItemMeta(49051, mediaType = "movie", title = "The Hobbit: An Unexpected Journey", year = 2012),
            MediaItemMeta(57158, mediaType = "movie", title = "The Hobbit: The Desolation of Smaug", year = 2013),
            MediaItemMeta(122917, mediaType = "movie", title = "The Hobbit: The Battle of the Five Armies", year = 2014),
            MediaItemMeta(120, mediaType = "movie", title = "The Lord of the Rings: The Fellowship of the Ring", year = 2001),
            MediaItemMeta(121, mediaType = "movie", title = "The Lord of the Rings: The Two Towers", year = 2002),
            MediaItemMeta(122, mediaType = "movie", title = "The Lord of the Rings: The Return of the King", year = 2003)
        )

        val torrents = listOf(
            // Exact full title + extended + 4K REMUX
            RdTorrent("t1", "The.Lord.of.the.Rings.The.Fellowship.of.the.Ring.2001.EXTENDED.2160p.UHD.BluRay.REMUX.mkv", hash = "h1", bytes = 60_000_000_000L, status = "downloaded"),
            // Subtitle-only release with year
            RdTorrent("t2", "The.Return.of.the.King.2003.2160p.HDR10+.mkv", hash = "h2", bytes = 60_000_000_000L, status = "downloaded"),
            // Missing "The" before Desolation
            RdTorrent("t3", "The.Hobbit.Desolation.of.Smaug.2013.2160p.UHD.BluRay.mkv", hash = "h3", bytes = 50_000_000_000L, status = "downloaded"),
            // Failed torrent should be ignored
            RdTorrent("t4", "The.Lord.of.the.Rings.The.Two.Towers.2002.2160p.mkv", hash = "h4", bytes = 55_000_000_000L, status = "error"),
            // Unrelated movie
            RdTorrent("t5", "Interstellar.2014.2160p.IMAX.BluRay.mkv", hash = "h5", bytes = 70_000_000_000L, status = "downloaded")
        )

        val matched = matchMediaItemsInCloud(items, torrents)
        assertEquals(
            setOf("movie:120", "movie:122", "movie:57158"),
            matched
        )
    }
}
