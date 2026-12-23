package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.WatchPartyClient
import com.glassplayer.tv.hub.data.WatchPartyState
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityAndHardeningStressTest {

    private class InMemoryStore : CredentialStore {
        private var creds = HubCredentials()
        override fun getCredentials(): HubCredentials = creds
        override fun saveRdClientCreds(clientId: String, clientSecret: String) {}
        override fun saveRdTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {}
        override fun setRdApiKey(apiKey: String) {
            creds = creds.copy(rdAccessToken = apiKey)
        }
        override fun updateFromLanConfig(
            openAiKey: String?,
            tmdbKey: String?,
            subdlKey: String?,
            openSubtitlesKey: String?,
            scraperUrls: List<String>?,
            watchRegion: String?
        ) {
            creds = creds.copy(
                tmdbApiKey = tmdbKey ?: creds.tmdbApiKey,
                scraperBaseUrls = scraperUrls ?: creds.scraperBaseUrls
            )
        }
    }

    @Test
    fun lanServer_blocksCrossOriginCsrfAndUnauthorizedPosts_allowsQrSessionCookie() {
        val store = InMemoryStore()
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            keyStore = store,
            port = 0,
            requireSessionToken = true
        )
        val http = OkHttpClient()
        val formType = "application/x-www-form-urlencoded".toMediaType()
        try {
            server.start()
            val port = server.boundPort
            val base = "http://127.0.0.1:$port"
            assertTrue(server.localUrl().contains("?token=${server.sessionToken}"))

            // 1. Unauthorized POST /save (no token, no cookie) -> 403 Forbidden
            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .post("rd_api_key=HACKED".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            assertEquals(null, store.getCredentials().rdAccessToken)

            // 2. Cross-origin CSRF POST /save even WITH valid token header -> 403 Forbidden
            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .header("Origin", "https://evil.example.com")
                    .header("X-GlassPlayer-Token", server.sessionToken)
                    .post("rd_api_key=CSRF_HACKED".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            assertEquals(null, store.getCredentials().rdAccessToken)

            // 3. Scanning QR (GET /?token=<sessionToken>) issues HttpOnly SameSite=Strict cookie
            http.newCall(
                Request.Builder()
                    .url("$base/?token=${server.sessionToken}")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                val setCookie = resp.header("Set-Cookie")
                assertNotNull(setCookie)
                assertTrue(setCookie!!.contains("gp_session=${server.sessionToken}"))
                assertTrue(setCookie.contains("HttpOnly"))
                assertTrue(setCookie.contains("SameSite=Strict"))
            }

            // 4. Same-origin POST /save WITH valid session cookie -> 200 OK & saves cleanly
            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .header("Origin", base)
                    .header("Cookie", "gp_session=${server.sessionToken}")
                    .post("revision=0&rd_api_key=LEGIT_KEY_999".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals("LEGIT_KEY_999", store.getCredentials().rdAccessToken)

            // 5. POST /save without Origin header (non-browser client): authorized succeeds, wrong token -> 403
            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .header("X-GlassPlayer-Token", "wrong_token_0000")
                    .post("rd_api_key=SHOULD_FAIL".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            assertEquals("LEGIT_KEY_999", store.getCredentials().rdAccessToken)

            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .header("X-GlassPlayer-Token", server.sessionToken)
                    .post("revision=0&rd_api_key=CLI_KEY_OK".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals("CLI_KEY_OK", store.getCredentials().rdAccessToken)

            // 6. Safari / iOS QR privacy POST with `Origin: null` + valid SameSite=Strict cookie -> 200 OK
            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .header("Origin", "null")
                    .header("Cookie", "gp_session=${server.sessionToken}")
                    .post("revision=0&rd_api_key=SAFARI_KEY_777".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals("SAFARI_KEY_777", store.getCredentials().rdAccessToken)

            // 7. Unauthenticated `Origin: null` POST without valid session cookie -> still 403 Forbidden
            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .header("Origin", "null")
                    .post("rd_api_key=NULL_ORIGIN_ATTACK".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            assertEquals("SAFARI_KEY_777", store.getCredentials().rdAccessToken)
        } finally {
            server.stop()
        }
    }

    @Test
    fun lanServer_blocksUnauthorizedApiSyncAndDnsRebindingHostHeader() {
        val store = InMemoryStore().apply {
            updateFromLanConfig(
                openAiKey = null,
                tmdbKey = null,
                subdlKey = null,
                openSubtitlesKey = null,
                scraperUrls = listOf("https://addon.example.com/secret-token-123"),
                watchRegion = null
            )
        }
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),
            keyStore = store,
            port = 0,
            requireSessionToken = true
        )
        val http = OkHttpClient()
        try {
            server.start()
            val port = server.boundPort
            val base = "http://127.0.0.1:$port"

            // 1. Unauthorized GET /api/sync -> 403 Forbidden (protects addon URLs that may embed debrid keys)
            http.newCall(
                Request.Builder()
                    .url("$base/api/sync")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }

            // 2. Authorized GET /api/sync with session cookie -> 200 OK
            http.newCall(
                Request.Builder()
                    .url("$base/api/sync")
                    .header("Cookie", "gp_session=${server.sessionToken}")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                // M6: /api/sync omits credential-bearing addon URLs without on-TV approval.
                assertFalse(resp.body!!.string().contains("secret-token-123"))
            }

            // 3. DNS-rebinding attack with external Host header -> 403 Forbidden even WITH valid token
            http.newCall(
                Request.Builder()
                    .url("$base/api/sync")
                    .header("Host", "evil.attacker.com:$port")
                    .header("X-GlassPlayer-Token", server.sessionToken)
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }

            // 4. Wrong port in Host header -> 403 Forbidden
            http.newCall(
                Request.Builder()
                    .url("$base/api/sync")
                    .header("Host", "127.0.0.1:${port + 1}")
                    .header("X-GlassPlayer-Token", server.sessionToken)
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun lanServer_defaultConfigIsSecureByDefault() {
        val store = InMemoryStore()
        // Intentionally omit requireSessionToken to verify secure-by-default constructor
        val server = LanConfigServer(bindAddress = java.net.InetAddress.getLoopbackAddress(),keyStore = store, port = 0)
        val http = OkHttpClient()
        val formType = "application/x-www-form-urlencoded".toMediaType()
        try {
            server.start()
            val base = "http://127.0.0.1:${server.boundPort}"
            assertTrue(server.localUrl().contains("?token=${server.sessionToken}"))

            http.newCall(
                Request.Builder()
                    .url("$base/save")
                    .post("rd_api_key=UNAUTH_DEFAULT".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }
            assertEquals(null, store.getCredentials().rdAccessToken)

            http.newCall(
                Request.Builder()
                    .url("$base/api/sync")
                    .get()
                    .build()
            ).execute().use { resp ->
                assertEquals(403, resp.code)
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun memoryBudgetFromTotalRam_protects2GbSticksAndUnlocks4GbBoxes() {
        // 2 GB Onn/Chromecast stick (even when isLowRamDevice=false) -> Compact
        val stick2gb = DisplayCapabilities.computeMemoryBudgetFromTotalRam(totalRamMb = 2_048L, isLowRamDevice = false)
        assertEquals("Compact", stick2gb.tierLabel)
        assertTrue(stick2gb.isCompact)
        assertEquals(64, stick2gb.media3BufferMiB)
        assertEquals(96, stick2gb.mpvDemuxerMiB)

        // 3 GB device -> Standard
        val mid3gb = DisplayCapabilities.computeMemoryBudgetFromTotalRam(totalRamMb = 3_072L, isLowRamDevice = false)
        assertEquals("Standard", mid3gb.tierLabel)
        assertFalse(mid3gb.isCompact)
        assertEquals(144, mid3gb.media3BufferMiB)
        assertEquals(192, mid3gb.mpvDemuxerMiB)

        // 4 GB Google TV Streamer / Nvidia Shield -> High
        val box4gb = DisplayCapabilities.computeMemoryBudgetFromTotalRam(totalRamMb = 4_096L, isLowRamDevice = false)
        assertEquals("High", box4gb.tierLabel)
        assertFalse(box4gb.isCompact)
        assertEquals(160, box4gb.media3BufferMiB)
        assertEquals(320, box4gb.mpvDemuxerMiB)
    }

    @Test
    fun displayHdrLabel_distinguishesHdr10FromHdr10PlusAndHlg() {
        assertEquals("HDR10", DisplayCapabilities.detectDisplayHdrLabel(intArrayOf(DisplayCapabilities.HDR_TYPE_HDR10)))
        assertEquals("HDR10+", DisplayCapabilities.detectDisplayHdrLabel(intArrayOf(DisplayCapabilities.HDR_TYPE_HDR10, DisplayCapabilities.HDR_TYPE_HDR10_PLUS)))
        assertEquals("HLG", DisplayCapabilities.detectDisplayHdrLabel(intArrayOf(DisplayCapabilities.HDR_TYPE_HLG)))
        assertEquals("Dolby Vision", DisplayCapabilities.detectDisplayHdrLabel(intArrayOf(DisplayCapabilities.HDR_TYPE_DOLBY_VISION)))
        assertEquals("SDR", DisplayCapabilities.detectDisplayHdrLabel(intArrayOf()))
    }

    @Test
    fun watchParty_enforces90sReadTimeoutAndFull8CharRoomCodes() {
        assertEquals(90_000, WatchPartyClient.defaultClient().readTimeoutMillis)
        assertEquals("", WatchPartyClient.normalizeRoomCode("ABCD"))
        assertEquals("", WatchPartyClient.normalizeRoomCode("GP-1234"))
        assertEquals("GP-WXYZ-9876", WatchPartyClient.normalizeRoomCode("gp-wxyz-9876"))

        // Honest WatchPartyState connection lifecycle
        val connecting = WatchPartyState(roomCode = "GP-WXYZ-9876", isConnected = false, lastStatus = "Connecting...")
        assertTrue(connecting.isActive)
        assertFalse(connecting.isConnected)
        val live = connecting.copy(isConnected = true, lastStatus = "Live")
        assertTrue(live.isConnected)
        val reconnecting = live.copy(isConnected = false, lastStatus = "Reconnecting...")
        assertFalse(reconnecting.isConnected)
    }
}
