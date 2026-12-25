package com.glassplayer.tv.hub.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** URL safety, backup parsing and the cookie + TV-approval handshake of [LanBackupClient]. */
class LanBackupClientTest {

    private data class Req(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private data class Resp(
        val status: Int = 200,
        val headers: List<Pair<String, String>> = emptyList(),
        val body: String = ""
    )

    private class FakeTv(private val handler: (Req) -> Resp) : Closeable {
        private val socket = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        val requests = CopyOnWriteArrayList<Req>()
        val port: Int get() = socket.localPort
        private val thread = Thread { serve() }.apply { isDaemon = true; start() }

        private fun serve() {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { conn ->
                        conn.soTimeout = 2000
                        val input = BufferedInputStream(conn.getInputStream())
                        val requestLine = readLine(input) ?: return@use
                        val parts = requestLine.split(' ')
                        if (parts.size < 2) return@use
                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = readLine(input) ?: break
                            if (line.isEmpty()) break
                            val colon = line.indexOf(':')
                            if (colon > 0) {
                                headers[line.substring(0, colon).trim().lowercase()] =
                                    line.substring(colon + 1).trim()
                            }
                        }
                        val len = headers["content-length"]?.toIntOrNull() ?: 0
                        val bytes = ByteArray(len)
                        var read = 0
                        while (read < len) {
                            val n = input.read(bytes, read, len - read)
                            if (n <= 0) break
                            read += n
                        }
                        val req = Req(
                            parts[0], parts[1], headers,
                            String(bytes, 0, read, StandardCharsets.UTF_8)
                        )
                        requests.add(req)
                        val resp = handler(req)
                        val out = conn.getOutputStream()
                        val body = resp.body.toByteArray(StandardCharsets.UTF_8)
                        val head = buildString {
                            append("HTTP/1.1 ").append(resp.status).append(" OK\r\n")
                            for ((k, v) in resp.headers) append(k).append(": ").append(v).append("\r\n")
                            append("Content-Length: ").append(body.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(head.toByteArray(StandardCharsets.US_ASCII))
                        out.write(body)
                        out.flush()
                    }
                } catch (_: Exception) {
                    if (socket.isClosed) break
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) {
                    return if (buf.size() == 0) null
                    else String(buf.toByteArray(), StandardCharsets.UTF_8).trimEnd('\r')
                }
                if (b == '\n'.code) {
                    return String(buf.toByteArray(), StandardCharsets.UTF_8).trimEnd('\r')
                }
                buf.write(b)
            }
        }

        override fun close() {
            socket.close()
            thread.join(1000)
        }
    }

    private fun cookieResponse() = Resp(
        headers = listOf(
            "Set-Cookie" to "gp_session=tok123; Path=/; Max-Age=600; HttpOnly; SameSite=Strict"
        ),
        body = "<html>setup</html>"
    )

    private fun tvUrl(tv: FakeTv, token: String = "tok123") =
        "http://127.0.0.1:${tv.port}/?token=$token"

    private fun approvalPayload() =
        """{"schema":"glassplayer-setup-v1","keysIncluded":false,"scraperUrls":[],"keyExport":"approval_required"}"""

    private fun approvedPayload() =
        """{"schema":"glassplayer-setup-v1","keysIncluded":true,"scraperUrls":["https://addon1.example/manifest.json","https://addon2.example/cfg"],"watchRegion":"US","rdApiKey":"RD_SECRET","torBoxApiKey":"TORBOX_SECRET","allDebridApiKey":"ALLDEBRID_SECRET","premiumizeApiKey":"PREMIUMIZE_SECRET","tmdbKey":"TMDB_SECRET","subdlKey":"SUBDL_SECRET","openSubtitlesKey":"OPENSUBTITLES_SECRET","traktClientId":"TRAKT_ID","traktClientSecret":"TRAKT_SECRET","homeCacheUrl":"http://192.168.1.9:8090"}"""

    @Test
    fun parseSetupUrl_acceptsPrivateLanLoopbackAndDefaultPort() {
        assertEquals(
            LanSetupEndpoint("http://192.168.1.50:8765", "abc"),
            parseSetupUrl("http://192.168.1.50:8765/?token=abc")
        )
        assertEquals(
            LanSetupEndpoint("http://127.0.0.1:8765", "abc"),
            parseSetupUrl("http://127.0.0.1:8765/?token=abc")
        )
        assertEquals(
            LanSetupEndpoint("http://localhost:8765", "abc"),
            parseSetupUrl("http://localhost/?token=abc")
        )
        assertEquals(
            LanSetupEndpoint("http://10.0.0.7:8765", "a+b"),
            parseSetupUrl("http://10.0.0.7/?token=a%2Bb")
        )
        assertNotNull(parseSetupUrl("http://172.16.5.9:8765/?token=t"))
        assertNotNull(parseSetupUrl("http://172.31.255.2:8765/?token=t"))
        assertNotNull(parseSetupUrl("http://169.254.10.20:8765/?token=t"))
    }

