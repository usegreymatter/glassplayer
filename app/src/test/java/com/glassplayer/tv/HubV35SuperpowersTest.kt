package com.glassplayer.tv

import com.glassplayer.tv.hub.data.CastMember
import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.NowPlayingSnapshot
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.data.StreamRanker
import com.glassplayer.tv.hub.voice.ActiveMovieContext
import com.glassplayer.tv.hub.voice.ConversationTurn
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import com.glassplayer.tv.hub.voice.RecommendationFilters
import com.glassplayer.tv.hub.voice.SceneJumpResolver
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceIntent
import com.glassplayer.tv.hub.voice.VoiceIntentClient
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubV35SuperpowersTest {

    // -------------------------------------------------------------------------
    // 1. SceneJumpResolver: Zero-Spoiler extractDialogueUpTo & findNextCueAfter
    // -------------------------------------------------------------------------

    @Test
    fun extractDialogueUpTo_strictlyDropsFutureCuesAndKeepsMostRecentChars() {
        val tempDir = Files.createTempDirectory("v35_srt_cutoff").toFile()
        try {
            val srtFile = File(tempDir, "oppenheimer.srt")
            srtFile.writeText(
                """
                1
                00:00:10,000 --> 00:00:14,000
                <i>[DRAMATIC MUSIC]</i> Welcome to Los Alamos.

                2
                00:01:05,500 --> 00:01:09,000
                {\an8}Strauss took your security clearance personally.

                3
                00:02:00,000 --> 00:02:04,000
                (whispers) You humiliated him in front of Congress.

                4
                00:02:00,100 --> 00:02:05,000
                FUTURE SPOILER: The final twist revealed at the end!

                5
                00:45:00,000 --> 00:45:05,000
                MASSIVE ENDING SPOILER: Einstein actually said something else.
                """.trimIndent(),
                StandardCharsets.UTF_8
            )

            // Strictly cutoff at 120.0 seconds (02:00)
            val dialogue = SceneJumpResolver.extractDialogueUpTo(srtFile, cutoffSec = 120.0)
            assertTrue(dialogue.contains("00:10 Welcome to Los Alamos."))
            assertTrue(dialogue.contains("01:05 Strauss took your security clearance personally."))
            assertTrue(dialogue.contains("02:00 You humiliated him in front of Congress."))
            // Zero HTML/ASS/HI tags
            assertFalse(dialogue.contains("<i>"))
            assertFalse(dialogue.contains("DRAMATIC MUSIC"))
            assertFalse(dialogue.contains("\\an8"))
            assertFalse(dialogue.contains("(whispers)"))
            // Strictly zero cues with startSec > cutoffSec (even 120.1s!)
            assertFalse(dialogue.contains("FUTURE SPOILER"))
            assertFalse(dialogue.contains("MASSIVE ENDING SPOILER"))

            // When maxChars is tight, retains the MOST RECENT lines leading up to cutoffSec
            val recentOnly = SceneJumpResolver.extractDialogueUpTo(
                srtFile = srtFile,
                cutoffSec = 120.0,
                maxChars = 65
            )
            assertTrue(recentOnly.contains("You humiliated him in front of Congress."))
            assertFalse(recentOnly.contains("Welcome to Los Alamos."))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun findNextCueAfter_returnsFirstCueWithin30SecondWindow() {
        val tempDir = Files.createTempDirectory("v35_srt_sync").toFile()
        try {
            val srtFile = File(tempDir, "sync.srt")
            srtFile.writeText(
                """
                1
                00:00:10,000 --> 00:00:12,000
                Earlier line

                2
                00:01:05,250 --> 00:01:08,000
                <i>Next spoken line</i>

                3
                00:01:12,000 --> 00:01:15,000
                Later line
                """.trimIndent(),
                StandardCharsets.UTF_8
            )

            val hit = SceneJumpResolver.findNextCueAfter(srtFile, positionSec = 60.0)
            assertNotNull(hit)
            assertEquals(65.25, hit!!.first, 0.01)
            assertEquals("Next spoken line", hit.second)

            // Outside the 30-second window -> null
            val miss = SceneJumpResolver.findNextCueAfter(srtFile, positionSec = 20.0)
            assertNull(miss)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 2. OpenAiVoiceClient: Parallel SRT Translation, AI Chapters, Zero-Spoiler AI, Taste DNA
    // -------------------------------------------------------------------------

    @Test
    fun translateSrtFile_preservesCueNumbersAndTimestampsAcrossParallelBatches() = runBlocking {
        val batchCount = AtomicInteger(0)
        val server = LocalMockHttpServer { _, reqBody ->
            batchCount.incrementAndGet()
            val reqJson = JSONObject(reqBody)
            val messages = reqJson.getJSONArray("messages")
            val userContent = messages.getJSONObject(1).getString("content")
            val inputLines = JSONObject(userContent).getJSONArray("lines")

            val translated = JSONArray()
            for (i in 0 until inputLines.length()) {
                translated.put("[ES] " + inputLines.getString(i))
            }
            val assistantJson = JSONObject().put("lines", translated).toString()
            200 to chatCompletionEnvelope(assistantJson)
        }

        val tempDir = Files.createTempDirectory("v35_translate_srt").toFile()
        try {
            // Generate 85 cues -> 3 batches (40 + 40 + 5)
            val sourceSrt = File(tempDir, "source.srt")
            val srtContent = buildString {
                for (i in 1..85) {
                    val startSec = i * 2
                    val endSec = startSec + 1
                    val startTc = String.format("00:%02d:%02d,120", startSec / 60, startSec % 60)
                    val endTc = String.format("00:%02d:%02d,890", endSec / 60, endSec % 60)
                    appendLine(i)
                    appendLine("$startTc --> $endTc")
                    appendLine("Line number $i")
                    appendLine()
                }
            }
            sourceSrt.writeText(srtContent, StandardCharsets.UTF_8)

            val outputSrt = File(tempDir, "translated_es.srt")
            val client = OpenAiVoiceClient(
                apiKeyProvider = { "sk-test-v35" },
                baseUrl = "http://127.0.0.1:${server.port}/v1"
            )

            val result = client.translateSrtFile(
                sourceSrt = sourceSrt,
                targetLanguage = "Spanish",
                outputFile = outputSrt
            )
            assertTrue("Expected translation success: ${result.exceptionOrNull()}", result.isSuccess)
            assertEquals(3, batchCount.get())
            assertTrue(outputSrt.isFile)
            assertFalse("Atomic tmp file must not remain", File(tempDir, "${outputSrt.name}.tmp").exists())

            val outText = outputSrt.readText(StandardCharsets.UTF_8)
            assertTrue(outText.contains("1\n00:00:02,120 --> 00:00:03,890\n[ES] Line number 1"))
            assertTrue(outText.contains("41\n00:01:22,120 --> 00:01:23,890\n[ES] Line number 41"))
            assertTrue(outText.contains("85\n00:02:50,120 --> 00:02:51,890\n[ES] Line number 85"))
        } finally {
            server.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun openAiV35Endpoints_chaptersMovieAnswerTasteDnaAndIntents() = runBlocking {
        var lastSystemPrompt = ""
        val server = LocalMockHttpServer { _, reqBody ->
            val reqJson = JSONObject(reqBody)
            val schemaName = reqJson.getJSONObject("response_format")
                .getJSONObject("json_schema")
                .getString("name")
            lastSystemPrompt = reqJson.getJSONArray("messages").getJSONObject(0).getString("content")

            val assistantContent = when (schemaName) {
                "ai_chapters" -> JSONObject().put(
                    "chapters",
                    JSONArray()
                        .put(JSONObject().put("title", "Climax & Finale").put("startSec", 9999.0))
                        .put(JSONObject().put("title", "Opening Credits").put("startSec", -5.0))
                        .put(JSONObject().put("title", "The Heist Begins").put("startSec", 1800.0))
                ).toString()

                "movie_answer_so_far" -> JSONObject()
                    .put("answer", "He is angry at Strauss because Strauss orchestrated the security hearing against him.")
                    .toString()

                "taste_dna_recommendations" -> JSONObject()
                    .put("rowTitle", "High-Concept Sci-Fi Tonight")
                    .put(
                        "titles",
                        JSONArray()
                            .put(JSONObject().put("title", "Arrival").put("year", 2016).put("media_type", "movie"))
                            .put(JSONObject().put("title", "Interstellar").put("year", 2014).put("media_type", "movie")) // already finished -> filtered
                            .put(JSONObject().put("title", "Cats").put("year", 2019).put("media_type", "movie")) // hidden -> filtered
                            .put(JSONObject().put("title", "Dark").put("year", 2017).put("media_type", "tv"))
                    )
                    .toString()

                else -> JSONObject().toString()
            }

            200 to chatCompletionEnvelope(assistantContent)
        }

        try {
            val client = OpenAiVoiceClient(
                apiKeyProvider = { "sk-test-v35" },
                baseUrl = "http://127.0.0.1:${server.port}/v1"
            )

            // 1. AI Auto-Chapters: chronologically sorted & clamped to 0.0..durationSec
            val chaptersRes = client.generateAiChapters(
                title = "Inception",
                compactTranscript = "00:00 Opening\n30:00 Heist\n120:00 Finale",
                durationSec = 7200.0
            )
            assertTrue(chaptersRes.isSuccess)
            val chapters = chaptersRes.getOrThrow()
            assertEquals(3, chapters.size)
            assertEquals("Opening Credits", chapters[0].title)
            assertEquals(0.0, chapters[0].startSec, 0.01)
            assertEquals("The Heist Begins", chapters[1].title)
            assertEquals(1800.0, chapters[1].startSec, 0.01)
            assertEquals("Climax & Finale", chapters[2].title)
            assertEquals(7200.0, chapters[2].startSec, 0.01)

            // 2. Zero-Spoiler Movie Answer
            val answerRes = client.answerMovieQuestionSoFar(
                title = "Oppenheimer",
                question = "Why is he mad at Strauss?",
                dialogueUpToNow = "01:05 Strauss took your security clearance personally.",
                cutoffLabel = "42:15"
            )
            assertTrue(answerRes.isSuccess)
            assertTrue(answerRes.getOrThrow().contains("Strauss"))
            assertTrue(lastSystemPrompt.contains("42:15"))
            assertTrue(lastSystemPrompt.contains("NEVER mention"))

            // 3. Taste DNA excludes finished & hidden titles
            val dnaRes = client.generateTasteDnaRecommendations(
                finishedTitles = listOf("Interstellar"),
                abandonedTitles = listOf("Tenet"),
                watchlistTitles = listOf("Ex Machina"),
                hiddenTitles = listOf("Cats")
            )
            assertTrue(dnaRes.isSuccess)
            val dna = dnaRes.getOrThrow()
            assertEquals("High-Concept Sci-Fi Tonight", dna.rowTitle)
            assertEquals(listOf("Arrival", "Dark"), dna.titles.map { it.title })

            // 4. Intent decoding for ask_movie_so_far & what_did_they_say
            val askIntent = client.decodeVoiceIntent(
                JSONObject()
                    .put("intentType", "ask_movie_so_far")
                    .put("question", "Who is that guy?")
                    .put("mediaType", "any")
            )
            assertTrue(askIntent is VoiceIntent.AskMovieSoFar)
            assertEquals("Who is that guy?", (askIntent as VoiceIntent.AskMovieSoFar).question)

            val whatIntent = client.decodeVoiceIntent(
                JSONObject()
                    .put("intentType", "what_did_they_say")
                    .put("mediaType", "any")
            )
            assertEquals(VoiceIntent.WhatDidTheySay, whatIntent)
        } finally {
            server.close()
        }
    }

    @Test
    fun voiceSessionController_handlesAskMovieSoFarAndWhatDidTheySay() = runBlocking {
        var whatSaidTriggered = false
        val fakeIntentClient = object : VoiceIntentClient {
            override suspend fun parseIntent(
                transcript: String,
                conversationHistory: List<ConversationTurn>,
                activeMovieContext: ActiveMovieContext?,
                candidates: List<VoiceMediaCandidate>
            ): VoiceIntent = when {
                transcript.contains("Strauss") -> VoiceIntent.AskMovieSoFar("Why is he mad at Strauss?")
                transcript.contains("what did they") -> VoiceIntent.WhatDidTheySay
                else -> VoiceIntent.Clarify("?")
            }
        }
        val fakeDelegate = object : VoiceHubDelegate {
            override suspend fun searchTitles(query: String, mediaType: MediaKind, yearHint: Int?, animatedHint: Boolean?) =
                emptyList<VoiceMediaCandidate>()
            override suspend fun findSimilar(referenceTitle: String, filters: RecommendationFilters, curatedTitles: List<String>) =
                emptyList<VoiceMediaCandidate>()
            override suspend fun discoverByProvider(providerName: String, genre: String?, maxRuntimeMin: Int?, minYear: Int?, mediaType: MediaKind) =
                emptyList<VoiceMediaCandidate>()
            override suspend fun answerMovieQuestionSoFar(question: String, activeMovie: ActiveMovieContext?): VoiceSessionState.ResolvedMovieAnswer? =
                VoiceSessionState.ResolvedMovieAnswer(
                    title = activeMovie?.title ?: "Unknown",
                    question = question,
                    answer = "Because of the clearance hearing.",
                    cutoffLabel = "42:10"
                )
            override suspend fun triggerWhatDidTheySay(): Boolean {
                whatSaidTriggered = true
                return true
            }
        }

        val controller = VoiceSessionController(fakeIntentClient, fakeDelegate)
        val activeMovie = ActiveMovieContext(
            title = "Oppenheimer",
            year = 2023,
            durationSec = 10800.0,
            currentPositionSec = 2530.0
        )

        val askState = controller.handleTranscript("Why is he mad at Strauss?", activeMovieContext = activeMovie)
        assertTrue(askState is VoiceSessionState.ResolvedMovieAnswer)
        val resolved = askState as VoiceSessionState.ResolvedMovieAnswer
        assertEquals("Oppenheimer", resolved.title)
        assertEquals("42:10", resolved.cutoffLabel)

        val whatState = controller.handleTranscript("what did they just say?", activeMovieContext = activeMovie)
        assertTrue(whatSaidTriggered)
        assertEquals(VoiceSessionState.Idle, whatState)
    }

    // -------------------------------------------------------------------------
    // 3. StreamRanker: Foreign-Dub-Only Penalty (-120) vs MULTI / ENG Boost (+30)
    // -------------------------------------------------------------------------

    @Test
    fun streamRanker_penalizesForeignDubOnlyAndBoostsMultiAndPreferredAudio() {
        val engStream = ScraperStream(
            infoHash = "eng1",
            title = "Oppenheimer.2023.2160p.HDR10.ENG.mkv",
            resolution = "2160p",
            hdrTag = "HDR10",
            languages = listOf("en")
        )
        val multiStream = ScraperStream(
            infoHash = "multi1",
            title = "Oppenheimer.2023.2160p.HDR10.MULTI.DUAL.AUDIO.ITA.ENG.mkv",
            resolution = "2160p",
            hdrTag = "HDR10",
            languages = listOf("it", "en")
        )
        val itaDubOnly = ScraperStream(
            infoHash = "ita1",
            title = "Oppenheimer.2023.2160p.HDR10.ITA.mkv",
            resolution = "2160p",
            hdrTag = "HDR10",
            languages = listOf("it")
        )
        val hindiDubOnly = ScraperStream(
            infoHash = "hin1",
            title = "Oppenheimer.2023.2160p.HDR10.HINDI.mkv",
            resolution = "2160p",
            hdrTag = "HDR10",
            languages = emptyList()
        )

        val rankedEn = StreamRanker.rank(
            listOf(itaDubOnly, hindiDubOnly, multiStream, engStream),
            preferredAudioLang = "en"
        )
        val scoreMap = rankedEn.associate { it.stream.infoHash to it.score }
        // ENG and MULTI both receive +30 preferred audio boost
        assertEquals(scoreMap["eng1"], scoreMap["multi1"])
        // Single-foreign-dub-only (ITA & HINDI) lose +30 boost AND take -120 penalty => 150 pts below ENG
        assertEquals(150, scoreMap["eng1"]!! - scoreMap["ita1"]!!)
        assertEquals(150, scoreMap["eng1"]!! - scoreMap["hin1"]!!)

        // When user explicitly prefers Italian ("it"), ITA stream beats ENG-only stream!
        val rankedIt = StreamRanker.rank(
            listOf(engStream, itaDubOnly),
            preferredAudioLang = "it"
        )
        assertEquals("ita1", rankedIt.first().stream.infoHash)
        assertTrue(rankedIt.first().score > rankedIt.last().score)
    }

    // -------------------------------------------------------------------------
    // 4. LanConfigServer: GET /remote, GET /api/now-playing, POST /api/remote-cmd
    // -------------------------------------------------------------------------

    @Test
    fun lanConfigServer_servesRemoteCompanionNowPlayingAndCommands() {
        val fakeStore = object : CredentialStore {
            private var creds = HubCredentials()
            override fun getCredentials(): HubCredentials = creds
            override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
            override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
            override fun updateFromLanConfig(
                openAiKey: String?,
                tmdbKey: String?,
                subdlKey: String?,
                openSubtitlesKey: String?,
                scraperUrls: List<String>?,
                watchRegion: String?
            ) {}
        }

        val receivedCommands = mutableListOf<Pair<String, String?>>()
        val snapshot = NowPlayingSnapshot(
            title = "Interstellar",
            subtitle = "2014 · 4K HDR10+",
            positionMs = 1_800_000L,
            durationMs = 10_140_000L,
            isPaused = false,
            nightMode = true,
            cast = listOf(
                CastMember(personId = 10297, name = "Matthew McConaughey", character = "Cooper", profilePath = "/abc.jpg")
            )
        )

        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = fakeStore,
            port = 0,
            nowPlayingProvider = { snapshot },
            onRemoteCommand = { cmd, value ->
                receivedCommands += cmd to value
                when (cmd) {
                    "ask_ai" -> Result.success("Cooper left Earth to find a habitable planet.")
                    else -> Result.success("Executed $cmd")
                }
            }
        )
        server.start()

        try {
            val base = "http://127.0.0.1:${server.boundPort}"

            // 1. GET /remote
            val remoteResp = httpGet("$base/remote")
            assertEquals(200, remoteResp.first)
            assertTrue(remoteResp.second.contains("/api/now-playing"))
            assertTrue(remoteResp.second.contains("/api/remote-cmd"))
            assertTrue(remoteResp.second.contains("What did they say?"))
            assertTrue(remoteResp.second.contains("Night mode"))
            assertTrue(remoteResp.second.contains("<summary>Cast</summary>"))

            // 2. GET /api/now-playing
            val npResp = httpGet("$base/api/now-playing")
            assertEquals(200, npResp.first)
            val npJson = JSONObject(npResp.second)
            assertTrue(npJson.getBoolean("active"))
            assertEquals("Interstellar", npJson.getString("title"))
            assertEquals(1_800_000L, npJson.getLong("positionMs"))
            assertTrue(npJson.getBoolean("nightMode"))
            assertEquals(1, npJson.getJSONArray("cast").length())
            assertEquals("Matthew McConaughey", npJson.getJSONArray("cast").getJSONObject(0).getString("name"))

            // 3. POST /api/remote-cmd (form-urlencoded)
            val cmdResp1 = httpPost(
                "$base/api/remote-cmd",
                "application/x-www-form-urlencoded",
                "cmd=seek_rel&value=-10"
            )
            assertEquals(200, cmdResp1.first)
            val cmdJson1 = JSONObject(cmdResp1.second)
            assertTrue(cmdJson1.getBoolean("ok"))
            assertEquals("Executed seek_rel", cmdJson1.getString("message"))

            // 4. POST /api/remote-cmd (JSON ask_ai)
            val cmdResp2 = httpPost(
                "$base/api/remote-cmd",
                "application/json",
                JSONObject().put("cmd", "ask_ai").put("value", "Why did Cooper leave?").toString()
            )
            assertEquals(200, cmdResp2.first)
            val cmdJson2 = JSONObject(cmdResp2.second)
            assertTrue(cmdJson2.getBoolean("ok"))
            assertTrue(cmdJson2.getString("message").contains("Cooper"))

            // 5. Invalid command -> 400
            val badResp = httpPost(
                "$base/api/remote-cmd",
                "application/x-www-form-urlencoded",
                "cmd=self_destruct"
            )
            assertEquals(400, badResp.first)
            assertFalse(JSONObject(badResp.second).getBoolean("ok"))

            assertEquals(
                listOf("seek_rel" to "-10", "ask_ai" to "Why did Cooper leave?"),
                receivedCommands
            )
        } finally {
            server.stop()
        }
    }

    private fun chatCompletionEnvelope(content: String): String =
        JSONObject().put(
            "choices",
            JSONArray().put(
                JSONObject().put(
                    "message",
                    JSONObject().put("role", "assistant").put("content", content)
                )
            )
        ).toString()

    private fun httpGet(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun httpPost(url: String, contentType: String, body: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        conn.setRequestProperty("Content-Type", contentType)
        val payload = body.toByteArray(StandardCharsets.UTF_8)
        conn.setRequestProperty("Content-Length", payload.size.toString())
        conn.outputStream.use { it.write(payload) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val respBody = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to respBody
    }

    private class LocalMockHttpServer(
        private val handler: (path: String, body: String) -> Pair<Int, String>
    ) : Closeable {
        private val serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        private val running = AtomicBoolean(true)
        private val executor = Executors.newFixedThreadPool(4)
        val port: Int get() = serverSocket.localPort

        init {
            Thread({
                while (running.get()) {
                    val sock = try {
                        serverSocket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    executor.execute {
                        sock.use { client ->
                            client.soTimeout = 5000
                            val input = BufferedInputStream(client.getInputStream())
                            val requestLine = readLine(input) ?: return@use
                            val path = requestLine.split(' ').getOrElse(1) { "/" }
                            var contentLength = 0
                            while (true) {
                                val line = readLine(input) ?: break
                                if (line.isEmpty()) break
                                val idx = line.indexOf(':')
                                if (idx > 0 && line.substring(0, idx).trim().equals("content-length", ignoreCase = true)) {
                                    contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                                }
                            }
                            val bodyBytes = ByteArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = input.read(bodyBytes, read, contentLength - read)
                                if (n <= 0) break
                                read += n
                            }
                            val reqBody = String(bodyBytes, 0, read, StandardCharsets.UTF_8)
                            val (status, respBody) = handler(path, reqBody)
                            val respBytes = respBody.toByteArray(StandardCharsets.UTF_8)
                            val header = "HTTP/1.1 $status OK\r\n" +
                                "Content-Type: application/json; charset=utf-8\r\n" +
                                "Content-Length: ${respBytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            val out = client.getOutputStream()
                            out.write(header.toByteArray(StandardCharsets.US_ASCII))
                            out.write(respBytes)
                            out.flush()
                        }
                    }
                }
            }, "V35-MockHttpServer").apply {
                isDaemon = true
                start()
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString(StandardCharsets.UTF_8.name())
                if (b == '\n'.code) {
                    val bytes = buf.toByteArray()
                    val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, StandardCharsets.UTF_8)
                }
                buf.write(b)
                prev = b
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            runCatching { executor.shutdownNow() }
        }
    }
}
