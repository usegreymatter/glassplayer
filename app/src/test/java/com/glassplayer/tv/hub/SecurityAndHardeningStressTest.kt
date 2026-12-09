package com.glassplayer.tv.hub

import com.glassplayer.tv.hub.data.CredentialStore
import com.glassplayer.tv.hub.data.DisplayCapabilities
import com.glassplayer.tv.hub.data.HubCredentials
import com.glassplayer.tv.hub.data.LanConfigServer
import com.glassplayer.tv.hub.data.WatchPartyClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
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
        val server = LanConfigServer(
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
                    .post("rd_api_key=LEGIT_KEY_999".toRequestBody(formType))
                    .build()
            ).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            assertEquals("LEGIT_KEY_999", store.getCredentials().rdAccessToken)
        } finally {
            server.stop()
        }
    }

    @Test
    fun memoryBudgetFromTotalRam_protects2GbSticksAndUnlocks4GbBoxes() {
        // 2 GB Onn/Chromecast stick (even when isLowRamDevice=false) -> Compact
        val stick2gb = DisplayCapabilities.computeMemoryBudgetFromTotalRam(totalRamMb = 2_048L, isLowRamDevice = false)
        assertEquals("Compact", stick2gb.tierLabel)
        assertEquals(64, stick2gb.media3BufferMiB)
        assertEquals(96, stick2gb.mpvDemuxerMiB)

        // 3 GB device -> Standard
        val mid3gb = DisplayCapabilities.computeMemoryBudgetFromTotalRam(totalRamMb = 3_072L, isLowRamDevice = false)
        assertEquals("Standard", mid3gb.tierLabel)
        assertEquals(144, mid3gb.media3BufferMiB)
        assertEquals(192, mid3gb.mpvDemuxerMiB)

        // 4 GB Google TV Streamer / Nvidia Shield -> High
        val box4gb = DisplayCapabilities.computeMemoryBudgetFromTotalRam(totalRamMb = 4_096L, isLowRamDevice = false)
        assertEquals("High", box4gb.tierLabel)
        assertEquals(224, box4gb.media3BufferMiB)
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
    }
}
