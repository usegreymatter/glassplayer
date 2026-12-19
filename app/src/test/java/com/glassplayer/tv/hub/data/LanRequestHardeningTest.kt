package com.glassplayer.tv.hub.data

import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requests the phone server must refuse outright instead of acting on a partial or truncated read. */
class LanRequestHardeningTest {

    private class Store : CredentialStore {
        override fun getCredentials(): HubCredentials = HubCredentials()
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
    }

    private fun withServer(block: (LanConfigServer) -> Unit) {
        val server = LanConfigServer(keyStore = Store(), port = 0)
        try {
            server.start()
            block(server)
        } finally {
            server.stop()
        }
    }

    /** Sends [lines] plus [body] verbatim and returns the whole response. */
    private fun send(server: LanConfigServer, lines: List<String>, body: String = ""): String =
        Socket("127.0.0.1", server.boundPort).use { socket ->
            socket.soTimeout = 8_000
            socket.getOutputStream().apply {
                write((lines.joinToString("") { "$it\r\n" } + "\r\n" + body).toByteArray())
                flush()
            }
            socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }

    private fun status(response: String): Int = response.substringAfter(' ').substringBefore(' ').toInt()

    private fun host(server: LanConfigServer) = "Host: 127.0.0.1:${server.boundPort}"

    @Test
    fun anOversizedHeaderLineIsRefusedBeforeTheOriginCheckCanBeSkipped() = withServer { s ->
        val response = send(
            s,
            listOf(
                "POST /save?token=${s.sessionToken} HTTP/1.1", host(s), "X-Padding: ${"a".repeat(9_000)}",
                "Origin: http://evil.example", "Content-Length: 0"
            )
        )
        assertEquals(431, status(response))
    }

    @Test
    fun aBodyOverTheCapIsRefusedInsteadOfTruncated() = withServer { s ->
        val body = "cmd=" + "a".repeat(70_000)
        val response = send(
            s,
            listOf("POST /api/remote-cmd?token=${s.sessionToken} HTTP/1.1", host(s), "Content-Length: ${body.length}"),
            body
        )
        assertEquals(413, status(response))
    }

    @Test
    fun originMustBeExactlyThePlainHttpHost() = withServer { s ->
        for (origin in listOf("https://127.0.0.1:${s.boundPort}", "127.0.0.1:${s.boundPort}", "http://127.0.0.1:${s.boundPort}/x")) {
            val response = send(
                s,
                listOf("POST /save?token=${s.sessionToken} HTTP/1.1", host(s), "Origin: $origin", "Content-Length: 0")
            )
            assertEquals(origin, 403, status(response))
            assertTrue(response.contains("Cross-origin"))
        }
    }

    @Test
    fun everyResponseCarriesTheHardeningHeaders() = withServer { s ->
        val head = send(s, listOf("GET /health HTTP/1.1", host(s))).substringBefore("\r\n\r\n")
        for (header in listOf("Vary: Accept-Language", "X-Content-Type-Options: nosniff", "X-Frame-Options: DENY", "Cache-Control: no-store")) {
            assertTrue("missing $header", head.contains(header))
        }
        assertTrue(head.contains("Content-Security-Policy: frame-ancestors 'none'"))
    }

    @Test
    fun aGarbageContentLengthIsABadRequest_notAnEmptyBody() = withServer { s ->
        for (value in listOf("abc", "-1", "1e3", "12 34", "")) {
            val response = send(
                s,
                listOf("POST /save?token=${s.sessionToken} HTTP/1.1", host(s), "Content-Length: $value")
            )
            assertEquals("Content-Length '$value'", 400, status(response))
        }
    }

    @Test
    fun languageWeightsAreCaseInsensitiveAndRangeChecked() {
        assertEquals(PageLang.AR, PageLang.fromAcceptLanguage("en;Q=0.1,ar;Q=0.9"))
        assertEquals(PageLang.EN, PageLang.fromAcceptLanguage("ar;q=7,en;q=0.5"))
        assertEquals(PageLang.EN, PageLang.fromAcceptLanguage("ar;q=NaN,en;q=0.1"))
    }

    @Test
    fun aFileExtensionIsIsolatedWithItsDot() {
        assertEquals("ملف \u2066.txt\u2069", LanPageI18n.isolateLatin("ملف .txt"))
        assertEquals("(\u2066.srt\u2069)", LanPageI18n.isolateLatin("(.srt)"))
        assertEquals("ملف.\u2066Plex\u2069", LanPageI18n.isolateLatin("ملف.Plex"))
    }
}
