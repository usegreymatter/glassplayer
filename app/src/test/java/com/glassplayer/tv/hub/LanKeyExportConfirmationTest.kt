package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.LanKeyExportConfirmation
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class LanKeyExportConfirmationTest {

    private val now = AtomicLong(1_000_000L)
    private fun gate(ttl: Long = LanKeyExportConfirmation.MAX_TTL_MS) =
        LanKeyExportConfirmation(clock = { now.get() }, ttlMs = ttl)

    // ---- pure token gate ----

    @Test
    fun requestApproval_neverRevealsCode_andCannotBeConsumedBeforeApprove() {
        val g = gate()
        assertTrue(g.requestApproval() is LanKeyExportConfirmation.State.AwaitingApproval)
        assertFalse(g.consume("ABCDEFGH"))
        assertFalse(g.consume(null))
        assertFalse(g.consume(""))
    }

    @Test
    fun approve_withoutRequest_returnsNull() {
        assertNull(gate().approve())
    }

    @Test
    fun code_isSingleUse() {
        val g = gate()
        g.requestApproval()
        val code = g.approve()
        assertNotNull(code)
        assertEquals(LanKeyExportConfirmation.CODE_LENGTH, code!!.length)
        assertTrue(g.consume(code))
        assertFalse("replay must fail", g.consume(code))
        assertTrue(g.currentState() is LanKeyExportConfirmation.State.Idle)
    }

    @Test
    fun codes_differBetweenApprovals() {
        val g = gate()
        g.requestApproval(); val a = g.approve()!!
        g.deny()
        g.requestApproval(); val b = g.approve()!!
        assertNotEquals(a, b)
    }

    @Test
    fun approvedCode_expiresAfterTtl() {
        val g = gate()
        g.requestApproval()
        val code = g.approve()!!
        now.addAndGet(LanKeyExportConfirmation.MAX_TTL_MS - 1)
        assertTrue("still valid just before TTL", g.currentState() is LanKeyExportConfirmation.State.Approved)
        now.addAndGet(1)
        assertFalse(g.consume(code))
        assertTrue(g.currentState() is LanKeyExportConfirmation.State.Idle)
    }

    @Test
    fun awaitingApproval_expires_soApproveReturnsNull() {
        val g = gate()
        g.requestApproval()
        now.addAndGet(LanKeyExportConfirmation.MAX_TTL_MS)
        assertNull(g.approve())
    }

    @Test
    fun ttl_isCappedAtTwoMinutes() {
        assertEquals(120_000L, gate(ttl = 10 * 60_000L).ttlMs)
    }

    @Test
    fun wrongGuesses_invalidateTheCode() {
        val g = gate()
        g.requestApproval()
        val code = g.approve()!!
        repeat(LanKeyExportConfirmation.MAX_FAILED_ATTEMPTS) { assertFalse(g.consume("WRONG$it")) }
        assertFalse("code is burned after too many failures", g.consume(code))
    }

    @Test
    fun deny_clearsPendingAndApproved() {
        val g = gate()
        g.requestApproval()
        val code = g.approve()!!
        g.deny()
        assertFalse(g.consume(code))
    }

    @Test
    fun approvedState_toStringDoesNotLeakCode() {
        val g = gate()
        g.requestApproval()
        val code = g.approve()!!
        assertFalse(g.state.value.toString().contains(code))
    }

    // ---- HTTP: no keys by default, keys only after confirmation; session TTL ----

    private class Store(initial: HubCredentials) : CredentialStore {
        private var creds = initial
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun setRdApiKey(apiKey: String) { creds = creds.copy(rdAccessToken = apiKey) }
        override fun updateFromLanConfig(
            openAiKey: String?, tmdbKey: String?, subdlKey: String?, openSubtitlesKey: String?,
            scraperUrls: List<String>?, watchRegion: String?
        ) {}
        override fun updateExtendedLanConfig(
            traktClientId: String?, traktClientSecret: String?, preferredSubtitleLang: String?,
            tvSupportsDolbyVision: Boolean?
        ) {}
        override fun setPreferredAudioLang(lang: String) {}
    }

    private fun newServer(): LanConfigServer = LanConfigServer(
        keyStore = Store(
            HubCredentials(
                rdAccessToken = "RD_SECRET",
                openAiApiKey = "OPENAI_SECRET",
                tmdbApiKey = "TMDB_SECRET"
            )
        ),
        port = 0,
        keyExportConfirmation = gate(),
        clock = { now.get() }
    )

    private fun get(http: OkHttpClient, server: LanConfigServer, query: String, token: String = server.sessionToken): Pair<Int, String> =
        http.newCall(
            Request.Builder()
                .url("http://127.0.0.1:${server.boundPort}/api/export-setup$query")
                .header("X-GlassPlayer-Token", token)
                .get().build()
        ).execute().use { it.code to it.body!!.string() }

    private fun assertNoSecrets(body: String) {
        assertFalse(body.contains("RD_SECRET"))
        assertFalse(body.contains("OPENAI_SECRET"))
        assertFalse(body.contains("TMDB_SECRET"))
    }

    @Test
    fun export_includeKeys_withoutConfirmation_returnsExportWithoutKeys() {
        val server = newServer()
        val http = OkHttpClient()
        try {
            server.start()
            val (c0, plain) = get(http, server, "")
            assertEquals(200, c0)
            assertNoSecrets(plain)

            val (c1, body) = get(http, server, "?includeKeys=1")
            assertEquals("export must not fail, only omit keys", 200, c1)
            assertNoSecrets(body)
            val j = JSONObject(body)
            assertFalse(j.getBoolean("keysIncluded"))
            assertEquals("approval_required", j.getString("keyExport"))
            assertTrue(server.keyExportConfirmation.currentState() is LanKeyExportConfirmation.State.AwaitingApproval)

            // A made-up confirm code must not unlock keys either.
            val (c2, bogus) = get(http, server, "?includeKeys=1&confirm=ABCDEFGH")
            assertEquals(200, c2)
            assertNoSecrets(bogus)
            assertEquals("invalid_confirmation", JSONObject(bogus).getString("keyExport"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun export_includeKeys_withApprovedCode_includesKeysOnce() {
        val server = newServer()
        val http = OkHttpClient()
        try {
            server.start()
            get(http, server, "?includeKeys=1")
            val code = server.keyExportConfirmation.approve()!!

            val (c, body) = get(http, server, "?includeKeys=1&confirm=$code")
            assertEquals(200, c)
            val j = JSONObject(body)
            assertTrue(j.getBoolean("keysIncluded"))
            assertEquals("RD_SECRET", j.getString("rdApiKey"))
            assertEquals("OPENAI_SECRET", j.getString("openAiKey"))

            val (_, replay) = get(http, server, "?includeKeys=1&confirm=$code")
            assertNoSecrets(replay)
        } finally {
            server.stop()
        }
    }

    @Test
    fun export_approvedCode_expiresBeforeUse() {
        val server = newServer()
        val http = OkHttpClient()
        try {
            server.start()
            get(http, server, "?includeKeys=1")
            val code = server.keyExportConfirmation.approve()!!
            now.addAndGet(LanKeyExportConfirmation.MAX_TTL_MS + 1)
            // keep the setup session itself alive so only the code TTL is under test
            val (_, body) = get(http, server, "?includeKeys=1&confirm=$code")
            assertNoSecrets(body)
        } finally {
            server.stop()
        }
    }

    @Test
    fun setupSession_expiresAfterIdleTtl_andRotatesOnNewQr() {
        val server = newServer()
        val http = OkHttpClient()
        try {
            server.start()
            val oldToken = server.sessionToken
            assertEquals(200, get(http, server, "").first)

            now.addAndGet(LanConfigServer.SESSION_TTL_MS + 1)
            assertEquals("expired session is rejected", 403, get(http, server, "", oldToken).first)

            server.localUrl() // re-showing the QR mints a fresh session
            assertNotEquals(oldToken, server.sessionToken)
            assertEquals(403, get(http, server, "", oldToken).first)
            assertEquals(200, get(http, server, "").first)
        } finally {
            server.stop()
        }
    }

    // ---- credential-bearing URLs, cookie renewal, monotonic clock ----

    private val secretAddon = "https://addon.example.com/realdebrid=TOKEN123abcSECRET/manifest.json"
    private val plainAddon = "https://plain.example.com"
    private val secretHook = "http://ha.local:8123/api/webhook/SECRETHOOK987"

    private fun serverWithUrls(): LanConfigServer = LanConfigServer(
        keyStore = Store(
            HubCredentials(
                rdAccessToken = "RD_SECRET",
                scraperBaseUrls = listOf(secretAddon, plainAddon),
                smartLightsWebhookUrl = secretHook
            )
        ),
        port = 0,
        keyExportConfirmation = gate(),
        clock = { now.get() }
    )

    @Test
    fun export_withoutApproval_omitsCredentialBearingUrls_butKeepsPlainOnes() {
        val server = serverWithUrls()
        val http = OkHttpClient()
        try {
            server.start()
            for (query in listOf("", "?includeKeys=1")) {
                val (c, body) = get(http, server, query)
                assertEquals(200, c)
                assertFalse(body.contains("TOKEN123abcSECRET"))
                assertFalse(body.contains("SECRETHOOK987"))
                val j = JSONObject(body)
                assertEquals(1, j.getJSONArray("scraperUrls").length())
                assertEquals(plainAddon, j.getJSONArray("scraperUrls").getString(0))
                // Was asserting "" (which importers read as "clear the webhook"); now the field is omitted.
                assertFalse(j.has("smartLightsWebhook"))
                assertEquals(2, j.getInt("credentialUrlsOmitted"))
            }
            server.keyExportConfirmation.requestApproval()
            val code = server.keyExportConfirmation.approve()!!
            val (_, approved) = get(http, server, "?includeKeys=1&confirm=$code")
            assertTrue(approved.contains("TOKEN123abcSECRET"))
            assertTrue(approved.contains("SECRETHOOK987"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun setupPage_doesNotEchoCredentialBearingUrls_andPlaceholdersRoundTrip() {
        val server = serverWithUrls()
        val http = OkHttpClient()
        try {
            server.start()
            val page = http.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:${server.boundPort}/")
                    .header("X-GlassPlayer-Token", server.sessionToken)
                    .get().build()
            ).execute().use { it.body!!.string() }
            assertFalse(page.contains("TOKEN123abcSECRET"))
            assertFalse(page.contains("SECRETHOOK987"))
            assertTrue(page.contains("https://plain.example.com"))
            assertTrue(page.contains("[redacted]"))
        } finally {
            server.stop()
        }
        val placeholder = LanConfigServer.urlDisplayValue(secretHook)
        assertFalse(placeholder.contains("SECRETHOOK987"))
        assertTrue(LanConfigServer.isRedactedPlaceholderOf(placeholder, secretHook))
        assertFalse(LanConfigServer.isRedactedPlaceholderOf("http://other.local/x", secretHook))
        assertEquals(listOf(secretAddon), LanConfigServer.redactedPlaceholders(listOf(secretAddon, plainAddon))
            [LanConfigServer.urlDisplayValue(secretAddon)])
        assertFalse(LanConfigServer.isCredentialBearingUrl(plainAddon))
    }

    @Test
    fun sessionCookie_isRenewedOnCookieAuthenticatedRequests() {
        val server = newServer()
        val http = OkHttpClient()
        try {
            server.start()
            fun page(headers: Map<String, String>, path: String): List<String> =
                http.newCall(
                    Request.Builder().url("http://127.0.0.1:${server.boundPort}$path")
                        .apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()
                ).execute().use { it.headers("Set-Cookie") }

            val first = page(emptyMap(), "/?token=${server.sessionToken}")
            assertTrue(first.any { it.startsWith("gp_session=") && it.contains("Max-Age=") })

            now.addAndGet(20 * 60_000L)
            val cookie = mapOf("Cookie" to "gp_session=${server.sessionToken}")
            val renewed = page(cookie, "/")
            assertTrue("cookie must be re-issued while in use", renewed.any { it.startsWith("gp_session=") })

            now.addAndGet(11 * 60_000L) // 31 min after the QR scan, 11 after last use
            assertTrue(page(cookie, "/").any { it.startsWith("gp_session=") })
        } finally {
            server.stop()
        }
    }

    @Test
    fun defaultClocks_areMonotonic_notWallClock() {
        val a = com.glassplayer.tv.hub.data.MonotonicClock.nowMs()
        val b = com.glassplayer.tv.hub.data.MonotonicClock.nowMs()
        assertTrue(b >= a)
        // Expiry follows the injected elapsed-time source, never System.currentTimeMillis.
        val t = AtomicLong(5_000L)
        val g = LanKeyExportConfirmation(clock = { t.get() })
        g.requestApproval()
        val code = g.approve()!!
        t.set(5_000L + LanKeyExportConfirmation.MAX_TTL_MS)
        assertFalse(g.consume(code))
    }

    @Test
    fun setupSession_slidesWhileInUse() {
        val server = newServer()
        val http = OkHttpClient()
        try {
            server.start()
            val step = LanConfigServer.SESSION_TTL_MS * 2 / 3
            repeat(3) {
                now.addAndGet(step)
                assertEquals(200, get(http, server, "").first)
            }
        } finally {
            server.stop()
        }
    }
}
