package com.glassplayer.tv

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.RankedStream
import com.glassplayer.tv.hub.data.RealDebridClient
import com.glassplayer.tv.hub.data.RealDebridException
import com.glassplayer.tv.hub.data.ScraperStream
import com.glassplayer.tv.hub.voice.MediaKind
import com.glassplayer.tv.hub.voice.OpenAiVoiceClient
import com.glassplayer.tv.hub.voice.RecommendationFilters
import com.glassplayer.tv.hub.voice.SceneJumpResolver
import com.glassplayer.tv.hub.voice.SceneSource
import com.glassplayer.tv.hub.voice.VoiceHubDelegate
import com.glassplayer.tv.hub.voice.VoiceMediaCandidate
import com.glassplayer.tv.hub.voice.VoiceSessionController
import com.glassplayer.tv.hub.voice.VoiceSessionState
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Real socket-level local End-to-End integration tests using real TCP [ServerSocket] HTTP servers.
 */
class HubE2eIntegrationTest {

    // -------------------------------------------------------------------------
    // Lightweight real-socket HTTP/1.1 test server (zero JDK-internal module deps)
    // -------------------------------------------------------------------------
    private data class LocalHttpRequest(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Map<String, String>,
        val body: String
    ) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    private class LocalHttpResponse(private val out: OutputStream) {
        private var committed = false

        fun send(
            status: Int,
            body: ByteArray = ByteArray(0),
            headers: Map<String, String> = emptyMap(),
            includeBody: Boolean = true
        ) {
            if (committed) return
            committed = true
            val headerBlock = buildString {
                append("HTTP/1.1 ").append(status).append(' ').append(statusText(status)).append("\r\n")
                for ((k, v) in headers) {
                    append(k).append(": ").append(v).append("\r\n")
                }
                if (status != 204 && status != 302) {
                    append("Content-Length: ").append(body.size).append("\r\n")
                }
                append("Connection: close\r\n")
                append("\r\n")
            }
            out.write(headerBlock.toByteArray(StandardCharsets.US_ASCII))
            if (includeBody && body.isNotEmpty()) {
                out.write(body)
            }
            out.flush()
        }

        fun sendJson(status: Int, json: String, extraHeaders: Map<String, String> = emptyMap()) {
            val all = LinkedHashMap<String, String>().apply {
                put("Content-Type", "application/json; charset=utf-8")
                putAll(extraHeaders)
            }
            send(status, json.toByteArray(StandardCharsets.UTF_8), all)
        }

        fun sendStreamHeaders(status: Int, contentLength: Long, headers: Map<String, String>) {
            if (committed) return
            committed = true
            val headerBlock = buildString {
                append("HTTP/1.1 ").append(status).append(' ').append(statusText(status)).append("\r\n")
                for ((k, v) in headers) {
                    append(k).append(": ").append(v).append("\r\n")
                }
                if (contentLength >= 0L) {
                    append("Content-Length: ").append(contentLength).append("\r\n")
                }
                append("Connection: close\r\n")
                append("\r\n")
            }
            out.write(headerBlock.toByteArray(StandardCharsets.US_ASCII))
            out.flush()
        }

        val rawOutput: OutputStream get() = out

        private fun statusText(code: Int): String = when (code) {
            200 -> "OK"
            201 -> "Created"
            204 -> "No Content"
            206 -> "Partial Content"
            302 -> "Found"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Status"
        }
    }