    @Test
    fun parseSetupUrl_rejectsPublicHostsBadSchemesMissingTokenAndControlChars() {
        val rejected = listOf(
            "http://8.8.8.8:8765/?token=abc",
            "https://evil.com/?token=abc",
            "http://evil.com/?token=abc",
            "ftp://192.168.1.50/?token=abc",
            "http://192.168.1.50:8765/",
            "http://192.168.1.50:8765/?token=",
            "http://192.168.1.50:8765/?other=abc",
            " http://192.168.1.50:8765/?token=abc",
            "http://192.168.1.50:8765/?token=abc\n",
            "http://192.168.1.50:8765/?token=a\tbc",
            "http://user@192.168.1.50:8765/?token=abc",
            "http://192.168.1.50:8765/other?token=abc",
            "http://172.32.0.1:8765/?token=abc",
            "http://192.169.1.1:8765/?token=abc",
            "http://0.0.0.0:8765/?token=abc"
        )
        for (raw in rejected) assertNull(raw, parseSetupUrl(raw))
    }

    @Test
    fun parseBackupPayload_mapsLanExportSchemaFields() {
        val text = """{"schema":"glassplayer-setup-v1","keysIncluded":true,"scraperUrls":["https://a.example/addon","https://b.example/cfg"],"watchRegion":"US","rdApiKey":"RD","torBoxApiKey":"TB","allDebridApiKey":"AD","premiumizeApiKey":"PM","tmdbKey":"TMDB","subdlKey":"SUB","openSubtitlesKey":"OS","traktClientId":"TID","traktClientSecret":"TSEC","homeCacheUrl":"http://192.168.1.9:8090"}"""
        val setup = parseBackupPayload(text)
        assertNotNull(setup)
        setup!!
        assertEquals("RD", setup.rdApiKey)
        assertEquals("TB", setup.torBoxApiKey)
        assertEquals("AD", setup.allDebridApiKey)
        assertEquals("PM", setup.premiumizeApiKey)
        assertEquals("TMDB", setup.tmdbApiKey)
        assertEquals("SUB", setup.subdlKey)
        assertEquals("OS", setup.openSubtitlesKey)
        assertEquals("TID", setup.traktClientId)
        assertEquals("TSEC", setup.traktClientSecret)
        assertEquals("http://192.168.1.9:8090", setup.homeCacheUrl)
        assertEquals(listOf("https://a.example/addon", "https://b.example/cfg"), setup.addonUrls)
        assertEquals(text, setup.rawBackupJson)

        val noKeys = parseBackupPayload(
            """{"schema":"glassplayer-setup-v1","keysIncluded":false,"scraperUrls":[]}"""
        )
        assertNotNull(noKeys)
        assertNull(noKeys!!.rdApiKey)
        assertNull(noKeys.torBoxApiKey)
        assertNull(noKeys.allDebridApiKey)
        assertNull(noKeys.premiumizeApiKey)
        assertNull(noKeys.tmdbApiKey)
        assertNull(noKeys.subdlKey)
        assertNull(noKeys.openSubtitlesKey)
        assertNull(noKeys.homeCacheUrl)
        assertTrue(noKeys.addonUrls.isEmpty())

        val filtered = parseBackupPayload(
            """{"schema":"glassplayer-setup-v1","keysIncluded":true,"scraperUrls":["https://a.example/m.json"," ftp://bad.example ","java script",null,"https://a.example/m.json","https://b.example/m.json"]}"""
        )
        assertEquals(
            listOf("https://a.example/m.json", "https://b.example/m.json"),
            filtered!!.addonUrls
        )
        assertNull(parseBackupPayload("{not json"))
        assertNull(parseBackupPayload("""{"schema":"other","keysIncluded":true}"""))
    }

    @Test
    fun defaultClient_sharesHubConnectionPoolAndDisablesDiskCache() {
        val defaultClient = LanBackupClient().http
        assertSame(HubHttpClient.connectionPool, defaultClient.connectionPool)
        assertNull(defaultClient.cache)
    }

