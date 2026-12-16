package com.glassplayer.tv.hub.voice

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SttFallbackAndTranscribeTest {

    // Accepts connections and never answers, but notices when the peer hangs up.
    private class SilentServer : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val sockets = CopyOnWriteArrayList<Socket>()
        val accepted = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val baseUrl = "http://127.0.0.1:${server.localPort}"

        init {
            Thread {
                runCatching {
                    while (true) {
                        val socket = server.accept()
                        sockets += socket
                        accepted.countDown()
                        Thread { drainUntilClosed(socket) }.apply { isDaemon = true }.start()
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        // EOF or a reset both mean the client closed its end.
        private fun drainUntilClosed(socket: Socket) {
            runCatching {
                val buffer = ByteArray(4096)
                while (socket.getInputStream().read(buffer) >= 0) Unit
            }
            disconnected.countDown()
        }

        override fun close() {
            server.close()
            sockets.forEach { runCatching { it.close() } }
        }
    }

    // Rejects the first request with a slow-to-retry 503, then goes silent.
    private class BusyThenSilentServer : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val sockets = CopyOnWriteArrayList<Socket>()
        val baseUrl = "http://127.0.0.1:${server.localPort}"

        init {
            Thread {
                runCatching {
                    val first = server.accept()
                    sockets += first
                    first.getOutputStream().apply {
                        write(
                            "HTTP/1.1 503 Busy\r\nRetry-After: 3\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                .toByteArray()
                        )
                        flush()
                    }
                    while (true) sockets += server.accept()
                }
            }.apply { isDaemon = true }.start()
        }

        override fun close() {
            server.close()
            sockets.forEach { runCatching { it.close() } }
        }
    }

    private val wav = ByteArray(OpenAiVoiceClient.MIN_WAV_BYTES + 100)

    private fun apiError(code: Int) = OpenAiVoiceClient.OpenAiApiException(code, "x")

    @Test
    fun fallbackPolicy_coversOutagesAuthAndQuotaOnly() {
        listOf(401, 403, 429, 500, 502, 503, 599).forEach {
            assertTrue("HTTP $it", shouldFallbackToSystemRecognizer(apiError(it)))
        }
        listOf(400, 404, 413, 415).forEach {
            assertFalse("HTTP $it", shouldFallbackToSystemRecognizer(apiError(it)))
        }
        assertTrue(shouldFallbackToSystemRecognizer(IOException("reset")))
        assertTrue(shouldFallbackToSystemRecognizer(SocketTimeoutException()))
        assertTrue(shouldFallbackToSystemRecognizer(UnknownHostException()))
        assertFalse(shouldFallbackToSystemRecognizer(IllegalArgumentException("too short")))
        assertFalse(shouldFallbackToSystemRecognizer(CancellationException()))
    }

    @Test
    fun runSpeechToText_mapsOutcomesAndRethrowsCancellation() = runBlocking {
        assertEquals(SttOutcome.Transcript("play dune"), runSpeechToText { "play dune" })
        assertTrue(runSpeechToText { throw apiError(429) } is SttOutcome.UseSystemRecognizer)
        assertTrue(runSpeechToText { throw apiError(400) } is SttOutcome.Failed)

        val thrown = runCatching { runSpeechToText { throw CancellationException("dismissed") } }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
    }

    @Test
    fun transcribeAudio_hitsCallTimeoutAndQualifiesForFallback() = runBlocking {
        SilentServer().use { server ->
            val client = OpenAiVoiceClient(
                apiKeyProvider = { "sk-test" },
                baseUrl = server.baseUrl,
                transcribeCallTimeoutMs = 300L
            )
            val outcome = withTimeout(5_000) { runSpeechToText { client.transcribeAudio(wav) } }
            assertTrue(outcome is SttOutcome.UseSystemRecognizer)
        }
    }

    @Test
    fun transcribeAudio_isCancellableWhileServerIsSilent() = runBlocking {
        SilentServer().use { server ->
            val client = OpenAiVoiceClient(apiKeyProvider = { "sk-test" }, baseUrl = server.baseUrl)
            var outcome: SttOutcome? = null
            val job = launch(Dispatchers.IO) { outcome = runSpeechToText { client.transcribeAudio(wav) } }
            assertTrue(server.accepted.await(5, TimeUnit.SECONDS))
            // Well under the 10 s call timeout: only real socket cancellation can satisfy this.
            withTimeout(3_000) { job.cancelAndJoin() }
            assertNull(outcome)
            assertTrue("socket left open after cancel", server.disconnected.await(3, TimeUnit.SECONDS))
        }
    }

    @Test
    fun transcribeAudio_oneDeadlineCoversTheRetryAndItsBackoff() = runBlocking {
        BusyThenSilentServer().use { server ->
            val client = OpenAiVoiceClient(
                apiKeyProvider = { "sk-test" },
                baseUrl = server.baseUrl,
                transcribeCallTimeoutMs = 1_000L
            )
            val startNs = System.nanoTime()
            val outcome = withTimeout(10_000) { runSpeechToText { client.transcribeAudio(wav) } }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            assertTrue(outcome is SttOutcome.UseSystemRecognizer)
            assertTrue("took $elapsedMs ms", elapsedMs < 2_500L)
        }
    }

    @Test
    fun parseIntent_givesUpOnASilentServer() = runBlocking {
        SilentServer().use { server ->
            val client = OpenAiVoiceClient(
                apiKeyProvider = { "sk-test" },
                baseUrl = server.baseUrl,
                intentCallTimeoutMs = 300L
            )
            val error = withTimeout(5_000) {
                runCatching { client.parseIntent("play dune", emptyList(), null) }.exceptionOrNull()
            }
            assertTrue("was $error", error is IOException)
        }
    }

    @Test
    fun schema_hasOneCuratedListAndRecommendSimilarStillReadsTitles() {
        val client = OpenAiVoiceClient(apiKeyProvider = { "sk-test" })
        val props = client.buildIntentResponseFormat()
            .getJSONObject("json_schema").getJSONObject("schema").getJSONObject("properties")
        assertFalse(props.has("curatedTitles"))
        assertTrue(props.has("curated_titles"))

        val decoded = client.decodeVoiceIntent(
            JSONObject()
                .put("intentType", "recommend_similar")
                .put("referenceTitle", "Interstellar")
                .put(
                    "curated_titles",
                    JSONArray()
                        .put(JSONObject().put("title", "Arrival").put("year", 2016).put("media_type", "movie"))
                        .put(JSONObject().put("title", "Contact").put("year", JSONObject.NULL).put("media_type", "movie"))
                )
        ) as VoiceIntent.RecommendSimilar
        assertEquals(listOf("Arrival", "Contact"), decoded.curatedTitles)
    }
}
