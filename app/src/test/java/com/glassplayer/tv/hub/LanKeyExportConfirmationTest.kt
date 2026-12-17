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