    @Test
    fun explicitClientWithDiskCache_stillDisablesDiskCacheAndSharesPool() {
        val cacheDir = Files.createTempDirectory("lan-backup-client-cache").toFile()
        val cachedClient = HubHttpClient.shared.newBuilder()
            .cache(Cache(cacheDir, 1024 * 1024))
            .build()
        try {
            val client = LanBackupClient(cachedClient).http
            assertNull(client.cache)
            assertSame(HubHttpClient.connectionPool, client.connectionPool)
        } finally {
            cachedClient.cache?.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun cloneFromTv_handshakeThenApprovalRequired() = runBlocking {
        FakeTv { req ->
            if (req.path.startsWith("/?token=")) cookieResponse()
            else Resp(body = approvalPayload())
        }.use { tv ->
            val result = LanBackupClient().cloneFromTv(tvUrl(tv))
            assertTrue(result is LanCloneResult.ApprovalRequired)
            assertTrue((result as LanCloneResult.ApprovalRequired).message.contains("Approve"))
            assertEquals(2, tv.requests.size)
            assertEquals("GET", tv.requests[0].method)
            assertEquals("/?token=tok123", tv.requests[0].path)
            assertEquals("POST", tv.requests[1].method)
            assertEquals("/api/export-setup/request", tv.requests[1].path)
            assertEquals("gp_session=tok123", tv.requests[1].headers["cookie"])
            assertEquals("application/json", tv.requests[1].headers["accept"])
            assertEquals("{}", tv.requests[1].body)
            assertNull(tv.requests[1].headers["x-glassplayer-export-confirm"])
        }
    }

    @Test
    fun cloneFromTv_approvedExportReturnsAllCredentialsAndAddons() = runBlocking {
        FakeTv { req ->
            if (req.path.startsWith("/?token=")) cookieResponse()
            else Resp(body = approvedPayload())
        }.use { tv ->
            val result = LanBackupClient().cloneFromTv(tvUrl(tv), "GOODCODE")
            assertTrue(result is LanCloneResult.Cloned)
            val setup = (result as LanCloneResult.Cloned).setup
            assertEquals("RD_SECRET", setup.rdApiKey)
            assertEquals("TORBOX_SECRET", setup.torBoxApiKey)
            assertEquals("ALLDEBRID_SECRET", setup.allDebridApiKey)
            assertEquals("PREMIUMIZE_SECRET", setup.premiumizeApiKey)
            assertEquals("TMDB_SECRET", setup.tmdbApiKey)
            assertEquals("SUBDL_SECRET", setup.subdlKey)
            assertEquals("OPENSUBTITLES_SECRET", setup.openSubtitlesKey)
            assertEquals("TRAKT_ID", setup.traktClientId)
            assertEquals("TRAKT_SECRET", setup.traktClientSecret)
            assertEquals("http://192.168.1.9:8090", setup.homeCacheUrl)
            assertEquals(
                listOf("https://addon1.example/manifest.json", "https://addon2.example/cfg"),
                setup.addonUrls
            )
            assertEquals(approvedPayload(), setup.rawBackupJson)
            assertEquals("GOODCODE", tv.requests[1].headers["x-glassplayer-export-confirm"])
        }
    }

    @Test
    fun cloneFromTv_keysIncludedFalseIsApprovalRequired() = runBlocking {
        FakeTv { req ->
            if (req.path.startsWith("/?token=")) cookieResponse()
            else Resp(body = """{"schema":"glassplayer-setup-v1","keysIncluded":false,"scraperUrls":[]}""")
        }.use { tv ->
            val result = LanBackupClient().cloneFromTv(tvUrl(tv))
            assertTrue(result is LanCloneResult.ApprovalRequired)
        }
    }

    @Test
    fun cloneFromTv_invalidConfirmationReportsApprovalRequiredWithoutCloning() = runBlocking {
        FakeTv { req ->
            if (req.path.startsWith("/?token=")) cookieResponse()
            else Resp(body = """{"schema":"glassplayer-setup-v1","keysIncluded":false,"keyExport":"invalid_confirmation","scraperUrls":[]}""")
        }.use { tv ->
            val result = LanBackupClient().cloneFromTv(tvUrl(tv), "WRONG")
            assertTrue(result is LanCloneResult.ApprovalRequired)
            assertTrue((result as LanCloneResult.ApprovalRequired).message.contains("did not match"))
            assertEquals(2, tv.requests.size)
        }
    }

    @Test
    fun cloneFromTv_controlCharactersInApprovalCodeAreRejected() = runBlocking {
        FakeTv { _ -> cookieResponse() }.use { tv ->
            val result = LanBackupClient().cloneFromTv(tvUrl(tv), "bad\r\nX-Injected: 1")
            assertTrue(result is LanCloneResult.Error)
            assertTrue("must fail before any network request", tv.requests.isEmpty())
        }
    }

    @Test
    fun cloneFromTv_http403MalformedJsonAndOversizedJsonAreErrors() = runBlocking {
        FakeTv { req ->
            if (req.path.startsWith("/?token=")) cookieResponse()
            else Resp(status = 403, body = """{"ok":false,"message":"forbidden"}""")
        }.use { tv ->
            assertTrue(LanBackupClient().cloneFromTv(tvUrl(tv)) is LanCloneResult.Error)
        }
        FakeTv { req ->
            if (req.path.startsWith("/?token=")) cookieResponse()
            else Resp(body = "{broken")
        }.use { tv ->
            assertTrue(LanBackupClient().cloneFromTv(tvUrl(tv)) is LanCloneResult.Error)
        }
        FakeTv { req ->
            if (req.path.startsWith("/?token=")) cookieResponse()
            else Resp(body = "x".repeat(512 * 1024 + 1))
        }.use { tv ->
            val result = LanBackupClient().cloneFromTv(tvUrl(tv))
            assertTrue(result is LanCloneResult.Error)
            assertTrue((result as LanCloneResult.Error).message.contains("too large"))
        }
    }

    @Test
    fun cloneFromTv_redirectIsNeverFollowed() = runBlocking {
        FakeTv { req ->
            when {
                req.path.startsWith("/?token=") -> cookieResponse()
                req.path.startsWith("/api/export-setup/request") -> Resp(
                    status = 302,
                    headers = listOf("Location" to "/elsewhere")
                )
                else -> Resp(body = approvedPayload())
            }
        }.use { tv ->
            val result = LanBackupClient().cloneFromTv(tvUrl(tv))
            assertTrue(result is LanCloneResult.Error)
            assertFalse("redirect target must not be contacted", tv.requests.any { it.path == "/elsewhere" })
            assertEquals(2, tv.requests.size)
        }
    }

    @Test
    fun cloneFromTv_missingCookieAndInvalidUrlAreErrors() = runBlocking {
        FakeTv { _ -> Resp(body = "<html>setup</html>") }.use { tv ->
            assertTrue(LanBackupClient().cloneFromTv(tvUrl(tv)) is LanCloneResult.Error)
        }
        FakeTv { _ -> cookieResponse() }.use { tv ->
            val result = LanBackupClient().cloneFromTv("http://8.8.8.8:8765/?token=tok123")
            assertTrue(result is LanCloneResult.Error)
            assertTrue(tv.requests.isEmpty())
        }
    }

    @Test
    fun cloneFromTv_realLanConfigServerRequiresApprovalThenClones() = runBlocking {
        val store = object : CredentialStore {
            private val creds = HubCredentials(
                rdAccessToken = "RD-KEY",
                torBoxApiKey = "TB-KEY",
                tmdbApiKey = "TMDB-KEY",
                scraperBaseUrls = listOf("https://addon.one/manifest.json", "https://addon.two/manifest.json")
            )
            override fun getCredentials() = creds
            override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
            override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
            override fun updateFromLanConfig(
                openAiKey: String?, tmdbKey: String?, subdlKey: String?,
                openSubtitlesKey: String?, scraperUrls: List<String>?, watchRegion: String?
            ) {}
        }
        val server = LanConfigServer(
            keyStore = store,
            port = 0,
            bindAddress = InetAddress.getLoopbackAddress()
        )
        try {
            server.start()
            val url = "http://127.0.0.1:${server.boundPort}/?token=${server.sessionToken}"
            val first = LanBackupClient().cloneFromTv(url)
            assertTrue(first is LanCloneResult.ApprovalRequired)
            val code = server.keyExportConfirmation.approve()
            assertNotNull(code)
            val second = LanBackupClient().cloneFromTv(url, code)
            assertTrue(second is LanCloneResult.Cloned)
            val setup = (second as LanCloneResult.Cloned).setup
            assertEquals("RD-KEY", setup.rdApiKey)
            assertEquals("TB-KEY", setup.torBoxApiKey)
            assertEquals("TMDB-KEY", setup.tmdbApiKey)
            assertEquals(
                listOf("https://addon.one/manifest.json", "https://addon.two/manifest.json"),
                setup.addonUrls
            )
        } finally {
            server.stop()
        }
    }
}
