package com.glassplayer.tv.hub.voice

import com.glassplayer.tv.MediaChapter
import com.glassplayer.tv.hub.data.HubHttpClient
import com.glassplayer.tv.hub.data.TimeFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

data class AiGeneratedChapter(
    val title: String,
    val startSec: Double
)

data class TasteDnaResult(
    val rowTitle: String,
    val titles: List<CuratedTitleQuery>
)

/**
 * OpenAI HTTP client for GlassPlayer Hub voice recognition, strict-JSON intent parsing,
 * and grounded scene matching. Backed by [HubHttpClient.shared] (HTTP/2 + shared connection pool
 * + transparent gzip decompression).
 */
class OpenAiVoiceClient(
    private val apiKeyProvider: () -> String = { "" },
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000,
    httpClient: OkHttpClient? = null,
    private val transcribeCallTimeoutMs: Long = TRANSCRIBE_CALL_TIMEOUT_MS,
    private val intentCallTimeoutMs: Long = INTENT_CALL_TIMEOUT_MS
) : VoiceIntentClient, SceneMatcherClient {

    private val client: OkHttpClient = (httpClient ?: HubHttpClient.shared)
        .newBuilder()
        .cache(null)
        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .build()

    // Speech-to-text blocks the voice overlay, so it gets a hard whole-call deadline; on expiry
    // the caller falls back to the system recognizer.
    private val transcriptionClient: OkHttpClient = client
        .newBuilder()
        .callTimeout(transcribeCallTimeoutMs, TimeUnit.MILLISECONDS)
        .build()

    // The viewer is also waiting on intent parsing. Long batch jobs (subtitle translation, chapters)
    // keep the untimed base client.
    private val intentClient: OkHttpClient = client
        .newBuilder()
        .callTimeout(intentCallTimeoutMs, TimeUnit.MILLISECONDS)
        .build()

    class OpenAiApiException(
        val statusCode: Int,
        message: String
    ) : IOException("OpenAI API error ($statusCode): $message")

    /**
     * Tests the configured OpenAI API key against `GET /v1/models` with a short 8s timeout.
     */
    suspend fun testApiKey(
        apiKey: String = apiKeyProvider()
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = sanitizeApiKey(apiKey)
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                OpenAiApiException(401, "OpenAI API key is not configured.")
            )
        }
        try {
            val testClient = client.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder()
                .url("$baseUrl/models")
                .get()
                .header("Authorization", "Bearer $cleanKey")
                .header("Accept", "application/json")
                .build()
            testClient.newCall(request).execute().use { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                if (code == 200) {
                    Result.success("OpenAI API key verified ✓")
                } else {
                    Result.failure(OpenAiApiException(code, mapErrorMessage(code, body)))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Transcribes 16 kHz mono WAV audio via `POST /v1/audio/transcriptions` using multipart/form-data.
     */
    suspend fun transcribeAudio(
        wavBytes: ByteArray,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_TRANSCRIBE_MODEL,
        promptHint: String = DEFAULT_TRANSCRIPTION_PROMPT
    ): String = withContext(Dispatchers.IO) {
        require(sanitizeApiKey(apiKey).isNotBlank()) { "OpenAI API key is not configured." }
        require(wavBytes.size > MIN_WAV_BYTES) { "Recording was too short. Please try again." }

        val boundary = "GlassPlayerVoice-${UUID.randomUUID()}"
        val body = buildMultipartBody(
            boundary = boundary,
            fields = mapOf(
                "model" to migrateTranscribeModel(model),
                "prompt" to promptHint,
                "response_format" to "json"
            ),
            fileFieldName = "file",
            fileName = "voice.wav",
            fileMimeType = "audio/wav",
            fileBytes = wavBytes
        )

        val responseText = withOverallDeadline(transcribeCallTimeoutMs, "transcription") {
            postRaw(
                endpoint = "$baseUrl/audio/transcriptions",
                apiKey = apiKey,
                contentType = "multipart/form-data; boundary=$boundary",
                payload = body,
                httpClient = transcriptionClient
            )
        }
        val json = runCatching { JSONObject(responseText) }.getOrElse {
            throw OpenAiApiException(502, "Unexpected transcription response from OpenAI.")
        }
        json.optString("text", "").trim()
    }

    override suspend fun parseIntent(
        transcript: String,
        conversationHistory: List<ConversationTurn>,
        activeMovieContext: ActiveMovieContext?,
        candidates: List<VoiceMediaCandidate>
    ): VoiceIntent = parseIntent(
        transcript = transcript,
        conversationHistory = conversationHistory,
        activeMovieContext = activeMovieContext,
        apiKey = apiKeyProvider(),
        model = DEFAULT_INTENT_MODEL,
        candidates = candidates
    )

    /**
     * Parses a spoken transcript into a typed [VoiceIntent] using OpenAI Structured Outputs
     * (`response_format.type = "json_schema"`, `strict = true`).
     */
    suspend fun parseIntent(
        transcript: String,
        conversationHistory: List<ConversationTurn>,
        activeMovieContext: ActiveMovieContext?,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL,
        candidates: List<VoiceMediaCandidate> = emptyList()
    ): VoiceIntent = withContext(Dispatchers.IO) {
        require(sanitizeApiKey(apiKey).isNotBlank()) { "OpenAI API key is empty" }

        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", buildIntentSystemPrompt(activeMovieContext, candidates)))
            for (turn in conversationHistory.takeLast(8)) {
                val role = if (turn.role == "assistant") "assistant" else "user"
                put(JSONObject().put("role", role).put("content", turn.text))
            }
            if (conversationHistory.lastOrNull()?.text != transcript) {
                put(JSONObject().put("role", "user").put("content", transcript))
            }
        }

        val requestJson = JSONObject()
            .put("model", model)
            .put("temperature", 0.1)
            .put("messages", messages)
            .put("response_format", buildIntentResponseFormat())

        val raw = withOverallDeadline(intentCallTimeoutMs, "intent parsing") {
            postJson("$baseUrl/chat/completions", apiKey, requestJson, httpClient = intentClient)
        }
        val content = extractAssistantContent(raw)
        val parsed = runCatching { JSONObject(content) }.getOrElse {
            throw OpenAiApiException(502, "Unexpected intent response from OpenAI.")
        }
        decodeVoiceIntent(parsed)
    }

    /**
     * Generates 3 crisp, spoiler-free bullet points catching the viewer up right before
     * watching the given movie or TV episode, using `gpt-4.1-mini` strict JSON schema.
     */
    suspend fun generateSpoilerFreeRecap(
        title: String,
        mediaType: String = "tv",
        season: Int? = null,
        episode: Int? = null,
        overview: String? = null,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
            val cleanTitle = title.trim()
            require(cleanTitle.isNotEmpty()) { "Title is empty" }

            val targetDescriptor = buildString {
                append(cleanTitle)
                if (mediaType.equals("tv", ignoreCase = true) && season != null) {
                    append(" — Season $season")
                    if (episode != null) append(", Episode $episode")
                }
            }

            val systemPrompt = """
                You write ultra-concise, strictly spoiler-free "Previously On" recaps for a 4K Android TV app.
                Return EXACTLY 3 crisp bullet points (each 12-22 words) that catch the viewer up right BEFORE the specified movie or episode begins.
                NEVER spoil events that happen inside or after the specified episode/movie.
                For Season 1 Episode 1 or a standalone movie, give 3 intriguing, spoiler-free setup bullets (world, central conflict, key stakes).
            """.trimIndent()

            val userPrompt = buildString {
                appendLine("Title: $targetDescriptor")
                appendLine("Media Type: $mediaType")
                if (!overview.isNullOrBlank()) {
                    appendLine("Overview: ${overview.trim().take(500)}")
                }
            }

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))

            val requestJson = JSONObject()
                .put("model", model)
                .put("temperature", 0.3)
                .put("messages", messages)
                .put("response_format", buildRecapResponseFormat())

            val raw = postJson("$baseUrl/chat/completions", apiKey, requestJson)
            val content = extractAssistantContent(raw)
            val obj = JSONObject(content)
            val arr = obj.optJSONArray("bullets") ?: JSONArray()
            val bullets = buildList {
                for (i in 0 until arr.length()) {
                    val b = arr.optString(i, "").trim()
                    if (b.isNotEmpty()) add(b)
                }
            }.take(3)
            if (bullets.isEmpty()) {
                Result.failure(OpenAiApiException(502, "Recap response contained no bullet points."))
            } else {
                Result.success(bullets)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Generates 3 clear, insightful spoiler bullets explaining the ending of a movie or TV episode,
     * using `gpt-4.1-mini` strict JSON schema. Intended to be shown behind an explicit spoiler gate.
     */
    suspend fun explainEnding(
        title: String,
        mediaType: String = "movie",
        season: Int? = null,
        episode: Int? = null,
        overview: String? = null,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
            val cleanTitle = title.trim()
            require(cleanTitle.isNotEmpty()) { "Title is empty" }

            val targetDescriptor = buildString {
                append(cleanTitle)
                if (mediaType.equals("tv", ignoreCase = true) && season != null) {
                    append(" — Season $season")
                    if (episode != null) append(", Episode $episode")
                }
            }

            val systemPrompt = """
                You write clear, insightful spoiler-full "Ending Explained" breakdowns for a 4K Android TV app.
                The viewer has explicitly opted in to spoilers after finishing the title.
                Return EXACTLY 3 crisp, insightful bullet points (each 16-30 words):
                1) What literally happens in the final climax / resolution.
                2) The deeper meaning, twist, or key character motivation behind the ending.
                3) Any subtle detail, thematic takeaway, or setup for what comes next.
            """.trimIndent()

            val userPrompt = buildString {
                appendLine("Title: $targetDescriptor")
                appendLine("Media Type: $mediaType")
                if (!overview.isNullOrBlank()) {
                    appendLine("Overview: ${overview.trim().take(500)}")
                }
            }

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))

            val requestJson = JSONObject()
                .put("model", model)
                .put("temperature", 0.3)
                .put("messages", messages)
                .put("response_format", buildExplainEndingResponseFormat())

            val raw = postJson("$baseUrl/chat/completions", apiKey, requestJson)
            val content = extractAssistantContent(raw)
            val obj = JSONObject(content)
            val arr = obj.optJSONArray("bullets") ?: JSONArray()
            val bullets = buildList {
                for (i in 0 until arr.length()) {
                    val b = arr.optString(i, "").trim()
                    if (b.isNotEmpty()) add(b)
                }
            }.take(3)
            if (bullets.isEmpty()) {
                Result.failure(OpenAiApiException(502, "Ending explanation response contained no bullet points."))
            } else {
                Result.success(bullets)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Answers a viewer's question about what has happened SO FAR in a movie or episode,
     * grounded strictly in dialogue up to [cutoffLabel] with zero future spoilers.
     */
    suspend fun answerMovieQuestionSoFar(
        title: String,
        question: String,
        dialogueUpToNow: String,
        cutoffLabel: String,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
            val cleanTitle = title.trim()
            val cleanQuestion = question.trim()
            require(cleanTitle.isNotEmpty()) { "Title is empty" }
            require(cleanQuestion.isNotEmpty()) { "Question is empty" }

            val systemPrompt = """
                You are a strictly spoiler-free movie companion for GlassPlayer TV.
                The viewer is currently at timestamp $cutoffLabel of "$cleanTitle".
                CRITICAL RULE: NEVER mention, hint at, or reveal ANYTHING that happens after $cutoffLabel.
                Answer the viewer's question concisely in 1 to 3 sentences using ONLY the provided dialogue so far.
                If the dialogue so far does not reveal the answer yet, briefly say it hasn't been revealed yet as of $cutoffLabel without spoiling what comes later.
            """.trimIndent()

            val userPrompt = buildString {
                appendLine("Title: $cleanTitle")
                appendLine("Current Timestamp Cutoff: $cutoffLabel")
                appendLine("Viewer Question: $cleanQuestion")
                appendLine()
                appendLine("Dialogue up to $cutoffLabel:")
                appendLine(dialogueUpToNow.ifBlank { "(No dialogue available up to $cutoffLabel.)" })
            }

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))

            val requestJson = JSONObject()
                .put("model", model)
                .put("temperature", 0.2)
                .put("messages", messages)
                .put("response_format", buildMovieAnswerResponseFormat())

            val raw = postJson("$baseUrl/chat/completions", apiKey, requestJson)
            val content = extractAssistantContent(raw)
            val obj = JSONObject(content)
            val answer = obj.optString("answer", "").trim()
            if (answer.isEmpty()) {
                Result.failure(OpenAiApiException(502, "Empty movie answer from OpenAI."))
            } else {
                Result.success(answer)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Translates a numbered `.srt` subtitle file into [targetLanguage] by chunking cues into
     * batches of 40 and translating up to 4 batches concurrently via `gpt-4.1-mini`,
     * preserving exact cue numbers and `HH:MM:SS,mmm --> HH:MM:SS,mmm` timecodes.
     * Writes atomically via a `.tmp` file rename to [outputFile].
     */
    suspend fun translateSrtFile(
        sourceSrt: File,
        targetLanguage: String,
        outputFile: File,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
            require(sourceSrt.isFile) { "Source SRT file does not exist: ${sourceSrt.absolutePath}" }
            val cleanLang = targetLanguage.trim()
            require(cleanLang.isNotEmpty()) { "Target language is empty" }

            val rawSrt = sourceSrt.readText(StandardCharsets.UTF_8)
            val cues = parseRawSrtCues(rawSrt)
            if (cues.isEmpty()) {
                return@withContext Result.failure(
                    IllegalArgumentException("No valid SRT cues found in ${sourceSrt.name}")
                )
            }

            val batches = cues.chunked(SRT_TRANSLATE_BATCH_SIZE)
            val semaphore = Semaphore(SRT_TRANSLATE_MAX_CONCURRENCY)
            val translatedBatches: List<List<RawSrtCue>> = coroutineScope {
                batches.map { batch ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            val translatedLines = translateSrtBatch(
                                batch = batch,
                                targetLanguage = cleanLang,
                                apiKey = apiKey,
                                model = model
                            )
                            batch.mapIndexed { idx, cue ->
                                val line = translatedLines.getOrNull(idx)
                                    ?.takeIf { it.isNotBlank() }
                                    ?: cue.text
                                cue.copy(text = line)
                            }
                        }
                    }
                }.awaitAll()
            }

            val translatedSrt = translatedBatches
                .flatten()
                .joinToString("\n\n") { cue ->
                    "${cue.index}\n${cue.timecodeLine}\n${cue.text}"
                } + "\n"

            outputFile.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
            tmpFile.writeText(translatedSrt, StandardCharsets.UTF_8)
            if (!tmpFile.renameTo(outputFile)) {
                outputFile.writeText(translatedSrt, StandardCharsets.UTF_8)
                tmpFile.delete()
            }
            Result.success(outputFile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun translateSrtBatch(
        batch: List<RawSrtCue>,
        targetLanguage: String,
        apiKey: String,
        model: String
    ): List<String> {
        val inputArray = JSONArray()
        batch.forEach { inputArray.put(it.text) }

        val systemPrompt = """
            You are a professional subtitle translator.
            Translate every subtitle line in the input JSON array naturally and idiomatically into $targetLanguage.
            CRITICAL RULES:
            - Return a JSON object {"lines": [...]} with EXACTLY ${batch.size} strings, matching the input array order 1-to-1.
            - Keep multi-line breaks (\n) natural for TV subtitles.
            - Do NOT merge, split, skip, or add lines.
            - Preserve speaker dashes (-) and formatting tags if present.
        """.trimIndent()

        val userPrompt = JSONObject().put("lines", inputArray).toString()

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))
            .put(JSONObject().put("role", "user").put("content", userPrompt))

        val requestJson = JSONObject()
            .put("model", model)
            .put("temperature", 0.2)
            .put("messages", messages)
            .put("response_format", buildSrtTranslationResponseFormat())

        val raw = postJson("$baseUrl/chat/completions", apiKey, requestJson)
        val content = extractAssistantContent(raw)
        val obj = JSONObject(content)
        val arr = obj.optJSONArray("lines")
            ?: throw OpenAiApiException(502, "Translation response missing lines array.")

        val out = ArrayList<String>(batch.size)
        for (i in 0 until arr.length().coerceAtMost(batch.size)) {
            out += arr.optString(i, "").trim()
        }
        return out
    }

    /**
     * Generates 8–12 named, chronologically sorted AI auto-chapters for chapterless movies,
     * clamped to `0.0..durationSec`.
     */
    suspend fun generateAiChapters(
        title: String,
        compactTranscript: String,
        durationSec: Double,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): Result<List<AiGeneratedChapter>> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
            val cleanTitle = title.trim()
            require(cleanTitle.isNotEmpty()) { "Title is empty" }
            require(compactTranscript.isNotBlank()) { "Transcript is empty" }

            val maxSec = durationSec.coerceAtLeast(0.0)
            val systemPrompt = """
                You generate clean, spoiler-light chapter markers for a chapterless movie or episode on a 4K TV player.
                Return 8 to 12 named chapters in chronological order covering the full runtime from opening to finale.
                Each chapter title should be concise (2 to 5 words) and grounded in the provided timestamped transcript.
                Each startSec MUST be within [0, ${maxSec.toInt()}].
            """.trimIndent()

            val userPrompt = buildString {
                appendLine("Title: $cleanTitle")
                appendLine("Duration: ${maxSec.toInt()}s (${formatTimestamp(maxSec)})")
                appendLine()
                appendLine("Transcript:")
                appendLine(compactTranscript.take(52_000))
            }

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))

            val requestJson = JSONObject()
                .put("model", model)
                .put("temperature", 0.2)
                .put("messages", messages)
                .put("response_format", buildAiChaptersResponseFormat())

            val raw = postJson("$baseUrl/chat/completions", apiKey, requestJson)
            val content = extractAssistantContent(raw)
            val obj = JSONObject(content)
            val arr = obj.optJSONArray("chapters") ?: JSONArray()
            val chapters = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val chTitle = item.optString("title", "").trim()
                    val rawSec = item.optDouble("startSec", Double.NaN)
                    if (chTitle.isEmpty() || rawSec.isNaN()) continue
                    val clampedSec = if (maxSec > 0.0) rawSec.coerceIn(0.0, maxSec) else rawSec.coerceAtLeast(0.0)
                    add(AiGeneratedChapter(title = chTitle, startSec = clampedSec))
                }
            }
                .sortedBy { it.startSec }
                .distinctBy { it.startSec.toLong() }
                .take(12)

            if (chapters.isEmpty()) {
                Result.failure(OpenAiApiException(502, "AI chapters response contained no chapters."))
            } else {
                Result.success(chapters)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Generates a private "Taste DNA" personalized row title and 8–10 exact recommendations
     * based on the viewer's finished, abandoned, watchlist, and hidden titles, strictly excluding
     * already finished and hidden titles.
     */
    suspend fun generateTasteDnaRecommendations(
        finishedTitles: List<String>,
        abandonedTitles: List<String>,
        watchlistTitles: List<String>,
        hiddenTitles: List<String>,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): Result<TasteDnaResult> = withContext(Dispatchers.IO) {
        try {
            require(apiKey.isNotBlank()) { "OpenAI API key is empty" }

            val systemPrompt = """
                You are a private film & TV curator for GlassPlayer TV.
                Analyze the viewer's Taste DNA from their finished titles (loved), abandoned titles (dropped early — avoid similar pacing/tone), watchlist titles (interested in), and hidden titles (explicitly disliked).
                Return:
                - rowTitle: A sharp, tailored 3-6 word Home row heading (e.g. "High-Concept Sci-Fi Tonight", "Slow-Burn Noir & Thrillers").
                - titles: 8 to 10 exact, well-known movie or TV show recommendations with release year and media_type ("movie" or "tv").
                CRITICAL RULE: NEVER include any title that appears in finishedTitles or hiddenTitles.
            """.trimIndent()

            val userPrompt = buildString {
                appendLine("Finished titles (loved): ${finishedTitles.take(30).joinToString(", ").ifBlank { "(none)" }}")
                appendLine("Abandoned early (avoid vibe): ${abandonedTitles.take(20).joinToString(", ").ifBlank { "(none)" }}")
                appendLine("Watchlist (interested in): ${watchlistTitles.take(20).joinToString(", ").ifBlank { "(none)" }}")
                appendLine("Hidden / excluded (NEVER recommend): ${hiddenTitles.take(30).joinToString(", ").ifBlank { "(none)" }}")
            }

            val messages = JSONArray()
                .put(JSONObject().put("role", "system").put("content", systemPrompt))
                .put(JSONObject().put("role", "user").put("content", userPrompt))

            val requestJson = JSONObject()
                .put("model", model)
                .put("temperature", 0.4)
                .put("messages", messages)
                .put("response_format", buildTasteDnaResponseFormat())

            val raw = postJson("$baseUrl/chat/completions", apiKey, requestJson)
            val content = extractAssistantContent(raw)
            val obj = JSONObject(content)
            val rowTitle = obj.optString("rowTitle", "").trim().ifEmpty { "For You Tonight" }

            val excludedNormalized = (finishedTitles + hiddenTitles)
                .map { normalizeTitleKey(it) }
                .filter { it.isNotEmpty() }
                .toSet()

            val arr = obj.optJSONArray("titles") ?: JSONArray()
            val titles = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val t = item.optString("title", "").trim()
                    if (t.isEmpty()) continue
                    if (normalizeTitleKey(t) in excludedNormalized) continue
                    val yr = if (item.isNull("year")) null else item.optInt("year")
                    val mt = item.optString("media_type", "movie").lowercase().let {
                        if (it == "tv") "tv" else "movie"
                    }
                    add(CuratedTitleQuery(title = t, year = yr, mediaType = mt))
                }
            }.distinctBy { normalizeTitleKey(it.title) }.take(10)

            if (titles.isEmpty()) {
                Result.failure(OpenAiApiException(502, "Taste DNA response contained no recommendations."))
            } else {
                Result.success(TasteDnaResult(rowTitle = rowTitle, titles = titles))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun matchSceneFromChapters(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        chapters: List<MediaChapter>
    ): List<SceneCandidate> = matchSceneFromChapters(
        movieTitle = movieTitle,
        year = year,
        sceneQuery = sceneQuery,
        chapters = chapters,
        apiKey = apiKeyProvider(),
        model = DEFAULT_INTENT_MODEL
    )

    suspend fun matchSceneFromChapters(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        chapters: List<MediaChapter>,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): List<SceneCandidate> = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
        if (chapters.isEmpty()) return@withContext emptyList()

        val chapterLines = chapters.joinToString("\n") { ch ->
            "- [${formatTimestamp(ch.timeSec)}] (${ch.timeSec.toInt()}s) ${ch.title}"
        }
        val titleWithYear = if (year != null) "$movieTitle ($year)" else movieTitle

        val systemPrompt = """
            You locate specific movie/TV scenes from chapter markers.
            Return 1 to 3 best matching candidates from the provided chapters ONLY.
            Use the exact chapter timestampSec from the list.
            Confidence should be 0.0 to 1.0 (use >= 0.75 for strong direct chapter matches, <= 0.45 if no chapter clearly matches).
        """.trimIndent()

        val userPrompt = """
            Title: $titleWithYear
            Requested scene: "$sceneQuery"
            Chapters:
            $chapterLines
        """.trimIndent()

        requestSceneCandidates(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            source = SceneSource.CHAPTER,
            apiKey = apiKey,
            model = model
        )
    }

    override suspend fun matchSceneFromTranscript(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        compactTranscript: String,
        durationSec: Double
    ): List<SceneCandidate> = matchSceneFromTranscript(
        movieTitle = movieTitle,
        year = year,
        sceneQuery = sceneQuery,
        compactTranscript = compactTranscript,
        durationSec = durationSec,
        apiKey = apiKeyProvider(),
        model = DEFAULT_INTENT_MODEL
    )

    suspend fun matchSceneFromTranscript(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        compactTranscript: String,
        durationSec: Double,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): List<SceneCandidate> = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
        if (compactTranscript.isBlank()) return@withContext emptyList()

        val titleWithYear = if (year != null) "$movieTitle ($year)" else movieTitle
        val systemPrompt = """
            You locate specific scenes in a movie or TV episode using a compressed 30-second timestamped subtitle transcript.
            Return the top 1 to 3 grounded candidate timestamps in seconds (`timestampSec`).
            If the user asks for AFTER, RIGHT AFTER, or PAST a scene/moment, return the timestamp right AFTER that moment/scene finishes rather than where it starts.
            If the user asks for BEFORE, RIGHT BEFORE, JUST BEFORE, or LEADING UP TO a scene/moment, return the timestamp right BEFORE that moment/scene starts.
            Otherwise, prefer the opening beat where the requested scene BEGINS.
            Every timestamp MUST be grounded in the provided transcript timestamps and within [0, ${durationSec.toInt()}].
            Set confidence in [0.0, 1.0] based on how unambiguously the dialogue/events match the requested scene.
        """.trimIndent()

        val userPrompt = """
            Title: $titleWithYear
            Duration: ${durationSec.toInt()}s (${formatTimestamp(durationSec)})
            Requested scene: "$sceneQuery"

            Transcript (30-second blocks):
            $compactTranscript
        """.trimIndent()

        requestSceneCandidates(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            source = SceneSource.SUBTITLE,
            apiKey = apiKey,
            model = model
        )
    }

    override suspend fun estimateSceneFromStructure(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        durationSec: Double
    ): List<SceneCandidate> = estimateSceneFromStructure(
        movieTitle = movieTitle,
        year = year,
        sceneQuery = sceneQuery,
        durationSec = durationSec,
        apiKey = apiKeyProvider(),
        model = DEFAULT_INTENT_MODEL
    )

    suspend fun estimateSceneFromStructure(
        movieTitle: String,
        year: Int?,
        sceneQuery: String,
        durationSec: Double,
        apiKey: String = apiKeyProvider(),
        model: String = DEFAULT_INTENT_MODEL
    ): List<SceneCandidate> = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "OpenAI API key is empty" }
        if (durationSec <= 0.0) return@withContext emptyList()

        val titleWithYear = if (year != null) "$movieTitle ($year)" else movieTitle
        val systemPrompt = """
            Estimate where a well-known scene occurs in a movie or TV episode based on its narrative structure and total runtime.
            Because no chapters or subtitles are available, this is a structural approximation only.
            Return 1 to 3 candidates with `timestampSec` in [0, ${durationSec.toInt()}] and confidence <= 0.50.
        """.trimIndent()

        val userPrompt = """
            Title: $titleWithYear
            Total runtime: ${durationSec.toInt()}s (${formatTimestamp(durationSec)})
            Requested scene: "$sceneQuery"
        """.trimIndent()

        requestSceneCandidates(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            source = SceneSource.ESTIMATE,
            apiKey = apiKey,
            model = model
        ).map { it.copy(confidence = it.confidence.coerceIn(0.0, 0.50)) }
    }

    private suspend fun requestSceneCandidates(
        systemPrompt: String,
        userPrompt: String,
        source: SceneSource,
        apiKey: String,
        model: String
    ): List<SceneCandidate> {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", systemPrompt))
            .put(JSONObject().put("role", "user").put("content", userPrompt))

        val requestJson = JSONObject()
            .put("model", model)
            .put("temperature", 0.1)
            .put("messages", messages)
            .put("response_format", buildSceneResponseFormat())

        val raw = postJson("$baseUrl/chat/completions", apiKey, requestJson)
        val content = extractAssistantContent(raw)
        val obj = runCatching { JSONObject(content) }.getOrElse {
            throw OpenAiApiException(502, "Unexpected scene response from OpenAI.")
        }
        val arr = obj.optJSONArray("candidates") ?: return emptyList()

        val out = ArrayList<SceneCandidate>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val label = item.optString("label", "").trim().ifEmpty { "Scene ${i + 1}" }
            val ts = item.optDouble("timestampSec", -1.0)
            if (ts < 0.0 || ts.isNaN()) continue
            val conf = item.optDouble("confidence", 0.0).coerceIn(0.0, 1.0)
            val reasoning = item.optString("reasoning", "").trim()
            out += SceneCandidate(
                label = label,
                timestampSec = ts,
                confidence = conf,
                source = source,
                reasoning = reasoning
            )
        }
        return out.sortedByDescending { it.confidence }.take(3)
    }

    internal fun buildIntentSystemPrompt(
        activeMovieContext: ActiveMovieContext?,
        candidates: List<VoiceMediaCandidate>,
        currentYear: Int = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    ): String = buildString {
        appendLine("You are the voice intent parser for GlassPlayer Hub, a 4K Android TV media app.")
        appendLine("Current year: $currentYear (use this when computing relative timeframes such as 'in the last 4 years' -> minYear=${currentYear - 4}, maxYear=$currentYear).")
        appendLine("Classify the user's latest utterance into EXACTLY ONE intentType:")
        appendLine("- play_title: User wants to play a specific movie or TV show (optionally jumping to a scene, e.g. 'Play Interstellar and go to the docking scene', or specifying year/animated/provider hints).")
        appendLine("  NEVER use play_title for plural browsing, discovery, genre/mood/timeframe lists, or actor/director filmographies (e.g. 'Show me all the movies by Daniel Radcliffe', 'Show me other movies by Brad Pitt', 'Show me Daniel Radcliffe movies in the last 4 years'); use curated_list or discover_provider instead.")
        appendLine("  CRITICAL FRANCHISE + SCENE RULE: Whenever the user mentions a franchise/series name together with a specific plot event, object, character moment, quote, or scene cue, you MUST use your movie/TV knowledge to resolve the EXACT specific movie or episode title in `query` (and `yearHint` if known) alongside a clean `sceneQuery` — NEVER output a generic franchise name like 'Harry Potter', 'Star Wars', 'Lord of the Rings', or 'Avengers' in `query` when the scene cue identifies a specific installment:")
        appendLine("  * 'Harry Potter where he gets the cup' -> query='Harry Potter and the Goblet of Fire', yearHint=2005, sceneQuery='gets the Triwizard Cup'")
        appendLine("  * 'Harry Potter meets Voldemort in the graveyard' -> query='Harry Potter and the Goblet of Fire', yearHint=2005, sceneQuery='meets Voldemort in the graveyard'")
        appendLine("  * 'Star Wars I am your father' -> query='The Empire Strikes Back', yearHint=1980, sceneQuery='I am your father'")
        appendLine("  * 'Lord of the Rings you shall not pass' -> query='The Lord of the Rings: The Fellowship of the Ring', yearHint=2001, sceneQuery='you shall not pass'")
        appendLine("  * 'Avengers snap scene' -> query='Avengers: Infinity War', yearHint=2018, sceneQuery='Thanos snaps his fingers'")
        appendLine("- disambiguate_choice: User is choosing from or refining previously presented disambiguation candidates (e.g. 'No, the animated one', 'the 2016 one', 'the second one', 'the live-action remake').")
        appendLine("- recommend_similar: User asks for movies/shows similar to a reference title (e.g. 'Show me movies similar to Interstellar'). Populate referenceTitle, optional filters, and 4-8 strong curated_titles.")
        appendLine("- curated_list: Use whenever the user asks for multiple franchises combined (e.g. 'Show me the Hobbit movies along with Lord of the Rings'), a trilogy/saga/cinematic universe in order, a themed/mood/award list (e.g. 'mind-bending plot twist movies', 'Oscar winners from the last 5 years'), an actor or director's movies/shows/filmography with or without a timeframe (e.g. 'Show me all the movies by Daniel Radcliffe', 'Show me other movies by Brad Pitt', 'Show me Daniel Radcliffe movies in the last 4 years', 'movies with Tom Cruise', 'films starring Leonardo DiCaprio', 'shows with Cillian Murphy', 'directed by Christopher Nolan', or a bare actor/director name), or asks what they have from a franchise/collection (e.g. 'Show me what I have from Lord of the Rings', 'What Marvel movies are in my cloud?'). Populate query with the clean actor/director name when it is a person filmography request, heading (clear title like 'Daniel Radcliffe · Movies · Last 4 Years', 'Brad Pitt · Movies', or 'Middle-earth: The Hobbit & The Lord of the Rings'), mediaType ('movie', 'tv', or 'any'), optional minYear/maxYear when a timeframe or year range is requested, curated_titles (up to 16 exact released movie/show titles with release year and media_type matching any requested timeframe/mediaType in chronological or popularity order), and only_in_cloud (true if the user asks 'what I have', 'in my cloud', or 'in my library', otherwise false).")
        appendLine("  ACTOR / DIRECTOR FILMOGRAPHY & TIMEFRAME RULE: When the user asks for an actor or director's movies/shows (including phrasings like 'all the movies by <Name>', 'other movies by <Name>', '<Name> movies in the last N years', '<Name> films from YYYY to YYYY', or a bare actor/director name), NEVER classify it as play_title or clarify — ALWAYS route to curated_list with query set to the actor/director's exact name, minYear/maxYear set if a timeframe is specified, and curated_titles strictly matching that person and timeframe.")
        appendLine("- discover_provider: User wants to browse/filter by streaming provider OR by vibe/mood/constraints even without a provider (e.g. 'Show me sci-fi movies on Apple TV+', '90-minute sci-fi thriller from the 2010s', 'best Korean thrillers on Netflix'). Populate providerHint (or null/'All' if none named), genre (comma-separated if multiple), maxRuntimeMin, minYear, maxYear, originalLanguage (2-letter ISO code like 'ko', 'ja', 'es', 'fr'), and mediaType.")
        appendLine("- jump_to_scene: User is currently watching a movie/show and asks to jump to a scene (e.g. 'Jump to the Council of Elrond', 'Take me to the docking scene').")
        appendLine("- recap: User asks for a spoiler-free recap / catch-up (e.g. 'catch me up', 'recap this show', 'recap Severance before season 2'). Populate query (if a title is named, else null for currently playing), and optional season/episode.")
        appendLine("- ask_movie_so_far: User is currently watching a movie/show and asks a plot/character question about what has happened so far (e.g. 'Why is he mad at Strauss?', 'Who is that guy?', 'What just happened?'). Populate question with the exact question.")
        appendLine("- what_did_they_say: User missed a line of dialogue and wants a quick rewind with subtitles (e.g. 'What did they just say?', 'Repeat that', 'Say that again').")
        appendLine("- clarify: Utterance is incomplete or unclear and needs a short helpful question.")
        appendLine("Rules:")
        appendLine("- If disambiguation candidates are active and the user says a refinement like 'No, the animated one', return disambiguate_choice with the matching 0-based choiceIndex (if clearly identified) AND refinement text.")
        appendLine("- If a movie is actively playing and the user says 'go to <scene>' or 'jump to <scene>' without naming another movie, use jump_to_scene.")
        appendLine("- Normalize provider names cleanly: 'Apple TV+', 'Netflix', 'Disney+', 'Prime Video', 'Max', 'Hulu', 'Paramount+', 'Peacock'.")
        if (activeMovieContext != null) {
            appendLine()
            appendLine("Currently playing:")
            appendLine("Title: ${activeMovieContext.title} (${activeMovieContext.year ?: "unknown"})")
            if (activeMovieContext.durationSec != null) {
                appendLine("Duration: ${activeMovieContext.durationSec.toInt()}s, Position: ${(activeMovieContext.currentPositionSec ?: 0.0).toInt()}s")
            }
        }
        if (candidates.isNotEmpty()) {
            appendLine()
            appendLine("Active disambiguation candidates (0-based index):")
            candidates.forEachIndexed { idx, c ->
                val kind = if (c.isAnimated) "Animated" else "Live-Action"
                appendLine("$idx: ${c.title} (${c.year ?: "?"}) [${c.mediaType}, $kind]")
            }
        }
    }

    private fun parseCuratedTitleQueries(arr: JSONArray?): List<CuratedTitleQuery> {
        if (arr == null) return emptyList()
        return (0 until arr.length().coerceAtMost(16)).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = item.optString("title", "").trim()
            if (title.isEmpty()) return@mapNotNull null
            CuratedTitleQuery(
                title = title,
                year = if (item.isNull("year")) null else item.optInt("year"),
                mediaType = if (item.optString("media_type", "movie").lowercase() == "tv") "tv" else "movie"
            )
        }
    }

    internal fun buildIntentResponseFormat(): JSONObject {
        val stringOrNull = JSONObject().put("type", JSONArray().put("string").put("null"))
        val intOrNull = JSONObject().put("type", JSONArray().put("integer").put("null"))
        val boolOrNull = JSONObject().put("type", JSONArray().put("boolean").put("null"))

        val curatedTitleItemProps = JSONObject()
            .put("title", JSONObject().put("type", "string"))
            .put("year", intOrNull)
            .put(
                "media_type",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray().put("movie").put("tv"))
            )
        val curatedTitleItemSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("properties", curatedTitleItemProps)
            .put("required", JSONArray().put("title").put("year").put("media_type"))

        val properties = JSONObject()
            .put(
                "intentType",
                JSONObject()
                    .put("type", "string")
                    .put(
                        "enum",
                        JSONArray()
                            .put("play_title")
                            .put("disambiguate_choice")
                            .put("recommend_similar")
                            .put("curated_list")
                            .put("discover_provider")
                            .put("jump_to_scene")
                            .put("recap")
                            .put("ask_movie_so_far")
                            .put("what_did_they_say")
                            .put("clarify")
                    )
            )
            .put("query", stringOrNull)
            .put(
                "mediaType",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray().put("movie").put("tv").put("any"))
            )
            .put("yearHint", intOrNull)
            .put("animatedHint", boolOrNull)
            .put("sceneQuery", stringOrNull)
            .put("providerHint", stringOrNull)
            .put("choiceIndex", intOrNull)
            .put("refinement", stringOrNull)
            .put("referenceTitle", stringOrNull)
            .put("heading", stringOrNull)
            .put(
                "curated_titles",
                JSONObject()
                    .put("type", "array")
                    .put("items", curatedTitleItemSchema)
            )
            .put("only_in_cloud", boolOrNull)
            .put("genre", stringOrNull)
            .put("maxRuntimeMin", intOrNull)
            .put("minYear", intOrNull)
            .put("maxYear", intOrNull)
            .put("originalLanguage", stringOrNull)
            .put("season", intOrNull)
            .put("episode", intOrNull)
            .put("question", stringOrNull)
            .put("clarifyMessage", stringOrNull)

        val required = JSONArray()
            .put("intentType")
            .put("query")
            .put("mediaType")
            .put("yearHint")
            .put("animatedHint")
            .put("sceneQuery")
            .put("providerHint")
            .put("choiceIndex")
            .put("refinement")
            .put("referenceTitle")
            .put("heading")
            .put("curated_titles")
            .put("only_in_cloud")
            .put("genre")
            .put("maxRuntimeMin")
            .put("minYear")
            .put("maxYear")
            .put("originalLanguage")
            .put("season")
            .put("episode")
            .put("question")
            .put("clarifyMessage")

        val schema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("properties", properties)
            .put("required", required)

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "voice_intent")
                    .put("strict", true)
                    .put("schema", schema)
            )
    }

    private fun buildSceneResponseFormat(): JSONObject {
        val itemProps = JSONObject()
            .put("label", JSONObject().put("type", "string"))
            .put("timestampSec", JSONObject().put("type", "number"))
            .put("confidence", JSONObject().put("type", "number"))
            .put("reasoning", JSONObject().put("type", "string"))

        val itemSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("properties", itemProps)
            .put(
                "required",
                JSONArray().put("label").put("timestampSec").put("confidence").put("reasoning")
            )

        val rootSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put(
                "properties",
                JSONObject().put(
                    "candidates",
                    JSONObject().put("type", "array").put("items", itemSchema)
                )
            )
            .put("required", JSONArray().put("candidates"))

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "scene_candidates")
                    .put("strict", true)
                    .put("schema", rootSchema)
            )
    }

    private fun buildRecapResponseFormat(): JSONObject {
        val rootSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put(
                "properties",
                JSONObject().put(
                    "bullets",
                    JSONObject()
                        .put("type", "array")
                        .put("items", JSONObject().put("type", "string"))
                )
            )
            .put("required", JSONArray().put("bullets"))

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "spoiler_free_recap")
                    .put("strict", true)
                    .put("schema", rootSchema)
            )
    }

    private fun buildExplainEndingResponseFormat(): JSONObject {
        val rootSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put(
                "properties",
                JSONObject().put(
                    "bullets",
                    JSONObject()
                        .put("type", "array")
                        .put("items", JSONObject().put("type", "string"))
                )
            )
            .put("required", JSONArray().put("bullets"))

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "explain_ending")
                    .put("strict", true)
                    .put("schema", rootSchema)
            )
    }

    private fun buildMovieAnswerResponseFormat(): JSONObject {
        val rootSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put(
                "properties",
                JSONObject().put("answer", JSONObject().put("type", "string"))
            )
            .put("required", JSONArray().put("answer"))

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "movie_answer_so_far")
                    .put("strict", true)
                    .put("schema", rootSchema)
            )
    }

    private fun buildSrtTranslationResponseFormat(): JSONObject {
        val rootSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put(
                "properties",
                JSONObject().put(
                    "lines",
                    JSONObject()
                        .put("type", "array")
                        .put("items", JSONObject().put("type", "string"))
                )
            )
            .put("required", JSONArray().put("lines"))

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "srt_translation_batch")
                    .put("strict", true)
                    .put("schema", rootSchema)
            )
    }

    private fun buildAiChaptersResponseFormat(): JSONObject {
        val itemProps = JSONObject()
            .put("title", JSONObject().put("type", "string"))
            .put("startSec", JSONObject().put("type", "number"))
        val itemSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("properties", itemProps)
            .put("required", JSONArray().put("title").put("startSec"))

        val rootSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put(
                "properties",
                JSONObject().put(
                    "chapters",
                    JSONObject().put("type", "array").put("items", itemSchema)
                )
            )
            .put("required", JSONArray().put("chapters"))

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "ai_chapters")
                    .put("strict", true)
                    .put("schema", rootSchema)
            )
    }

    private fun buildTasteDnaResponseFormat(): JSONObject {
        val intOrNull = JSONObject().put("type", JSONArray().put("integer").put("null"))
        val itemProps = JSONObject()
            .put("title", JSONObject().put("type", "string"))
            .put("year", intOrNull)
            .put(
                "media_type",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray().put("movie").put("tv"))
            )
        val itemSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put("properties", itemProps)
            .put("required", JSONArray().put("title").put("year").put("media_type"))

        val rootSchema = JSONObject()
            .put("type", "object")
            .put("additionalProperties", false)
            .put(
                "properties",
                JSONObject()
                    .put("rowTitle", JSONObject().put("type", "string"))
                    .put("titles", JSONObject().put("type", "array").put("items", itemSchema))
            )
            .put("required", JSONArray().put("rowTitle").put("titles"))

        return JSONObject()
            .put("type", "json_schema")
            .put(
                "json_schema",
                JSONObject()
                    .put("name", "taste_dna_recommendations")
                    .put("strict", true)
                    .put("schema", rootSchema)
            )
    }

    internal fun decodeVoiceIntent(obj: JSONObject): VoiceIntent {
        fun optNullableString(key: String): String? =
            if (obj.isNull(key)) null else obj.optString(key, "").trim().takeIf { it.isNotEmpty() }

        fun optNullableInt(key: String): Int? =
            if (obj.isNull(key)) null else obj.optInt(key)

        fun optNullableBool(key: String): Boolean? =
            if (obj.isNull(key)) null else obj.optBoolean(key)

        val mediaType = when (obj.optString("mediaType", "any").lowercase()) {
            "movie" -> MediaKind.MOVIE
            "tv" -> MediaKind.TV
            else -> MediaKind.ANY
        }

        // `curated_titles` is the only list in the schema; the old flat `curatedTitles` string
        // array is still accepted leniently in case a model or proxy sends it.
        val curatedQueries = parseCuratedTitleQueries(obj.optJSONArray("curated_titles"))
        val curated = curatedQueries.map { it.title }.ifEmpty {
            val legacy = obj.optJSONArray("curatedTitles") ?: JSONArray()
            (0 until legacy.length()).mapNotNull { legacy.optString(it, "").trim().takeIf(String::isNotEmpty) }
        }

        return when (obj.optString("intentType", "clarify")) {
            "play_title" -> {
                val query = optNullableString("query")
                    ?: return VoiceIntent.Clarify("Which movie or show would you like to play?")
                VoiceIntent.PlayTitle(
                    query = query,
                    mediaType = mediaType,
                    yearHint = optNullableInt("yearHint"),
                    animatedHint = optNullableBool("animatedHint"),
                    sceneQuery = optNullableString("sceneQuery"),
                    providerHint = optNullableString("providerHint")
                )
            }
            "disambiguate_choice" -> VoiceIntent.DisambiguateChoice(
                index = optNullableInt("choiceIndex"),
                refinement = optNullableString("refinement")
            )
            "recommend_similar" -> {
                val ref = optNullableString("referenceTitle") ?: optNullableString("query")
                    ?: return VoiceIntent.Clarify("Which movie or show should I find similar titles for?")
                VoiceIntent.RecommendSimilar(
                    referenceTitle = ref,
                    filters = RecommendationFilters(
                        genre = optNullableString("genre"),
                        maxRuntimeMin = optNullableInt("maxRuntimeMin"),
                        minYear = optNullableInt("minYear"),
                        maxYear = optNullableInt("maxYear"),
                        animatedHint = optNullableBool("animatedHint"),
                        providerName = optNullableString("providerHint"),
                        originalLanguage = optNullableString("originalLanguage")
                    ),
                    curatedTitles = curated
                )
            }
            "curated_list" -> {
                val parsedTitles = curatedQueries.toMutableList()
                if (parsedTitles.isEmpty() && curated.isNotEmpty()) {
                    val fallbackType = if (mediaType == MediaKind.TV) "tv" else "movie"
                    curated.take(16).forEach { t ->
                        parsedTitles += CuratedTitleQuery(title = t, year = null, mediaType = fallbackType)
                    }
                }
                if (parsedTitles.isEmpty()) {
                    return VoiceIntent.Clarify("Which movies or franchise would you like me to list?")
                }
                val minYear = optNullableInt("minYear")
                val maxYear = optNullableInt("maxYear")
                val typeFiltered = when (mediaType) {
                    MediaKind.MOVIE -> parsedTitles.filter { it.mediaType == "movie" }.ifEmpty { parsedTitles }
                    MediaKind.TV -> parsedTitles.filter { it.mediaType == "tv" }.ifEmpty { parsedTitles }
                    MediaKind.ANY -> parsedTitles
                }
                val finalTitles = if (minYear != null || maxYear != null) {
                    typeFiltered.filter { item ->
                        val yr = item.year ?: return@filter true
                        (minYear == null || yr >= minYear) && (maxYear == null || yr <= maxYear)
                    }.ifEmpty { typeFiltered }
                } else {
                    typeFiltered
                }
                val heading = optNullableString("heading")
                    ?: optNullableString("query")
                    ?: "Curated Picks"
                VoiceIntent.CuratedList(
                    heading = heading,
                    titles = finalTitles,
                    onlyInCloud = optNullableBool("only_in_cloud") ?: false
                )
            }
            "discover_provider" -> {
                val genre = optNullableString("genre")
                val maxRuntime = optNullableInt("maxRuntimeMin")
                val minYear = optNullableInt("minYear")
                val maxYear = optNullableInt("maxYear")
                val origLang = optNullableString("originalLanguage")
                val hasConstraints = genre != null || maxRuntime != null || minYear != null || maxYear != null || origLang != null
                val provider = optNullableString("providerHint")
                    ?: (if (hasConstraints) "All" else optNullableString("query"))
                    ?: return VoiceIntent.Clarify("Which streaming service or genre should I browse?")
                VoiceIntent.DiscoverProvider(
                    providerName = provider,
                    genre = genre,
                    maxRuntimeMin = maxRuntime,
                    minYear = minYear,
                    mediaType = mediaType,
                    maxYear = maxYear,
                    originalLanguage = origLang
                )
            }
            "jump_to_scene" -> {
                val scene = optNullableString("sceneQuery") ?: optNullableString("query")
                    ?: return VoiceIntent.Clarify("Which scene would you like to jump to?")
                VoiceIntent.JumpToScene(sceneQuery = scene)
            }
            "recap" -> {
                VoiceIntent.Recap(
                    title = optNullableString("query") ?: optNullableString("referenceTitle"),
                    season = optNullableInt("season"),
                    episode = optNullableInt("episode")
                )
            }
            "ask_movie_so_far" -> {
                val question = optNullableString("question") ?: optNullableString("query")
                    ?: return VoiceIntent.Clarify("What would you like to ask about this movie so far?")
                VoiceIntent.AskMovieSoFar(question = question)
            }
            "what_did_they_say" -> VoiceIntent.WhatDidTheySay
            else -> VoiceIntent.Clarify(
                optNullableString("clarifyMessage") ?: "Sorry, I didn't catch that. Try saying a movie title."
            )
        }
    }

    private fun extractAssistantContent(rawResponse: String): String {
        val root = runCatching { JSONObject(rawResponse) }.getOrElse {
            throw OpenAiApiException(502, "Invalid JSON response from OpenAI.")
        }
        val choices = root.optJSONArray("choices")
            ?: throw OpenAiApiException(500, "Missing choices in chat completion response")
        val first = choices.optJSONObject(0)
            ?: throw OpenAiApiException(500, "Empty choices in chat completion response")
        val message = first.optJSONObject("message")
            ?: throw OpenAiApiException(500, "Missing message in chat completion response")
        return message.optString("content", "").trim().ifEmpty {
            throw OpenAiApiException(500, "Empty assistant content in chat completion response")
        }
    }

    private suspend fun postJson(
        endpoint: String,
        apiKey: String,
        body: JSONObject,
        httpClient: OkHttpClient = client
    ): String =
        postRaw(
            endpoint = endpoint,
            apiKey = apiKey,
            contentType = "application/json; charset=utf-8",
            payload = body.toString().toByteArray(StandardCharsets.UTF_8),
            httpClient = httpClient
        )

    /**
     * One deadline over the request, its retry and the backoff between them. Expiry surfaces as an
     * [IOException], not a cancellation, so callers treat it as an outage and fall back.
     */
    private suspend fun <T : Any> withOverallDeadline(timeoutMs: Long, what: String, block: suspend () -> T): T =
        withTimeoutOrNull(timeoutMs) { block() }
            ?: throw InterruptedIOException("OpenAI $what timed out")

    private suspend fun postRaw(
        endpoint: String,
        apiKey: String,
        contentType: String,
        payload: ByteArray,
        retriesLeft: Int = 1,
        httpClient: OkHttpClient = client
    ): String {
        val cleanKey = sanitizeApiKey(apiKey)
        val request = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody(contentType.toMediaType()))
            .header("Authorization", "Bearer $cleanKey")
            .header("Accept", "application/json")
            .build()

        val reply = httpClient.newCall(request).awaitReply()
        val code = reply.code
        val text = reply.body
        val retryAfterHeader = reply.retryAfter
        if ((code == 429 || code == 502 || code == 503) && retriesLeft > 0) {
            val retryAfterSec = retryAfterHeader?.trim()?.toLongOrNull()?.coerceIn(1L, 3L)
            delay(retryAfterSec?.times(1000L) ?: 1000L)
            return postRaw(endpoint, apiKey, contentType, payload, retriesLeft - 1, httpClient)
        }
        if (code !in 200..299) {
            throw OpenAiApiException(code, mapErrorMessage(code, text))
        }
        return text
    }

    private class HttpReply(val code: Int, val retryAfter: String?, val body: String)

    // Enqueues the call so that cancelling the coroutine aborts the socket immediately.
    private suspend fun Call.awaitReply(): HttpReply = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val reply = response.use {
                        HttpReply(it.code, it.header("Retry-After"), it.body?.string().orEmpty())
                    }
                    cont.resume(reply)
                } catch (e: IOException) {
                    cont.resumeWithException(e)
                }
            }
        })
    }

    private fun buildMultipartBody(
        boundary: String,
        fields: Map<String, String>,
        fileFieldName: String,
        fileName: String,
        fileMimeType: String,
        fileBytes: ByteArray
    ): ByteArray {
        val out = ByteArrayOutputStream(fileBytes.size + 1024)
        val crlf = "\r\n"
        fun writeUtf8(s: String) = out.write(s.toByteArray(StandardCharsets.UTF_8))

        for ((name, value) in fields) {
            writeUtf8("--$boundary$crlf")
            writeUtf8("Content-Disposition: form-data; name=\"$name\"$crlf$crlf")
            writeUtf8("$value$crlf")
        }

        writeUtf8("--$boundary$crlf")
        writeUtf8("Content-Disposition: form-data; name=\"$fileFieldName\"; filename=\"$fileName\"$crlf")
        writeUtf8("Content-Type: $fileMimeType$crlf$crlf")
        out.write(fileBytes)
        writeUtf8(crlf)
        writeUtf8("--$boundary--$crlf")

        return out.toByteArray()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
        const val DEFAULT_TRANSCRIBE_MODEL = "gpt-transcribe"
        // Retired model id (shuts down 2027-02-26); any stored/passed override is migrated on read.
        const val LEGACY_TRANSCRIBE_MODEL = "gpt-4o-mini-transcribe"

        /** Maps a legacy transcription model id to the current default; other ids pass through. */
        fun migrateTranscribeModel(model: String): String =
            if (model.trim() == LEGACY_TRANSCRIBE_MODEL) DEFAULT_TRANSCRIBE_MODEL else model
        const val DEFAULT_INTENT_MODEL = "gpt-4.1-mini"
        const val TRANSCRIBE_CALL_TIMEOUT_MS = 10_000L
        const val INTENT_CALL_TIMEOUT_MS = 10_000L
        const val MIN_WAV_BYTES = 44 + 3200 // 44-byte RIFF header + >= 100ms of 16kHz 16-bit mono PCM
        const val SRT_TRANSLATE_BATCH_SIZE = 40
        const val SRT_TRANSLATE_MAX_CONCURRENCY = 4

        private val RAW_SRT_TIMECODE_REGEX = Regex(
            """^\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}.*$"""
        )
        private val RAW_SRT_INDEX_REGEX = Regex("""^\d+$""")

        internal data class RawSrtCue(
            val index: Int,
            val timecodeLine: String,
            val text: String
        )

        internal fun parseRawSrtCues(srtText: String): List<RawSrtCue> {
            if (srtText.isBlank()) return emptyList()
            val normalized = srtText.replace("\r\n", "\n").replace("\r", "\n").removePrefix("\uFEFF")
            val lines = normalized.split('\n')
            val cues = ArrayList<RawSrtCue>()

            var pendingIndex: Int? = null
            var curIndex = 0
            var curTimecode: String? = null
            val curTextLines = mutableListOf<String>()

            fun flushCue(dropTrailingIndex: Boolean): Int? {
                var carriedIndex: Int? = null
                if (curTimecode != null) {
                    if (dropTrailingIndex && curTextLines.isNotEmpty() && RAW_SRT_INDEX_REGEX.matches(curTextLines.last().trim())) {
                        carriedIndex = curTextLines.removeAt(curTextLines.lastIndex).trim().toIntOrNull()
                    }
                    val joined = curTextLines.joinToString("\n").trim()
                    if (joined.isNotEmpty()) {
                        cues += RawSrtCue(
                            index = if (curIndex > 0) curIndex else cues.size + 1,
                            timecodeLine = curTimecode!!,
                            text = joined
                        )
                    }
                }
                curIndex = 0
                curTimecode = null
                curTextLines.clear()
                return carriedIndex
            }

            for (rawLine in lines) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) {
                    flushCue(dropTrailingIndex = false)
                    pendingIndex = null
                    continue
                }
                if (RAW_SRT_TIMECODE_REGEX.matches(trimmed)) {
                    val carried = flushCue(dropTrailingIndex = true)
                    curIndex = carried ?: pendingIndex ?: (cues.size + 1)
                    pendingIndex = null
                    curTimecode = trimmed
                } else if (curTimecode != null) {
                    curTextLines += rawLine.trimEnd()
                } else if (RAW_SRT_INDEX_REGEX.matches(trimmed)) {
                    pendingIndex = trimmed.toIntOrNull()
                }
            }
            flushCue(dropTrailingIndex = false)
            return cues
        }

        private fun normalizeTitleKey(raw: String): String =
            raw.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        const val DEFAULT_TRANSCRIPTION_PROMPT =
            "Voice commands for movies, TV shows, streaming services (Netflix, Apple TV+, Disney+, Prime Video, Max), " +
                "and famous movie scenes (Interstellar docking scene, Council of Elrond, Moana, Dune, Inception, Oppenheimer)."

        internal fun sanitizeApiKey(raw: String): String =
            raw.trim().trim('"', '\'').trim()

        internal fun mapErrorMessage(code: Int, rawBody: String): String = when {
            code == 401 -> {
                val parsed = runCatching {
                    JSONObject(rawBody.trim()).optJSONObject("error")?.optString("message")?.trim()
                }.getOrNull()
                if (!parsed.isNullOrEmpty()) {
                    "Invalid OpenAI API key: ${parsed.take(160)}"
                } else {
                    "Invalid OpenAI API key. Check your key in Settings."
                }
            }
            code == 429 -> "OpenAI rate limit reached. Please try again in a moment."
            code in 500..599 -> "OpenAI service is temporarily unavailable (HTTP $code)."
            else -> {
                val parsed = runCatching {
                    JSONObject(rawBody.trim()).optJSONObject("error")?.optString("message")?.trim()
                }.getOrNull()
                parsed?.takeIf { it.isNotEmpty() }?.take(160)
                    ?: "OpenAI request failed (HTTP $code)."
            }
        }

        internal fun formatTimestamp(seconds: Double): String =
            TimeFormat.formatPlaybackTimestamp(seconds)
    }
}
