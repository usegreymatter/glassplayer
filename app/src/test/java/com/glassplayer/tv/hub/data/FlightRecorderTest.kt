package com.glassplayer.tv.hub.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class FlightRecorderTest {

    @Before
    fun setUp() {
        FlightRecorder.resetForTesting()
    }

    @After
    fun tearDown() {
        FlightRecorder.resetForTesting()
    }

    @Test
    fun redactStripsSecretsAndUrlPathsWhileKeepingHost() {
        val raw = "Failed GET https://user:pass@comet.elfhosted.com/realdebrid=SECRETKEY1234567890/stream/movie/tt123.json?api_key=MY_SECRET_KEY " +
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.supersecret.sig sk-proj1234567890abcdef token=abcdef12345678901234567890123456"
        val redacted = FlightRecorder.redact(raw)

        assertTrue("Expected hostname to be preserved: $redacted", redacted.contains("https://comet.elfhosted.com/[redacted]"))
        assertFalse("Must not leak userinfo", redacted.contains("user:pass"))
        assertFalse("Must not leak embedded Debrid key", redacted.contains("SECRETKEY1234567890"))
        assertFalse("Must not leak query api_key", redacted.contains("MY_SECRET_KEY"))
        assertFalse("Must not leak Bearer JWT", redacted.contains("eyJhbGci"))
        assertFalse("Must not leak OpenAI key", redacted.contains("sk-proj1234567890abcdef"))
        assertFalse("Must not leak token value", redacted.contains("abcdef12345678901234567890123456"))
    }

    @Test
    fun redactStripsJsonQuotedSecrets() {
        // Values are deliberately short so only the JSON rule (not the long-token rule) can catch them.
        val cases = listOf(
            """{"apikey":"abc123XY"}""",
            """{"api_key": "abc123XY"}""",
            """{"token":"abc123XY"}""",
            """{"access_token" : "abc123XY"}""",
            """{"client_secret":"abc123XY"}""",
            """{"password":"abc\"123XY"}""",
            """{"openAiKey":"abc123XY"}""",
            """{"tmdbKey":"abc123XY"}""",
            """{"Authorization":"Bearer abc123XY"}""",
            """{"Authorization":"Basic abc123XY"}""",
            """body={\"apikey\":\"abc123XY\"}""",
            """{"apikey":"abc123XY"""
        )
        for (raw in cases) {
            val redacted = FlightRecorder.redact(raw)
            assertFalse("Leaked from $raw -> $redacted", redacted.contains("123XY"))
            assertTrue("Expected marker for $raw -> $redacted", redacted.contains("[redacted]"))
        }
    }

    @Test
    fun redactLeavesOrdinaryJsonAlone() {
        val harmless = listOf(
            """{"title":"The Secret Garden","year":2020}""",
            """{"monkey":"banana","turkey":"club"}""",
            """{"maxTokens":"800","status":"ready"}""",
            """{"apikey":"","token":null}""",
            """{"error":"token expired for user"}"""
        )
        for (raw in harmless) {
            assertEquals(raw, FlightRecorder.redact(raw))
        }
    }

    @Test
    fun ringBufferBoundsAtMaxEntries() {
        for (i in 1..(FlightRecorder.MAX_ENTRIES + 40)) {
            FlightRecorder.stream("event_$i", "idx=$i")
        }
        val snap = FlightRecorder.snapshot()
        assertEquals(FlightRecorder.MAX_ENTRIES, snap.size)
        assertEquals("event_41", snap.first().event)
        assertEquals("event_${FlightRecorder.MAX_ENTRIES + 40}", snap.last().event)
    }

    @Test
    fun persistsAndReloadsAcrossInit() {
        val tempFile = File.createTempFile("flight_recorder_test", ".log")
        try {
            FlightRecorder.init(tempFile, appVersion = "8.8.0", deviceSummary = "TestTV", installCrashHandler = false)
            FlightRecorder.playback("first_frame", "engine=Media3 ttff=1240ms title=Dune")
            FlightRecorder.error(FlightRecorder.Category.STREAM, "addon_failed", "source=Comet timeout")
            FlightRecorder.flushBlocking()

            FlightRecorder.resetForTesting()
            assertEquals(0, FlightRecorder.snapshot().size)

            FlightRecorder.init(tempFile, appVersion = "8.8.0", deviceSummary = "TestTV", installCrashHandler = false)
            val snap = FlightRecorder.snapshot()
            assertEquals(2, snap.size)
            assertEquals("first_frame", snap[0].event)
            assertEquals("addon_failed", snap[1].event)

            val summary = FlightRecorder.summary()
            assertEquals(1240L, summary.lastTtffMs)
            assertEquals("Media3", summary.lastEngine)
            assertEquals(1, summary.errorCount)
            assertTrue(FlightRecorder.exportText().contains("Version: 8.8.0"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun lanServerGatesAndServesDiagnosticsEndpoints() {
        FlightRecorder.playback("first_frame", "engine=MPV ttff=980ms title=Interstellar")
        val fakeStore = object : CredentialStore {
            override fun getCredentials() = HubCredentials()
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

        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = fakeStore, port = 0, requireSessionToken = true)
        server.start()
        try {
            val base = "http://127.0.0.1:${server.boundPort}"

            // Unauthenticated /diagnostics and /api/diagnostics must be blocked
            val unauthHtml = (URL("$base/diagnostics").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
            }
            assertEquals(401, unauthHtml.responseCode)

            val unauthApi = (URL("$base/api/diagnostics.txt").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
            }
            assertEquals(403, unauthApi.responseCode)

            // Authenticated GET /api/diagnostics.txt returns plain text flight log
            val authTxt = (URL("$base/api/diagnostics.txt").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("X-GlassPlayer-Token", server.sessionToken)
            }
            assertEquals(200, authTxt.responseCode)
            val body = authTxt.inputStream.bufferedReader().readText()
            assertTrue(body.contains("GlassPlayer Flight Recorder"))
            assertTrue(body.contains("engine=MPV ttff=980ms"))

            // Authenticated POST /api/diagnostics/clear clears log
            val clearConn = (URL("$base/api/diagnostics/clear").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("X-GlassPlayer-Token", server.sessionToken)
                doOutput = true
                outputStream.use { it.write(ByteArray(0)) }
            }
            assertEquals(200, clearConn.responseCode)
            assertEquals(0, FlightRecorder.snapshot().size)
        } finally {
            server.stop()
        }
    }

    @Test
    fun clearDoesNotBlockOnInFlightDiskLoadAndPreventsStaleResurrection() {
        val tempFile = File.createTempFile("flight_recorder_clear_race", ".log")
        val readEntered = CountDownLatch(1)
        val allowReadFinish = CountDownLatch(1)
        val readFinished = CountDownLatch(1)
        try {
            tempFile.writeText("1\tSYSTEM\tINFO\tstale_disk_line\told=1\n", Charsets.UTF_8)
            FlightRecorder.readLinesForTesting = { file ->
                val lines = file.readLines(Charsets.UTF_8)
                readEntered.countDown()
                allowReadFinish.await(5, TimeUnit.SECONDS)
                readFinished.countDown()
                lines
            }

            FlightRecorder.init(
                tempFile,
                appVersion = "8.9.35",
                deviceSummary = "TestTV",
                installCrashHandler = false,
                loadInBackground = true
            )
            assertTrue("Background disk read never started", readEntered.await(3, TimeUnit.SECONDS))

            val clearDone = CountDownLatch(1)
            val clearer = thread(start = true) {
                FlightRecorder.clear()
                clearDone.countDown()
            }
            assertTrue(
                "FlightRecorder.clear() blocked waiting on in-flight disk load",
                clearDone.await(500, TimeUnit.MILLISECONDS)
            )
            clearer.join(1_000)

            // Let the in-flight disk load finish and verify cleared lines are never resurrected.
            allowReadFinish.countDown()
            assertTrue("Background disk read did not finish", readFinished.await(3, TimeUnit.SECONDS))
            FlightRecorder.flushBlocking()
            assertEquals(emptyList<String>(), FlightRecorder.snapshot().map { it.event })
        } finally {
            allowReadFinish.countDown()
            FlightRecorder.resetForTesting()
            tempFile.delete()
        }
    }
}