    private class LocalHttpServer(
        private val handler: (LocalHttpRequest, LocalHttpResponse) -> Unit
    ) : AutoCloseable {
        private val serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        private val running = AtomicBoolean(true)
        private val pool = Executors.newCachedThreadPool()
        private val acceptThread = Thread({
            while (running.get()) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Throwable) {
                    break
                }
                pool.execute {
                    client.use { sock ->
                        sock.soTimeout = 10_000
                        val input = BufferedInputStream(sock.getInputStream())
                        val requestLine = readAsciiLine(input) ?: return@execute
                        val parts = requestLine.split(' ')
                        if (parts.size < 2) return@execute
                        val method = parts[0].uppercase()
                        val rawTarget = parts[1]
                        val path = rawTarget.substringBefore('?')
                        val query = rawTarget.substringAfter('?', "").takeIf { rawTarget.contains('?') }

                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = readAsciiLine(input) ?: break
                            if (line.isEmpty()) break
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                headers[line.substring(0, colon).trim().lowercase()] =
                                    line.substring(colon + 1).trim()
                            }
                        }

                        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                        val bodyBytes = ByteArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = input.read(bodyBytes, read, contentLength - read)
                            if (n <= 0) break
                            read += n
                        }
                        val body = String(bodyBytes, 0, read, StandardCharsets.UTF_8)
                        val req = LocalHttpRequest(method, path, query, headers, body)
                        val resp = LocalHttpResponse(sock.getOutputStream())
                        try {
                            handler(req, resp)
                        } catch (_: Throwable) {
                            // Connection reset / broken pipe when client aborts early is expected in streaming tests
                        }
                    }
                }
            }
        }, "LocalHttpServer-Accept").apply {
            isDaemon = true
            start()
        }

        val port: Int get() = serverSocket.localPort
        val baseUrl: String get() = "http://127.0.0.1:$port"

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            runCatching { pool.shutdownNow() }
        }

        private fun readAsciiLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString(StandardCharsets.UTF_8.name())
                if (b == '\n'.code) {
                    val arr = buf.toByteArray()
                    val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                    return String(arr, 0, len, StandardCharsets.UTF_8)
                }
                buf.write(b)
                prev = b
            }
        }
    }

    // -------------------------------------------------------------------------
    // In-memory CredentialStore for pure JVM E2E testing
    // -------------------------------------------------------------------------
    private class InMemoryCredentialStore(
        initial: HubCredentials = HubCredentials()
    ) : CredentialStore {
        @Volatile
        private var creds: HubCredentials = initial

        @Synchronized
        override fun getCredentials(): HubCredentials = creds

        @Synchronized
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {
            creds = creds.copy(rdClientId = clientId.trim(), rdClientSecret = clientSecret.trim())
        }

        @Synchronized
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {
            val expiresAt = System.currentTimeMillis() + (expiresInSec.coerceAtLeast(60L) * 1000L)
            creds = creds.copy(
                rdAccessToken = accessToken.trim(),
                rdRefreshToken = refreshToken.trim(),
                rdTokenExpiresAtMs = expiresAt
            )
        }

        @Synchronized
        override fun updateFromLanConfig(
            openAiKey: String?,
            tmdbKey: String?,
            subdlKey: String?,
            openSubtitlesKey: String?,
            scraperUrls: List<String>?,
            watchRegion: String?
        ) {
            var next = creds
            if (!openAiKey.isNullOrBlank()) next = next.copy(openAiApiKey = openAiKey.trim())
            if (!tmdbKey.isNullOrBlank()) next = next.copy(tmdbApiKey = tmdbKey.trim())
            if (!subdlKey.isNullOrBlank()) next = next.copy(subdlApiKey = subdlKey.trim())
            if (!openSubtitlesKey.isNullOrBlank()) next = next.copy(openSubtitlesApiKey = openSubtitlesKey.trim())
            if (scraperUrls != null) {
                val cleaned = scraperUrls.map { it.trim().trimEnd('/') }
                    .filter { it.startsWith("http://") || it.startsWith("https://") }
                    .distinct()
                next = next.copy(scraperBaseUrls = cleaned)
            }
            if (!watchRegion.isNullOrBlank()) {
                val region = watchRegion.trim().uppercase()
                if (region.length == 2 && region.all { it in 'A'..'Z' }) {
                    next = next.copy(watchRegion = region)
                }
            }
            creds = next
        }
    }

    // -------------------------------------------------------------------------
    // 1. LanConfigServer real HTTP socket E2E
    // -------------------------------------------------------------------------
    @Test
    fun lanConfigServerHandlesHealthFormPostSpecialCharsAndCleanRebind() {
        val port = findFreePort()
        val store = InMemoryCredentialStore()
        val callbackCreds = AtomicReference<HubCredentials?>(null)
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            requireSessionToken = false,
            keyStore = store,
            port = port,
            onConfigSaved = { callbackCreds.set(it) }
        )

        try {
            server.start()
            assertTrue(server.isRunning)
            assertEquals(port, server.boundPort)

            // GET /health
            val health = httpRequest("GET", "http://127.0.0.1:$port/health")
            assertEquals(200, health.first)
            assertEquals("""{"status":"ok"}""", health.second.trim())

            // GET /more
            val formPage = httpRequest("GET", "http://127.0.0.1:$port/more")
            assertEquals(200, formPage.first)
            assertTrue(formPage.second.contains("More options"))
            assertTrue(formPage.second.contains("""action="/save""""))

            // POST /save with URL-encoded special characters (+, /, =, &, %, newlines)
            val specialOpenAiKey = "sk-proj-abc+123/def=456&xyz"
            val specialTmdbKey = "eyJhbGciOiJIUzI1NiJ9.a+b/c==_tmdb"
            val specialSubdlKey = "subdl_key+with%special=chars"
            val specialOsKey = "os_key/123+456"
            val scrapers = "https://torrentio.strem.fun/\nhttps://mediafusion.elfhosted.com/api?a=1&b=2"

            val formBody = mapOf(
                "revision" to "0",
                "openai_key" to specialOpenAiKey,
                "tmdb_key" to specialTmdbKey,
                "subdl_key" to specialSubdlKey,
                "opensubtitles_key" to specialOsKey,
                "scraper_urls" to scrapers,
                "watch_region" to "gb"
            ).entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }

            val saveResp = httpRequest(
                method = "POST",
                url = "http://127.0.0.1:$port/save",
                contentType = "application/x-www-form-urlencoded; charset=UTF-8",
                body = formBody
            )
            assertEquals(200, saveResp.first)
            assertTrue(saveResp.second.contains("Saved to GlassPlayer TV"))

            // Verify stored values AND callback values
            val saved = store.getCredentials()
            assertEquals(specialOpenAiKey, saved.openAiApiKey)
            assertEquals(specialTmdbKey, saved.tmdbApiKey)
            assertEquals(specialSubdlKey, saved.subdlApiKey)
            assertEquals(specialOsKey, saved.openSubtitlesApiKey)
            assertEquals("GB", saved.watchRegion)
            assertEquals(
                listOf("https://torrentio.strem.fun", "https://mediafusion.elfhosted.com/api?a=1&b=2"),
                saved.scraperBaseUrls
            )
            assertEquals(saved, callbackCreds.get())

            // GET /nonexistent -> 404
            val notFound = httpRequest("GET", "http://127.0.0.1:$port/nonexistent")
            assertEquals(404, notFound.first)

            // Clean shutdown
            server.stop()
            assertFalse(server.isRunning)

            // Rebind cleanly on the same (or next fallback) port
            val reboundServer = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),requireSessionToken = false, keyStore = store, port = port)
            try {
                reboundServer.start()
                assertTrue(reboundServer.isRunning)
                val healthAfterRebind = httpRequest("GET", "http://127.0.0.1:${reboundServer.boundPort}/health")
                assertEquals(200, healthAfterRebind.first)
                assertEquals("""{"status":"ok"}""", healthAfterRebind.second.trim())
            } finally {
                reboundServer.stop()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun lanConfigServerFallsBackToNextPortWhenOccupied() {
        // Find a pair of adjacent free ports (p, p + 1) so the test is deterministic
        val loopback = java.net.InetAddress.getLoopbackAddress()
        var blocker: ServerSocket? = null
        var occupiedPort = -1
        for (attempt in 0 until 20) {
            val s1 = ServerSocket(0, 50, loopback)
            val candidate = s1.localPort
            val probeNext = runCatching { ServerSocket(candidate + 1, 50, loopback).use { true } }.getOrDefault(false)
            if (probeNext) {
                blocker = s1
                occupiedPort = candidate
                break
            } else s1.close()
        }
        assertTrue("Expected to find adjacent free ports", blocker != null && occupiedPort > 0)

        val store = InMemoryCredentialStore()
        val server = LanConfigServer(bindAddress = loopback, requireSessionToken = false, keyStore = store, port = occupiedPort)
        try {
            val startedUrl = server.start()
            val expectedPort = occupiedPort + 1
            assertTrue(server.isRunning)
            assertEquals(expectedPort, server.boundPort)
            assertTrue(
                "localUrl() should report fallback port $expectedPort, got $startedUrl",
                startedUrl.endsWith(":$expectedPort") && server.localUrl().endsWith(":$expectedPort")
            )

            val health = httpRequest("GET", "http://127.0.0.1:$expectedPort/health")
            assertEquals(200, health.first)
            assertEquals("""{"status":"ok"}""", health.second.trim())
        } finally {
            server.stop()
            runCatching { blocker?.close() }
        }
    }

    @Test
    fun cleanShellDefaultScrapersEmptyAndLanConfigClearsAddons() {
        assertTrue(HubCredentials.DEFAULT_SCRAPER_URLS.isEmpty())
        assertTrue(HubCredentials().scraperBaseUrls.isEmpty())

        val store = InMemoryCredentialStore(
            HubCredentials(scraperBaseUrls = listOf("https://my-addon.example.com"))
        )
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),requireSessionToken = false, keyStore = store, port = 0)
        try {
            server.start()
            val port = server.boundPort
            val clearResp = httpRequest(
                method = "POST",
                url = "http://127.0.0.1:$port/save",
                // S-d: the list is edited by entry ID; an addon is removed by not sending its keep ID.
                body = "revision=0&scraper_list_present=1&scraper_urls=",
                contentType = "application/x-www-form-urlencoded"
            )
            assertEquals(200, clearResp.first)
            assertTrue(
                "Saving the list with no kept entry should clear saved addon URLs",
                store.getCredentials().scraperBaseUrls.isEmpty()
            )
        } finally {
            server.stop()
        }
    }

    // -------------------------------------------------------------------------
    // 2. MkvProbe against real ffmpeg-generated MKV + 302 + Range + MP4 fast-abort
    // -------------------------------------------------------------------------
    @Test
    fun mkvProbeReadsFfmpegChaptersOverRedirectAndRangeAndAbortsNonMkv() {
        val tempDir = Files.createTempDirectory("glassplayer_mkv_e2e").toFile()
        val metaFile = File(tempDir, "chapters.ffmeta")
        val mkvFile = File(tempDir, "lotr_test.mkv")

        try {
            metaFile.writeText(
                """
                ;FFMETADATA1
                title=The Fellowship of the Ring

                [CHAPTER]
                TIMEBASE=1/1000
                START=0
                END=5000
                title=Intro

                [CHAPTER]
                TIMEBASE=1/1000
                START=5000
                END=10000
                title=The Council of Elrond
                """.trimIndent(),
                StandardCharsets.UTF_8
            )

            val ffmpegPath = listOf("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg", "ffmpeg")
                .firstOrNull { path -> path == "ffmpeg" || File(path).canExecute() } ?: "ffmpeg"

            val proc = ProcessBuilder(
                ffmpegPath,
                "-y",
                "-f", "lavfi",
                "-i", "testsrc=duration=10:size=160x120:rate=5",
                "-i", metaFile.absolutePath,
                "-map_metadata", "1",
                "-c:v", "mpeg4",
                "-q:v", "12",
                mkvFile.absolutePath
            ).redirectErrorStream(true).start()
            val ffmpegOutput = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            assertEquals("ffmpeg failed to build test MKV:\n$ffmpegOutput", 0, exitCode)
            assertTrue("Generated MKV must exist and be non-empty", mkvFile.length() > 100)

            val mkvBytes = mkvFile.readBytes()
            // 2 MiB synthetic MP4 payload starting with ISO BMFF ftyp box (non-EBML)
            val mp4Payload = ByteArray(2 * 1024 * 1024) { 0x55 }.apply {
                val ftyp = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
                System.arraycopy(ftyp, 0, this, 0, ftyp.size)
            }

            val mp4ExtGetCount = AtomicInteger(0)
            val mp4ExtHeadCount = AtomicInteger(0)
            val opaqueMp4BytesSent = AtomicLong(0L)
            val redirectHitCount = AtomicInteger(0)

            LocalHttpServer { req, resp ->
                when (req.path) {
                    "/redirect/lotr" -> {
                        redirectHitCount.incrementAndGet()
                        resp.send(302, headers = mapOf("Location" to "/media/lotr_stream.mkv"), includeBody = false)
                    }
                    "/media/lotr_stream.mkv" -> {
                        serveRangedBytes(
                            req = req,
                            resp = resp,
                            data = mkvBytes,
                            extraHeaders = mapOf(
                                "Content-Disposition" to """attachment; filename="LOTR.Fellowship.2160p.mkv"""",
                                "Accept-Ranges" to "bytes"
                            )
                        )
                    }
                    "/media/sample.mp4" -> {
                        val headers = mapOf("Content-Disposition" to """attachment; filename="Sample.Movie.2024.mp4"""")
                        if (req.method == "HEAD") {
                            mp4ExtHeadCount.incrementAndGet()
                            resp.send(200, body = ByteArray(0), headers = headers, includeBody = false)
                        } else {
                            mp4ExtGetCount.incrementAndGet()
                            serveRangedBytes(req, resp, mp4Payload, headers)
                        }
                    }
                    "/stream/opaque-mp4" -> {
                        // Stream in paced 4 KiB slices so client's 4-byte EBML abort breaks the pipe well before 1 MiB
                        val total = minOf(mp4Payload.size, 1024 * 1024)
                        resp.sendStreamHeaders(
                            status = 206,
                            contentLength = total.toLong(),
                            headers = mapOf(
                                "Content-Disposition" to """attachment; filename="Opaque.MP4.Stream.mp4"""",
                                "Content-Range" to "bytes 0-${total - 1}/${mp4Payload.size}"
                            )
                        )
                        var offset = 0
                        val chunkSize = 4096
                        while (offset < total) {
                            val len = minOf(chunkSize, total - offset)
                            resp.rawOutput.write(mp4Payload, offset, len)
                            resp.rawOutput.flush()
                            opaqueMp4BytesSent.addAndGet(len.toLong())
                            offset += len
                            Thread.sleep(2)
                        }
                    }
                    else -> resp.send(404)
                }
            }.use { server ->
                // A. Real MKV over 302 redirect + Range + Content-Disposition
                val mkvResult = MkvProbe.probe(null, "${server.baseUrl}/redirect/lotr")
                assertNotNull("MkvProbe should parse ffmpeg-generated MKV", mkvResult)
                assertTrue("302 redirect should have been hit", redirectHitCount.get() >= 1)
                assertEquals("The Fellowship of the Ring", mkvResult!!.title)
                assertEquals("LOTR.Fellowship.2160p.mkv", mkvResult.httpFilename)
                assertEquals(2, mkvResult.chapters.size)
                assertEquals("Intro", mkvResult.chapters[0].title)
                assertEquals(0.0, mkvResult.chapters[0].timeSec, 0.25)
                assertEquals("The Council of Elrond", mkvResult.chapters[1].title)
                assertEquals(5.0, mkvResult.chapters[1].timeSec, 0.25)

                // B. Explicit .mp4 URL -> HEAD only, zero GET body download
                val mp4ExtResult = MkvProbe.probe(null, "${server.baseUrl}/media/sample.mp4")
                assertNotNull(mp4ExtResult)
                assertEquals("Sample.Movie.2024.mp4", mp4ExtResult!!.httpFilename)
                assertTrue(mp4ExtResult.chapters.isEmpty())
                assertEquals("HEAD should be used for .mp4", 1, mp4ExtHeadCount.get())
                assertEquals("GET must NEVER be issued for .mp4", 0, mp4ExtGetCount.get())

                // C. Extensionless MP4 stream -> aborts after 4-byte EBML peek, never downloads 1 MiB
                val opaqueResult = MkvProbe.probe(null, "${server.baseUrl}/stream/opaque-mp4")
                assertNotNull(opaqueResult)
                assertEquals("Opaque.MP4.Stream.mp4", opaqueResult!!.httpFilename)
                assertNull(opaqueResult.title)
                assertTrue(opaqueResult.chapters.isEmpty())
                assertTrue(
                    "Non-MKV stream must abort well before 1 MiB (sent=${opaqueMp4BytesSent.get()} bytes)",
                    opaqueMp4BytesSent.get() < 256 * 1024L
                )
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // -------------------------------------------------------------------------
    // 3. RealDebridClient against local mock RD HTTP server
    // -------------------------------------------------------------------------
    @Test
    fun realDebridClientE2eOAuthMutex401Retry429SingleIpAutoDeleteAndSeasonPack() = runBlocking {
        val oauthPollCalls = AtomicInteger(0)
        val tokenRefreshCalls = AtomicInteger(0)
        val rateLimitHits = AtomicInteger(0)
        val deletedTorrentIds = CopyOnWriteArrayList<String>()
        val selectedFilesByTorrent = mutableMapOf<String, String>()
        val unrestrictedInputLinks = CopyOnWriteArrayList<String>()
        val addMagnetCalls = CopyOnWriteArrayList<String>()

        val currentValidToken = AtomicReference("token_v1")
        val force429Once = AtomicBoolean(false)
        val forceErrorCode9OnAddMagnet = AtomicBoolean(false)

        LocalHttpServer { req, resp ->
            when {
                req.path == "/oauth/v2/device/code" -> {
                    resp.sendJson(
                        200,
                        """
                        {
                          "device_code": "DEV_CODE_123",
                          "user_code": "ABCD-1234",
                          "verification_url": "https://real-debrid.com/device",
                          "direct_verification_url": "https://real-debrid.com/device?user_code=ABCD-1234",
                          "expires_in": 1800,
                          "interval": 5
                        }
                        """.trimIndent()
                    )
                }
                req.path == "/oauth/v2/device/credentials" -> {
                    val attempt = oauthPollCalls.incrementAndGet()
                    if (attempt == 1) {
                        resp.sendJson(403, """{"error":"authorization_pending"}""")
                    } else {
                        resp.sendJson(200, """{"client_id":"CID_999","client_secret":"CSEC_999"}""")
                    }
                }
                req.path == "/oauth/v2/token" -> {
                    val form = parseForm(req.body)
                    if (form["code"] == "DEV_CODE_123") {
                        currentValidToken.set("token_v1")
                        resp.sendJson(
                            200,
                            """{"access_token":"token_v1","refresh_token":"refresh_v1","expires_in":3600,"token_type":"Bearer"}"""
                        )
                    } else {
                        // Simulate refresh latency so concurrent 401 coroutines contend on Mutex
                        val count = tokenRefreshCalls.incrementAndGet()
                        Thread.sleep(150)
                        val nextAccess = "token_refreshed_$count"
                        currentValidToken.set(nextAccess)
                        resp.sendJson(
                            200,
                            """{"access_token":"$nextAccess","refresh_token":"refresh_v2","expires_in":3600,"token_type":"Bearer"}"""
                        )
                    }
                }
                req.path.startsWith("/rest/1.0/") -> {
                    val auth = req.header("Authorization")
                    if (auth != "Bearer ${currentValidToken.get()}") {
                        resp.sendJson(401, """{"error":"bad_token","error_code":8}""")
                        return@LocalHttpServer
                    }
                    when {
                        req.path == "/rest/1.0/torrents" -> {
                            if (force429Once.compareAndSet(true, false)) {
                                rateLimitHits.incrementAndGet()
                                resp.sendJson(
                                    429,
                                    """{"error":"too_many_requests","error_code":34}""",
                                    extraHeaders = mapOf("Retry-After" to "1")
                                )
                            } else {
                                resp.sendJson(
                                    200,
                                    """[{"id":"T_LIST_1","filename":"Interstellar.2014.mkv","hash":"abcd","bytes":1000,"status":"downloaded","progress":100,"links":["https://rd.example/l1"]}]"""
                                )
                            }
                        }
                        req.path == "/rest/1.0/torrents/addMagnet" -> {
                            val form = parseForm(req.body)
                            val magnet = form["magnet"].orEmpty()
                            addMagnetCalls.add(magnet)
                            if (forceErrorCode9OnAddMagnet.get()) {
                                resp.sendJson(403, """{"error":"permission_denied","error_code":9}""")
                            } else {
                                val id = when {
                                    magnet.contains("uncachedhash111") -> "T_UNCACHED"
                                    magnet.contains("seasonpackhash222") -> "T_SEASON_PACK"
                                    else -> "T_OTHER"
                                }
                                resp.sendJson(201, """{"id":"$id","uri":"https://api.real-debrid.com/rest/1.0/torrents/info/$id"}""")
                            }
                        }
                        req.path.startsWith("/rest/1.0/torrents/selectFiles/") -> {
                            val id = req.path.substringAfterLast('/')
                            val form = parseForm(req.body)
                            synchronized(selectedFilesByTorrent) {
                                selectedFilesByTorrent[id] = form["files"].orEmpty()
                            }
                            resp.send(204, includeBody = false)
                        }
                        req.path.startsWith("/rest/1.0/torrents/delete/") -> {
                            val id = req.path.substringAfterLast('/')
                            deletedTorrentIds.add(id)
                            resp.send(204, includeBody = false)
                        }
                        req.path.startsWith("/rest/1.0/torrents/info/") -> {
                            val id = req.path.substringAfterLast('/')
                            when (id) {
                                "T_UNCACHED" -> {
                                    val selected = synchronized(selectedFilesByTorrent) { selectedFilesByTorrent.containsKey(id) }
                                    val status = if (selected) "downloading" else "waiting_files_selection"
                                    resp.sendJson(
                                        200,
                                        """
                                        {
                                          "id": "T_UNCACHED",
                                          "filename": "Uncached.Movie.mkv",
                                          "hash": "uncachedhash111",
                                          "bytes": 4000000000,
                                          "status": "$status",
                                          "progress": 0,
                                          "links": [],
                                          "files": [{"id": 1, "path": "/Uncached.Movie.mkv", "bytes": 4000000000, "selected": ${if (selected) 1 else 0}}]
                                        }
                                        """.trimIndent()
                                    )
                                }
                                "T_SEASON_PACK" -> {
                                    val selectedParam = synchronized(selectedFilesByTorrent) { selectedFilesByTorrent[id] }
                                    val status = if (selectedParam != null) "downloaded" else "waiting_files_selection"
                                    val linksJson = if (selectedParam != null) {
                                        """["https://rd.example/ep1","https://rd.example/ep2","https://rd.example/ep5"]"""
                                    } else {
                                        "[]"
                                    }
                                    resp.sendJson(
                                        200,
                                        """
                                        {
                                          "id": "T_SEASON_PACK",
                                          "filename": "Severance.S02.Complete.2160p",
                                          "hash": "seasonpackhash222",
                                          "bytes": 24000000000,
                                          "status": "$status",
                                          "progress": 100,
                                          "links": $linksJson,
                                          "files": [
                                            {"id": 1, "path": "/Severance.S02/Severance.S02E01.2160p.mkv", "bytes": 8000000000, "selected": 1},
                                            {"id": 2, "path": "/Severance.S02/Severance.S02E02.2160p.mkv", "bytes": 7900000000, "selected": 1},
                                            {"id": 3, "path": "/Severance.S02/Severance.S02E05.2160p.mkv", "bytes": 8100000000, "selected": 1},
                                            {"id": 4, "path": "/Severance.S02/README.txt", "bytes": 1024, "selected": 0}
                                          ]
                                        }
                                        """.trimIndent()
                                    )
                                }
                                else -> resp.sendJson(404, """{"error":"unknown_resource"}""")
                            }
                        }
                        req.path == "/rest/1.0/unrestrict/link" -> {
                            val form = parseForm(req.body)
                            val link = form["link"].orEmpty()
                            unrestrictedInputLinks.add(link)
                            resp.sendJson(
                                200,
                                """
                                {
                                  "id": "UNR_1",
                                  "filename": "Severance.S02E05.2160p.mkv",
                                  "mimeType": "video/x-matroska",
                                  "filesize": 8100000000,
                                  "download": "https://cdn.real-debrid.example/d/Severance.S02E05.2160p.mkv",
                                  "streamable": 1
                                }
                                """.trimIndent()
                            )
                        }
                        else -> resp.sendJson(404, """{"error":"not_found"}""")
                    }
                }
                else -> resp.sendJson(404, """{"error":"not_found"}""")
            }
        }.use { server ->
            val store = InMemoryCredentialStore()
            val client = RealDebridClient(
                keyStore = store,
                oauthBaseUrl = "${server.baseUrl}/oauth/v2",
                apiBaseUrl = "${server.baseUrl}/rest/1.0"
            )

            // A. OAuth2 Device Flow
            val deviceCode = client.requestDeviceCode()
            assertEquals("DEV_CODE_123", deviceCode.deviceCode)
            assertEquals("ABCD-1234", deviceCode.userCode)
            assertNull("First poll should return null while pending", client.pollCredentials(deviceCode.deviceCode))
            val polled = client.pollCredentials(deviceCode.deviceCode)
            assertEquals("CID_999" to "CSEC_999", polled)
            val tokenResp = client.exchangeToken(polled!!.first, polled.second, deviceCode.deviceCode)
            assertEquals("token_v1", tokenResp.accessToken)
            assertEquals("refresh_v1", tokenResp.refreshToken)
            assertEquals("token_v1", store.getCredentials().rdAccessToken)

            // B. Concurrent 401 Token Refresh (Mutex deduplication)
            currentValidToken.set("server_invalidated_v1")
            val concurrentResults = (1..6).map {
                async { client.getTorrents() }
            }.awaitAll()
            assertEquals(6, concurrentResults.size)
            assertTrue(concurrentResults.all { it.size == 1 && it.first().id == "T_LIST_1" })
            assertEquals("Mutex must deduplicate concurrent 401 refreshes to 1 /token call", 1, tokenRefreshCalls.get())
            assertEquals("token_refreshed_1", store.getCredentials().rdAccessToken)

            // C. 429 Retry-After Backoff
            force429Once.set(true)
            val startMs = System.currentTimeMillis()
            val after429 = client.getTorrents()
            val elapsedMs = System.currentTimeMillis() - startMs
            assertEquals(1, rateLimitHits.get())
            assertEquals(1, after429.size)
            assertTrue("Should back off ~1s on Retry-After: 1 (elapsed=${elapsedMs}ms)", elapsedMs >= 850L)

            // D. Uncached Torrent Auto-DELETE + Season-Pack Multi-File Selection
            val uncachedCandidate = RankedStream(
                stream = ScraperStream(
                    infoHash = "uncachedhash111",
                    title = "Severance.S02E05.Uncached.mkv"
                ),
                score = 100
            )
            val seasonPackCandidate = RankedStream(
                stream = ScraperStream(
                    infoHash = "seasonpackhash222",
                    title = "Severance.S02.Complete.2160p.Pack",
                    filename = "Severance.S02.Complete.Pack"
                ),
                score = 90
            )

            val resolved = client.resolveBestCachedStream(
                rankedStreams = listOf(uncachedCandidate, seasonPackCandidate),
                season = 2,
                episode = 5
            )
            assertEquals("T_SEASON_PACK", resolved.torrentId)
            assertEquals("https://cdn.real-debrid.example/d/Severance.S02E05.2160p.mkv", resolved.unrestrictedLink.downloadUrl)
            assertTrue("Uncached torrent must be auto-deleted", deletedTorrentIds.contains("T_UNCACHED"))
            assertEquals("Season pack must select 1-based file ID 3 (S02E05)", "3", selectedFilesByTorrent["T_SEASON_PACK"])
            assertEquals(
                "pickTargetLink must choose link for file ID 3 (ep5)",
                listOf("https://rd.example/ep5"),
                unrestrictedInputLinks
            )

            // E. error_code: 9 Single-IP Error Surfacing (must abort immediately without probing candidate 2)
            addMagnetCalls.clear()
            forceErrorCode9OnAddMagnet.set(true)
            try {
                client.resolveBestCachedStream(
                    rankedStreams = listOf(uncachedCandidate, seasonPackCandidate)
                )
                fail("Expected RealDebridException for error_code 9")
            } catch (e: RealDebridException) {
                assertTrue(e.isSingleIpError)
                assertEquals(9, e.errorCode)
                assertTrue(e.userMessage.contains("error_code: 9"))
                assertEquals("Must stop immediately on error_code 9 without probing 2nd stream", 1, addMagnetCalls.size)
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. OpenAiVoiceClient + VoiceSessionController + SceneJumpResolver Multi-Turn E2E
    // -------------------------------------------------------------------------
    @Test
    fun voiceAndSceneJumpMultiTurnE2eAgainstLocalMockOpenAiServer() = runBlocking {
        val capturedRequestBodies = CopyOnWriteArrayList<String>()

        LocalHttpServer { req, resp ->
            if (req.path != "/v1/chat/completions") {
                resp.sendJson(404, """{"error":{"message":"not_found"}}""")
                return@LocalHttpServer
            }
            capturedRequestBodies.add(req.body)
            val bodyJson = JSONObject(req.body)
            val messages = bodyJson.getJSONArray("messages")
            val systemPrompt = messages.getJSONObject(0).getString("content")
            val lastUserMsg = messages.getJSONObject(messages.length() - 1).getString("content")
            val schemaName = bodyJson.getJSONObject("response_format").getJSONObject("json_schema").getString("name")

            val assistantContent: JSONObject = when (schemaName) {
                "voice_intent" -> {
                    when {
                        lastUserMsg.equals("Play Moana", ignoreCase = true) -> {
                            intentJson(intentType = "play_title", query = "Moana", mediaType = "movie")
                        }
                        lastUserMsg.contains("animated", ignoreCase = true) &&
                            systemPrompt.contains("Moana (2016)") &&
                            systemPrompt.contains("Moana (2026)") -> {
                            intentJson(intentType = "disambiguate_choice", refinement = "animated")
                        }
                        lastUserMsg.contains("similar to Interstellar", ignoreCase = true) -> {
                            intentJson(
                                intentType = "recommend_similar",
                                referenceTitle = "Interstellar",
                                curatedTitles = listOf("Arrival", "Gravity", "Ad Astra")
                            )
                        }
                        lastUserMsg.contains("Only after 2015", ignoreCase = true) -> {
                            val hasPriorInterstellarTurn = (1 until messages.length()).any { idx ->
                                messages.getJSONObject(idx).getString("content").contains("Interstellar", ignoreCase = true)
                            }
                            if (!hasPriorInterstellarTurn) {
                                intentJson(intentType = "clarify", clarifyMessage = "Missing prior context")
                            } else {
                                intentJson(
                                    intentType = "recommend_similar",
                                    referenceTitle = "Interstellar",
                                    minYear = 2015,
                                    curatedTitles = listOf("Arrival", "Ad Astra")
                                )
                            }
                        }
                        lastUserMsg.contains("docking scene", ignoreCase = true) -> {
                            intentJson(
                                intentType = "play_title",
                                query = "Interstellar",
                                mediaType = "movie",
                                sceneQuery = "docking scene"
                            )
                        }
                        else -> intentJson(intentType = "clarify", clarifyMessage = "Unhandled test utterance: $lastUserMsg")
                    }
                }
                "scene_candidates" -> {
                    if (lastUserMsg.contains("Chapters:")) {
                        JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject()
                                    .put("label", "Endurance Docking")
                                    .put("timestampSec", 4200.0)
                                    .put("confidence", 0.94)
                                    .put("reasoning", "Exact chapter title match for docking scene")
                            )
                        )
                    } else if (lastUserMsg.contains("Transcript (30-second blocks):")) {
                        JSONObject().put(
                            "candidates",
                            JSONArray().put(
                                JSONObject()
                                    .put("label", "No Time for Caution — Docking")
                                    .put("timestampSec", 4000.0)
                                    .put("confidence", 0.92)
                                    .put("reasoning", "Cooper and TARS match Endurance spin in subtitle block")
                            )
                        )
                    } else {
                        JSONObject().put("candidates", JSONArray())
                    }
                }
                else -> JSONObject()
            }

            val completion = JSONObject().put(
                "choices",
                JSONArray().put(
                    JSONObject().put(
                        "message",
                        JSONObject()
                            .put("role", "assistant")
                            .put("content", assistantContent.toString())
                    )
                )
            )
            resp.sendJson(200, completion.toString())
        }.use { server ->
            val openAiClient = OpenAiVoiceClient(
                apiKeyProvider = { "sk-local-e2e-test" },
                baseUrl = "${server.baseUrl}/v1"
            )

            val moana2016 = VoiceMediaCandidate(
                tmdbId = 277834,
                title = "Moana",
                year = 2016,
                mediaType = MediaKind.MOVIE,
                isAnimated = true,
                popularity = 95.0,
                voteCount = 12000
            )
            val moana2026 = VoiceMediaCandidate(
                tmdbId = 1100099,
                title = "Moana",
                year = 2026,
                mediaType = MediaKind.MOVIE,
                isAnimated = false,
                popularity = 92.0,
                voteCount = 800
            )
            val interstellar = VoiceMediaCandidate(
                tmdbId = 157336,
                title = "Interstellar",
                year = 2014,
                mediaType = MediaKind.MOVIE,
                isAnimated = false,
                popularity = 180.0,
                voteCount = 35000
            )
            val catalogSimilar = listOf(
                VoiceMediaCandidate(tmdbId = 329865, title = "Arrival", year = 2016, mediaType = MediaKind.MOVIE),
                VoiceMediaCandidate(tmdbId = 49047, title = "Gravity", year = 2013, mediaType = MediaKind.MOVIE),
                VoiceMediaCandidate(tmdbId = 419704, title = "Ad Astra", year = 2019, mediaType = MediaKind.MOVIE)
            )

            val delegate = object : VoiceHubDelegate {
                override suspend fun searchTitles(
                    query: String,
                    mediaType: MediaKind,
                    yearHint: Int?,
                    animatedHint: Boolean?
                ): List<VoiceMediaCandidate> = when (query.lowercase()) {
                    "moana" -> listOf(moana2016, moana2026)
                    "interstellar" -> listOf(interstellar)
                    else -> emptyList()
                }

                override suspend fun findSimilar(
                    referenceTitle: String,
                    filters: RecommendationFilters,
                    curatedTitles: List<String>
                ): List<VoiceMediaCandidate> {
                    return catalogSimilar.filter { item ->
                        (filters.minYear == null || (item.year ?: 0) >= filters.minYear) &&
                            (curatedTitles.isEmpty() || curatedTitles.any { it.equals(item.title, ignoreCase = true) })
                    }
                }

                override suspend fun discoverByProvider(
                    providerName: String,
                    genre: String?,
                    maxRuntimeMin: Int?,
                    minYear: Int?,
                    mediaType: MediaKind
                ): List<VoiceMediaCandidate> = emptyList()
            }

            var fakeNowMs = 1_000_000L
            val controller = VoiceSessionController(
                intentClient = openAiClient,
                delegate = delegate,
                clockMs = { fakeNowMs }
            )

            // Flow A: "Play Moana" -> Disambiguation -> "No, the animated one" -> Resolves 2016
            val turn1 = controller.handleTranscript("Play Moana")
            assertTrue("Expected Disambiguating state, got $turn1", turn1 is VoiceSessionState.Disambiguating)
            val disambig = turn1 as VoiceSessionState.Disambiguating
            assertEquals(listOf(2016, 2026), disambig.candidates.map { it.year })

            fakeNowMs += 4_000L
            val turn2 = controller.handleTranscript("No, the animated one")
            assertTrue("Expected ResolvedPlay state, got $turn2", turn2 is VoiceSessionState.ResolvedPlay)
            val resolvedMoana = turn2 as VoiceSessionState.ResolvedPlay
            assertEquals(277834, resolvedMoana.candidate.tmdbId)
            assertEquals(2016, resolvedMoana.candidate.year)
            assertTrue(resolvedMoana.candidate.isAnimated)

            // Flow B: "Movies similar to Interstellar" -> "Only after 2015"
            fakeNowMs += 3_000L
            val rec1 = controller.handleTranscript("Movies similar to Interstellar")
            assertTrue("Expected ResolvedRecommendations, got $rec1", rec1 is VoiceSessionState.ResolvedRecommendations)
            assertEquals(3, (rec1 as VoiceSessionState.ResolvedRecommendations).results.size)

            fakeNowMs += 3_000L
            val rec2 = controller.handleTranscript("Only after 2015")
            assertTrue("Expected filtered ResolvedRecommendations, got $rec2", rec2 is VoiceSessionState.ResolvedRecommendations)
            val filteredRecs = rec2 as VoiceSessionState.ResolvedRecommendations
            assertEquals(2015, filteredRecs.filters.minYear)
            assertEquals(listOf("Arrival", "Ad Astra"), filteredRecs.results.map { it.title })

            // Flow C: "Play Interstellar and go to the docking scene" -> Tier 1 & Tier 2 SceneJumpResolver
            fakeNowMs += 3_000L
            val playWithScene = controller.handleTranscript("Play Interstellar and go to the docking scene")
            assertTrue("Expected ResolvedPlay with sceneQuery, got $playWithScene", playWithScene is VoiceSessionState.ResolvedPlay)
            val resolvedInterstellar = playWithScene as VoiceSessionState.ResolvedPlay
            assertEquals("Interstellar", resolvedInterstellar.candidate.title)
            assertEquals("docking scene", resolvedInterstellar.sceneQuery)

            val cacheDir = Files.createTempDirectory("glassplayer_scene_cache").toFile()
            try {
                val resolver = SceneJumpResolver(matcherClient = openAiClient, cacheDir = cacheDir)

                // Tier 1: Chapter match + 5s pre-roll
                val tier1 = resolver.resolve(
                    movieTitle = resolvedInterstellar.candidate.title,
                    year = resolvedInterstellar.candidate.year,
                    tmdbId = resolvedInterstellar.candidate.tmdbId,
                    sceneQuery = resolvedInterstellar.sceneQuery!!,
                    durationMs = 10_000_000L,
                    chapters = listOf(
                        MediaChapter(0, "Opening", 0.0),
                        MediaChapter(1, "Miller's Planet", 2400.0),
                        MediaChapter(2, "Endurance Docking", 4200.0)
                    )
                )
                assertEquals(1, tier1.size)
                assertEquals(SceneSource.CHAPTER, tier1[0].source)
                assertEquals(4195.0, tier1[0].timestampSec, 0.01) // 4200s - 5s pre-roll
                assertEquals(0.94, tier1[0].confidence, 0.001)

                // Tier 2: SRT transcript match with 10% runtime drift (subtitleMax=9000s vs actual=10000s) + 5s pre-roll
                val sampleSrt = """
                    1
                    00:00:10,000 --> 00:00:14,000
                    We used to look up at the sky and wonder at our place in the stars.

                    2
                    01:06:40,000 --> 01:06:46,000
                    It's not possible. No, it's necessary. Analyze the Endurance's spin!

                    3
                    02:29:55,000 --> 02:30:00,000
                    Brand, out there setting up camp.
                """.trimIndent()

                val tier2 = resolver.resolve(
                    movieTitle = resolvedInterstellar.candidate.title,
                    year = resolvedInterstellar.candidate.year,
                    tmdbId = resolvedInterstellar.candidate.tmdbId,
                    sceneQuery = resolvedInterstellar.sceneQuery!!,
                    durationMs = 10_000_000L, // 10,000s actual vs 9,000s SRT max => 10% drift (> 3%)
                    chapters = emptyList(),
                    srtProvider = { sampleSrt }
                )
                assertEquals(1, tier2.size)
                assertEquals(SceneSource.SUBTITLE, tier2[0].source)
                // Scaled: 4000.0 * (10000.0 / 9000.0) = 4444.444s, minus 5.0s pre-roll = 4439.444s
                assertEquals((4000.0 * 10000.0 / 9000.0) - 5.0, tier2[0].timestampSec, 0.1)
                assertEquals(SceneJumpResolver.DRIFT_CONFIDENCE_CAP, tier2[0].confidence, 0.001)
                assertTrue("Compressed transcript should be disk-cached", SceneJumpResolver.cacheFile(cacheDir, 157336).isFile)
            } finally {
                cacheDir.deleteRecursively()
            }

            assertTrue("Expected real HTTP calls to mock OpenAI server", capturedRequestBodies.size >= 7)
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }

    private fun httpRequest(
        method: String,
        url: String,
        contentType: String? = null,
        body: String? = null
    ): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun serveRangedBytes(
        req: LocalHttpRequest,
        resp: LocalHttpResponse,
        data: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val range = req.header("Range")
        if (range != null && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=")
            val parts = spec.split('-', limit = 2)
            val start = parts[0].toIntOrNull()?.coerceAtLeast(0) ?: 0
            val requestedEnd = parts.getOrNull(1)?.toIntOrNull() ?: (data.size - 1)
            val end = requestedEnd.coerceAtMost(data.size - 1)
            if (start <= end && start < data.size) {
                val slice = data.copyOfRange(start, end + 1)
                val headers = LinkedHashMap(extraHeaders).apply {
                    put("Content-Range", "bytes $start-$end/${data.size}")
                }
                resp.send(206, slice, headers)
                return
            }
        }
        resp.send(200, data, extraHeaders)
    }

    private fun parseForm(body: String): Map<String, String> {
        if (body.isBlank()) return emptyMap()
        return body.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    private fun intentJson(
        intentType: String,
        query: String? = null,
        mediaType: String = "any",
        yearHint: Int? = null,
        animatedHint: Boolean? = null,
        sceneQuery: String? = null,
        providerHint: String? = null,
        choiceIndex: Int? = null,
        refinement: String? = null,
        referenceTitle: String? = null,
        curatedTitles: List<String> = emptyList(),
        genre: String? = null,
        maxRuntimeMin: Int? = null,
        minYear: Int? = null,
        clarifyMessage: String? = null
    ): JSONObject = JSONObject()
        .put("intentType", intentType)
        .put("query", query ?: JSONObject.NULL)
        .put("mediaType", mediaType)
        .put("yearHint", yearHint ?: JSONObject.NULL)
        .put("animatedHint", animatedHint ?: JSONObject.NULL)
        .put("sceneQuery", sceneQuery ?: JSONObject.NULL)
        .put("providerHint", providerHint ?: JSONObject.NULL)
        .put("choiceIndex", choiceIndex ?: JSONObject.NULL)
        .put("refinement", refinement ?: JSONObject.NULL)
        .put("referenceTitle", referenceTitle ?: JSONObject.NULL)
        .put("curatedTitles", JSONArray(curatedTitles))
        .put("genre", genre ?: JSONObject.NULL)
        .put("maxRuntimeMin", maxRuntimeMin ?: JSONObject.NULL)
        .put("minYear", minYear ?: JSONObject.NULL)
        .put("clarifyMessage", clarifyMessage ?: JSONObject.NULL)
}
